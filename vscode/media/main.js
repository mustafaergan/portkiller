// The Port Killer view: search box and table. The extension host scans and kills.
(function () {
    const vscode = acquireVsCodeApi();
    const $ = id => document.getElementById(id);
    const query = $('query'), body = $('rows'), status = $('status'), menu = $('menu'), killButton = $('kill');
    let all = [];
    let shown = [];
    let selected = new Set();      // keys of the selected rows
    let anchor = -1;
    let sort = { column: 'port', ascending: true };

    const key = row => row.port + '|' + row.address + '|' + row.pid;

    function filtered() {
        const words = query.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
        const rows = all.filter(row => {
            const text = [row.port, row.pid, row.processName, row.address, row.command].join(' ').toLowerCase();
            return words.every(word => text.includes(word));
        });
        const c = sort.column;
        rows.sort((a, b) => {
            const d = typeof a[c] === 'number' ? a[c] - b[c] : String(a[c]).localeCompare(String(b[c]));
            return (sort.ascending ? d : -d) || a.port - b.port;
        });
        return rows;
    }

    function render() {
        shown = filtered();
        const keys = new Set(shown.map(key));
        selected = new Set([...selected].filter(k => keys.has(k)));
        body.textContent = '';
        shown.forEach((row, i) => {
            const tr = document.createElement('tr');
            if (selected.has(key(row))) tr.classList.add('selected');
            [row.port, row.pid, row.processName, row.address, row.command].forEach((text, c) => {
                const td = document.createElement('td');
                td.textContent = text;
                if (c === 4) td.title = text;
                tr.appendChild(td);
            });
            tr.addEventListener('click', e => select(i, e));
            tr.addEventListener('contextmenu', e => {
                e.preventDefault();
                if (!selected.has(key(row))) select(i, {});
                menu.hidden = false;
                menu.style.left = Math.min(e.clientX, window.innerWidth - menu.offsetWidth - 4) + 'px';
                menu.style.top = Math.min(e.clientY, window.innerHeight - menu.offsetHeight - 4) + 'px';
            });
            body.appendChild(tr);
        });
        $('empty').hidden = shown.length > 0;
        document.querySelectorAll('th').forEach(th => {
            th.classList.toggle('sorted', th.dataset.sort === sort.column);
            th.classList.toggle('descending', th.dataset.sort === sort.column && !sort.ascending);
        });
        const processes = new Set(all.map(row => row.pid)).size;
        status.classList.remove('error');
        status.textContent = shown.length === all.length
            ? `${all.length} listening ${all.length === 1 ? 'port' : 'ports'}, ${processes} ${processes === 1 ? 'process' : 'processes'}`
            : `${shown.length} of ${all.length} listening ports`;
        killButton.disabled = selected.size === 0;
    }

    function select(i, e) {
        const k = key(shown[i]);
        if (e.shiftKey && anchor >= 0) {
            selected = new Set(shown.slice(Math.min(anchor, i), Math.max(anchor, i) + 1).map(key));
        } else if (e.ctrlKey || e.metaKey) {
            if (selected.has(k)) selected.delete(k); else selected.add(k);
            anchor = i;
        } else {
            selected = new Set([k]);
            anchor = i;
        }
        Array.from(body.children).forEach((tr, n) => tr.classList.toggle('selected', selected.has(key(shown[n]))));
        killButton.disabled = selected.size === 0;
    }

    const selection = () => shown.filter(row => selected.has(key(row)));

    function killSelected() {
        const rows = selection();
        if (rows.length > 0) vscode.postMessage({ type: 'kill', rows });
    }

    menu.addEventListener('click', e => {
        const action = e.target.dataset.action;
        menu.hidden = true;
        if (action === 'kill') killSelected();
        if (action === 'copyPid') vscode.postMessage({ type: 'copy', text: [...new Set(selection().map(row => row.pid))].join(', ') });
    });
    document.addEventListener('click', e => { if (!menu.contains(e.target)) menu.hidden = true; });
    document.querySelectorAll('th').forEach(th => th.addEventListener('click', () => {
        sort = { column: th.dataset.sort, ascending: sort.column === th.dataset.sort ? !sort.ascending : true };
        render();
    }));
    query.addEventListener('input', render);
    $('refresh').addEventListener('click', () => vscode.postMessage({ type: 'refresh' }));
    killButton.addEventListener('click', killSelected);
    document.addEventListener('keydown', e => {
        if (e.key === 'F5') {
            e.preventDefault();
            vscode.postMessage({ type: 'refresh' });
        } else if (e.key === 'Delete' && document.activeElement !== query) {
            killSelected();
        }
    });

    window.addEventListener('message', event => {
        const m = event.data;
        if (m.type === 'rows') {
            all = m.rows;
            render();
        } else if (m.type === 'scanning') {
            status.classList.remove('error');
            status.textContent = 'Scanning…';
        } else if (m.type === 'error') {
            status.classList.add('error');
            status.textContent = m.text;
        }
    });

    vscode.postMessage({ type: 'ready' });
})();
