package com.optona.portkiller;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lists the listening TCP ports with the tools of the operating system: {@code netstat} on Windows, {@code lsof}
 * (or {@code ss}) elsewhere. Has no IDE dependency; everything here blocks and must run off the UI thread.
 */
final class PortScanner {

    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    record Exec(int exitCode, String output) {}

    private PortScanner() {}

    static List<PortEntry> scan() throws IOException {
        List<PortEntry> raw = WINDOWS ? scanWindows() : scanUnix();
        Map<Long, String> tasklist = null;
        Map<Long, String[]> info = new HashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        List<PortEntry> result = new ArrayList<>();
        for (PortEntry e : raw) {
            if (!seen.add(e.port() + "|" + e.address() + "|" + e.pid())) continue;
            String[] nameAndCommand = info.computeIfAbsent(e.pid(), PortScanner::processInfo);
            String name = nameAndCommand[0].isEmpty() ? e.processName() : nameAndCommand[0];
            if (name.isEmpty() && WINDOWS) {
                if (tasklist == null) tasklist = tasklist();
                name = tasklist.getOrDefault(e.pid(), "");
            }
            result.add(new PortEntry(e.port(), e.address(), e.pid(), name, nameAndCommand[1]));
        }
        result.sort(Comparator.comparingInt(PortEntry::port).thenComparing(PortEntry::address));
        return result;
    }

    /**
     * Windows does not give the command line through {@link ProcessHandle}; one CIM query fetches it for all rows.
     * Slow (it starts PowerShell), so it runs as a second step after the table is already shown. Returns pid -> command line.
     */
    static Map<Long, String> windowsCommandLines(List<PortEntry> entries) {
        Map<Long, String> result = new HashMap<>();
        if (!WINDOWS) return result;
        Set<Long> pids = new TreeSet<>();
        for (PortEntry e : entries) if (e.pid() > 4) pids.add(e.pid());
        if (pids.isEmpty()) return result;
        StringBuilder filter = new StringBuilder();
        for (long pid : pids) {
            if (filter.length() > 0) filter.append(" OR ");
            filter.append("ProcessId=").append(pid);
        }
        // UTF-8 output (read back as UTF-8 by exec): the console code page, e.g. 857 on Turkish Windows, would garble
        // non-ASCII command lines.
        String script = "[Console]::OutputEncoding = [Text.Encoding]::UTF8; "
                + "Get-CimInstance Win32_Process -Filter '" + filter + "' | ForEach-Object { "
                + "'' + $_.ProcessId + [char]9 + $_.CommandLine }";
        try {
            Exec exec = exec(20, "powershell", "-NoProfile", "-NonInteractive", "-Command", script);
            for (String line : exec.output().split("\\R")) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                try {
                    String commandLine = line.substring(tab + 1).trim();
                    if (!commandLine.isEmpty()) result.put(Long.parseLong(line.substring(0, tab).trim()), commandLine);
                } catch (NumberFormatException ignored) {
                    // a wrapped line of a multi-line command line
                }
            }
        } catch (IOException ignored) {
            // the table simply keeps the executable path
        }
        return result;
    }

    // ---- Windows ----------------------------------------------------------------------------------------------

    private static List<PortEntry> scanWindows() throws IOException {
        return parseNetstat(exec(20, "netstat", "-ano").output());
    }

    /**
     * {@code TCP    0.0.0.0:8080    0.0.0.0:0    LISTENING    1234}. The state word is translated on some Windows
     * languages, so a listener is recognised by its remote address (port 0) instead.
     */
    static List<PortEntry> parseNetstat(String output) {
        List<PortEntry> result = new ArrayList<>();
        for (String line : output.split("\\R")) {
            String[] t = line.trim().split("\\s+");
            if (t.length < 5 || !t[0].equalsIgnoreCase("TCP")) continue;
            if (!t[2].endsWith(":0")) continue;
            int colon = t[1].lastIndexOf(':');
            if (colon <= 0) continue;
            try {
                int port = Integer.parseInt(t[1].substring(colon + 1));
                long pid = Long.parseLong(t[t.length - 1]);
                result.add(new PortEntry(port, t[1].substring(0, colon), pid, "", ""));
            } catch (NumberFormatException ignored) {
                // not a socket line
            }
        }
        return result;
    }

    /** {@code "svchost.exe","1234","Services","0","12,345 K"}: names of the processes ProcessHandle may not show. */
    private static Map<Long, String> tasklist() {
        Map<Long, String> result = new HashMap<>();
        try {
            for (String line : exec(20, "tasklist", "/FO", "CSV", "/NH").output().split("\\R")) {
                String[] cells = line.split("\",\"");
                if (cells.length < 2) continue;
                try {
                    result.put(Long.parseLong(cells[1].replace("\"", "").trim()), cells[0].replace("\"", "").trim());
                } catch (NumberFormatException ignored) {
                    // header or message line
                }
            }
        } catch (IOException ignored) {
            // names stay empty
        }
        return result;
    }

    // ---- macOS / Linux ----------------------------------------------------------------------------------------

    private static List<PortEntry> scanUnix() throws IOException {
        try {
            Exec lsof = exec(20, "lsof", "-nP", "-iTCP", "-sTCP:LISTEN", "-Fpcn");
            List<PortEntry> result = parseLsof(lsof.output());
            // lsof exits with 1 when nothing matches, and also when it may not look; fall through to ss then.
            if (!result.isEmpty()) return result;
        } catch (IOException ignored) {
            // lsof is not installed
        }
        return parseSs(exec(20, "ss", "-ltnpH").output());
    }

    /** Field output: {@code p<pid>}, {@code c<command>}, then one {@code n<address>:<port>} per socket. */
    static List<PortEntry> parseLsof(String output) {
        List<PortEntry> result = new ArrayList<>();
        long pid = -1;
        String name = "";
        for (String line : output.split("\\R")) {
            if (line.length() < 2) continue;
            String value = line.substring(1);
            switch (line.charAt(0)) {
                case 'p' -> {
                    try { pid = Long.parseLong(value); } catch (NumberFormatException e) { pid = -1; }
                    name = "";
                }
                case 'c' -> name = value;
                case 'n' -> {
                    int colon = value.lastIndexOf(':');
                    if (pid < 0 || colon <= 0) continue;
                    try {
                        result.add(new PortEntry(Integer.parseInt(value.substring(colon + 1)),
                                value.substring(0, colon), pid, name, ""));
                    } catch (NumberFormatException ignored) {
                        // not an address
                    }
                }
                default -> { }
            }
        }
        return result;
    }

    private static final Pattern SS_USER = Pattern.compile("\\(\"([^\"]*)\",pid=(\\d+)");

    /** {@code LISTEN 0 128 0.0.0.0:22 0.0.0.0:* users:(("sshd",pid=812,fd=3))}; other users' sockets carry no pid. */
    static List<PortEntry> parseSs(String output) {
        List<PortEntry> result = new ArrayList<>();
        for (String line : output.split("\\R")) {
            String[] t = line.trim().split("\\s+");
            if (t.length < 5) continue;
            int colon = t[3].lastIndexOf(':');
            if (colon <= 0) continue;
            int port;
            try { port = Integer.parseInt(t[3].substring(colon + 1)); } catch (NumberFormatException e) { continue; }
            Matcher m = SS_USER.matcher(line);
            while (m.find()) {
                result.add(new PortEntry(port, t[3].substring(0, colon), Long.parseLong(m.group(2)), m.group(1), ""));
            }
        }
        return result;
    }

    // ---- shared -----------------------------------------------------------------------------------------------

    /** {@code {name, command}} as far as the JVM can see the process; empty strings otherwise. */
    private static String[] processInfo(long pid) {
        if (WINDOWS && pid == 0) return new String[] {"System Idle Process", ""};
        if (WINDOWS && pid == 4) return new String[] {"System", ""};
        Optional<ProcessHandle> handle = ProcessHandle.of(pid);
        if (handle.isEmpty()) return new String[] {"", ""};
        ProcessHandle.Info info = handle.get().info();
        String path = info.command().orElse("");
        String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        return new String[] {name, info.commandLine().orElse(path)};
    }

    /** Runs a command, returns its output (stdout and stderr together). The process is killed after the timeout. */
    static Exec exec(int timeoutSeconds, String... command) throws IOException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getOutputStream().close();
        CompletableFuture<?> watchdog = CompletableFuture.runAsync(process::destroyForcibly,
                CompletableFuture.delayedExecutor(timeoutSeconds, TimeUnit.SECONDS));
        try {
            String output = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset());
            int exit;
            try {
                exit = process.waitFor(5, TimeUnit.SECONDS) ? process.exitValue() : -1;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exit = -1;
            }
            return new Exec(exit, output);
        } finally {
            watchdog.cancel(false);
        }
    }
}
