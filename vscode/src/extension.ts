import * as vscode from 'vscode';
import { randomBytes } from 'crypto';
import { PortEntry, details, kill, refusal, scan } from './core';

const TITLE = 'MyDebug Port Killer';

export function activate(context: vscode.ExtensionContext): void {
    const view = new PortKillerView(context);
    context.subscriptions.push(
        vscode.window.registerWebviewViewProvider('portKiller.view', view,
            { webviewOptions: { retainContextWhenHidden: true } }),
        vscode.commands.registerCommand('portKiller.show', () =>
            vscode.commands.executeCommand('portKiller.view.focus')),
        vscode.commands.registerCommand('portKiller.killOnPort', () => killOnPort(view)),
    );
}

export function deactivate(): void {
    // nothing to clean up
}

/** Asks for a port number, shows who listens there and frees it. */
async function killOnPort(view: PortKillerView): Promise<void> {
    const text = await vscode.window.showInputBox({
        title: 'Kill Process on Port',
        prompt: 'Port number',
        validateInput: value => /^\d{1,5}$/.test(value.trim()) && Number(value) <= 65535 ? undefined : 'A port number between 0 and 65535',
    });
    if (text === undefined) return;
    const port = Number(text.trim());
    let entries: PortEntry[];
    try {
        entries = (await scan()).filter(e => e.port === port);
        await fill(entries);
    } catch (e) {
        vscode.window.showErrorMessage(`${TITLE}: could not list the ports: ${message(e)}`);
        return;
    }
    if (entries.length === 0) {
        vscode.window.showInformationMessage(`${TITLE}: nothing is listening on port ${port}.`);
        return;
    }
    await confirmAndKill(entries);
    view.refresh();
}

/** Confirmation, the kills and the result message; shared by the view and the command. */
async function confirmAndKill(selection: PortEntry[]): Promise<void> {
    // Several ports can belong to one process: one line and one kill per PID.
    const byPid = new Map<number, PortEntry[]>();
    for (const e of selection) byPid.set(e.pid, [...(byPid.get(e.pid) ?? []), e]);

    const refused: string[] = [];
    for (const pid of [...byPid.keys()]) {
        const reason = refusal(pid);
        if (reason) {
            refused.push(reason);
            byPid.delete(pid);
        }
    }
    if (byPid.size === 0) {
        if (refused.length > 0) vscode.window.showWarningMessage(`${TITLE}: ${refused.join(' ')} It is not killed.`);
        return;
    }

    let detail = [...byPid].map(([pid, entries]) => line(pid, entries)).join('\n');
    if (refused.length > 0) detail += `\n\nSkipped: ${refused.join(' ')}`;
    detail += '\n\nUnsaved work in the process is lost.';
    const question = byPid.size === 1 ? 'Kill this process?' : `Kill these ${byPid.size} processes?`;
    const answer = await vscode.window.showWarningMessage(question, { modal: true, detail }, 'Kill');
    if (answer !== 'Kill') return;

    const killed: string[] = [];
    const failed: string[] = [];
    for (const [pid, entries] of byPid) {
        const error = await kill(pid);
        if (error === undefined) killed.push(line(pid, entries));
        else failed.push(`${line(pid, entries)}: ${error}`);
    }
    if (killed.length > 0) vscode.window.showInformationMessage(`${TITLE}: killed ${killed.join('; ')}`);
    if (failed.length > 0) {
        vscode.window.showErrorMessage(`${TITLE}: could not kill ${failed.join('; ')}. A process of another user or a `
            + 'system service needs an editor that runs as administrator.');
    }
}

async function fill(rows: PortEntry[]): Promise<void> {
    const info = await details(rows);
    for (const row of rows) {
        const d = info.get(row.pid);
        if (!d) continue;
        if (d.name) row.processName = d.name;
        row.command = d.command;
    }
}

function line(pid: number, entries: PortEntry[]): string {
    const ports = [...new Set(entries.map(e => e.port))].join(', ');   // the same port on IPv4 and IPv6 once
    const name = entries[0].processName;
    return `${name ? `${name} (PID ${pid})` : `PID ${pid}`}, port ${ports}`;
}

function message(e: unknown): string {
    return e instanceof Error ? e.message : String(e);
}

/** The "Port Killer" panel: a webview with the search box and the table; scanning and killing happen on this side. */
class PortKillerView implements vscode.WebviewViewProvider {
    private view: vscode.WebviewView | undefined;
    private scanId = 0;

    constructor(private readonly context: vscode.ExtensionContext) {}

    resolveWebviewView(view: vscode.WebviewView): void {
        this.view = view;
        const media = vscode.Uri.joinPath(this.context.extensionUri, 'media');
        view.webview.options = { enableScripts: true, localResourceRoots: [media] };
        view.webview.html = this.html(view.webview, media);
        view.webview.onDidReceiveMessage(async m => {
            try {
                if (m.type === 'ready' || m.type === 'refresh') {
                    await this.refresh();
                } else if (m.type === 'kill') {
                    await confirmAndKill(m.rows as PortEntry[]);
                    await this.refresh();
                } else if (m.type === 'copy') {
                    await vscode.env.clipboard.writeText(String(m.text ?? ''));
                }
            } catch (e) {
                vscode.window.showErrorMessage(`${TITLE}: ${message(e)}`);
            }
        });
        view.onDidDispose(() => { this.view = undefined; });
    }

    async refresh(): Promise<void> {
        if (!this.view) return;
        const id = ++this.scanId;
        this.post({ type: 'scanning' });
        try {
            const rows = await scan();
            if (id !== this.scanId) return;
            this.post({ type: 'rows', rows });
            // Names and command lines take a moment on Windows: fill them in when they arrive.
            await fill(rows);
            if (id !== this.scanId) return;
            this.post({ type: 'rows', rows });
        } catch (e) {
            if (id === this.scanId) this.post({ type: 'error', text: `Could not list the ports: ${message(e)}` });
        }
    }

    private post(m: unknown): void {
        this.view?.webview.postMessage(m);
    }

    private html(webview: vscode.Webview, media: vscode.Uri): string {
        const nonce = randomBytes(16).toString('hex');
        const css = webview.asWebviewUri(vscode.Uri.joinPath(media, 'main.css'));
        const js = webview.asWebviewUri(vscode.Uri.joinPath(media, 'main.js'));
        return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src ${webview.cspSource}; script-src 'nonce-${nonce}';">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<link href="${css}" rel="stylesheet">
</head>
<body>
<div class="bar">
  <input id="query" type="text" placeholder="Port, PID, process or command" spellcheck="false">
  <button id="refresh" title="List the listening ports again (F5)">Refresh</button>
  <button id="kill" title="Kill the selected processes (Delete)" disabled>Kill Process</button>
</div>
<div class="table">
  <table>
    <thead><tr>
      <th class="p" data-sort="port">Port</th><th class="i" data-sort="pid">PID</th>
      <th class="n" data-sort="processName">Process</th><th class="a" data-sort="address">Address</th>
      <th data-sort="command">Command</th>
    </tr></thead>
    <tbody id="rows"></tbody>
  </table>
  <div id="empty" class="empty" hidden>No listening ports</div>
</div>
<div id="status" class="status"></div>
<div id="menu" class="menu" hidden>
  <button data-action="kill">Kill Process</button>
  <button data-action="copyPid">Copy PID</button>
</div>
<script nonce="${nonce}" src="${js}"></script>
</body>
</html>`;
    }
}
