import { execFile } from 'child_process';

/** One listening TCP socket and the process that owns it. */
export interface PortEntry {
    port: number;
    address: string;
    pid: number;
    processName: string;
    command: string;
}

export const WINDOWS = process.platform === 'win32';

interface Exec {
    exitCode: number;
    output: string;
    missing: boolean;
}

/** Runs a command, resolves with its output (stdout and stderr together). Never rejects. */
function exec(timeoutSeconds: number, command: string, args: string[]): Promise<Exec> {
    return new Promise(resolve => {
        execFile(command, args, { timeout: timeoutSeconds * 1000, windowsHide: true, maxBuffer: 16 * 1024 * 1024 },
            (error, stdout, stderr) => {
                const code = error ? (typeof (error as any).code === 'number' ? (error as any).code : -1) : 0;
                resolve({ exitCode: code, output: String(stdout) + String(stderr), missing: (error as any)?.code === 'ENOENT' });
            });
    });
}

/** Lists the listening TCP ports with the tools of the operating system: netstat on Windows, lsof (or ss) elsewhere. */
export async function scan(): Promise<PortEntry[]> {
    const raw = WINDOWS ? await scanWindows() : await scanUnix();
    const seen = new Set<string>();
    const result = raw.filter(e => {
        const key = `${e.port}|${e.address}|${e.pid}`;
        if (seen.has(key)) return false;
        seen.add(key);
        return true;
    });
    result.sort((a, b) => a.port - b.port || a.address.localeCompare(b.address));
    return result;
}

export interface Details {
    name: string;
    command: string;
}

/**
 * Process names and command lines by pid. Slow on Windows (it starts PowerShell), so it runs after the table is
 * already shown.
 */
export async function details(entries: PortEntry[]): Promise<Map<number, Details>> {
    const result = new Map<number, Details>();
    const pids = [...new Set(entries.map(e => e.pid).filter(pid => pid > (WINDOWS ? 4 : 0)))].sort((a, b) => a - b);
    if (pids.length === 0) return result;
    if (WINDOWS) {
        const filter = pids.map(pid => `ProcessId=${pid}`).join(' OR ');
        // UTF-8 output: the console code page (e.g. 857 on Turkish Windows) would garble non-ASCII command lines.
        const script = '[Console]::OutputEncoding = [Text.Encoding]::UTF8; '
            + `Get-CimInstance Win32_Process -Filter '${filter}' | ForEach-Object { `
            + `'' + $_.ProcessId + [char]9 + $_.Name + [char]9 + $_.CommandLine }`;
        const output = (await exec(20, 'powershell', ['-NoProfile', '-NonInteractive', '-Command', script])).output;
        for (const line of output.split(/\r?\n/)) {
            const m = /^\s*(\d+)\t([^\t]*)\t(.*)$/.exec(line);
            if (m) result.set(Number(m[1]), { name: m[2].trim(), command: m[3].trim() });
        }
    } else {
        const output = (await exec(20, 'ps', ['-o', 'pid=,args=', '-p', pids.join(',')])).output;
        for (const line of output.split(/\r?\n/)) {
            const m = /^\s*(\d+)\s+(.*)$/.exec(line);
            if (m && m[2].trim()) result.set(Number(m[1]), { name: '', command: m[2].trim() });
        }
    }
    return result;
}

// ---- Windows ------------------------------------------------------------------------------------------------

async function scanWindows(): Promise<PortEntry[]> {
    const netstat = await exec(20, 'netstat', ['-ano']);
    const entries = parseNetstat(netstat.output);
    if (entries.length === 0 && netstat.exitCode !== 0) throw new Error(netstat.output.trim() || 'netstat failed');
    // Only netstat here, so the table shows at once; names and command lines follow from details().
    for (const e of entries) e.processName = e.pid === 0 ? 'System Idle Process' : e.pid === 4 ? 'System' : '';
    return entries;
}

/**
 * "TCP    0.0.0.0:8080    0.0.0.0:0    LISTENING    1234". The state word is translated on some Windows languages,
 * so a listener is recognised by its remote address (port 0) instead.
 */
export function parseNetstat(output: string): PortEntry[] {
    const result: PortEntry[] = [];
    for (const line of output.split(/\r?\n/)) {
        const t = line.trim().split(/\s+/);
        if (t.length < 5 || t[0].toUpperCase() !== 'TCP' || !t[2].endsWith(':0')) continue;
        const colon = t[1].lastIndexOf(':');
        const port = Number(t[1].substring(colon + 1));
        const pid = Number(t[t.length - 1]);
        if (colon <= 0 || !Number.isInteger(port) || !Number.isInteger(pid)) continue;
        result.push({ port, address: t[1].substring(0, colon), pid, processName: '', command: '' });
    }
    return result;
}

// ---- macOS / Linux ------------------------------------------------------------------------------------------

async function scanUnix(): Promise<PortEntry[]> {
    const lsof = await exec(20, 'lsof', ['-nP', '-iTCP', '-sTCP:LISTEN', '-Fpcn']);
    // lsof exits with 1 when nothing matches, and also when it may not look; fall through to ss then.
    const fromLsof = lsof.missing ? [] : parseLsof(lsof.output);
    if (fromLsof.length > 0) return fromLsof;
    const ss = await exec(20, 'ss', ['-ltnpH']);
    if (ss.missing && lsof.missing) throw new Error('Neither lsof nor ss is installed.');
    return parseSs(ss.output);
}

/** Field output: p<pid>, c<command>, then one n<address>:<port> per socket. */
export function parseLsof(output: string): PortEntry[] {
    const result: PortEntry[] = [];
    let pid = -1;
    let name = '';
    for (const line of output.split(/\r?\n/)) {
        if (line.length < 2) continue;
        const value = line.substring(1);
        if (line[0] === 'p') {
            pid = /^\d+$/.test(value) ? Number(value) : -1;
            name = '';
        } else if (line[0] === 'c') {
            name = value;
        } else if (line[0] === 'n') {
            const colon = value.lastIndexOf(':');
            const port = Number(value.substring(colon + 1));
            if (pid < 0 || colon <= 0 || !Number.isInteger(port)) continue;
            result.push({ port, address: value.substring(0, colon), pid, processName: name, command: '' });
        }
    }
    return result;
}

/** LISTEN 0 128 0.0.0.0:22 0.0.0.0:* users:(("sshd",pid=812,fd=3)); other users' sockets carry no pid. */
export function parseSs(output: string): PortEntry[] {
    const result: PortEntry[] = [];
    for (const line of output.split(/\r?\n/)) {
        const t = line.trim().split(/\s+/);
        if (t.length < 5) continue;
        const colon = t[3].lastIndexOf(':');
        const port = Number(t[3].substring(colon + 1));
        if (colon <= 0 || !Number.isInteger(port)) continue;
        const users = /\("([^"]*)",pid=(\d+)/g;
        let m: RegExpExecArray | null;
        while ((m = users.exec(line)) !== null) {
            result.push({ port, address: t[3].substring(0, colon), pid: Number(m[2]), processName: m[1], command: '' });
        }
    }
    return result;
}

// ---- kill ---------------------------------------------------------------------------------------------------

/** Why this process must not be killed from here, or undefined when it may. */
export function refusal(pid: number, own: number[] = [process.pid, process.ppid]): string | undefined {
    if (own.includes(pid)) return `PID ${pid} is this editor.`;
    if (pid <= 0 || (WINDOWS && pid === 4)) return `PID ${pid} is the operating system.`;
    return undefined;
}

function alive(pid: number): boolean {
    try {
        process.kill(pid, 0);
        return true;
    } catch (e) {
        return (e as NodeJS.ErrnoException).code === 'EPERM';
    }
}

async function waitForExit(pid: number): Promise<boolean> {
    for (let i = 0; i < 50; i++) {
        if (!alive(pid)) return true;
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    return !alive(pid);
}

/** Resolves with undefined when the process is gone, otherwise with the reason it is still there. */
export async function kill(pid: number): Promise<string | undefined> {
    const refused = refusal(pid);
    if (refused) return refused;
    if (!alive(pid)) return undefined;
    const result = WINDOWS
        ? await exec(15, 'taskkill', ['/PID', String(pid), '/F'])
        : await exec(15, 'kill', ['-9', String(pid)]);
    if (await waitForExit(pid)) return undefined;
    const message = result.output.trim();
    return message || `PID ${pid} could not be killed (exit code ${result.exitCode}).`;
}
