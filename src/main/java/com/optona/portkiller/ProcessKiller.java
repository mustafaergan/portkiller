package com.optona.portkiller;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Kills a process by PID. Has no IDE dependency; blocks, so it must run off the UI thread. */
final class ProcessKiller {

    private ProcessKiller() {}

    /** Why this process must not be killed from here, or {@code null} when it may. */
    static String refusal(long pid) {
        if (pid == ProcessHandle.current().pid()) return "PID " + pid + " is this IDE.";
        if (pid <= 0 || (PortScanner.WINDOWS && pid == 4)) return "PID " + pid + " is the operating system.";
        return null;
    }

    /** Returns {@code null} when the process is gone, otherwise the reason it is still there. */
    static String kill(long pid) {
        String refusal = refusal(pid);
        if (refusal != null) return refusal;

        Optional<ProcessHandle> handle = ProcessHandle.of(pid);
        if (handle.isPresent()) {
            ProcessHandle h = handle.get();
            if (h.destroyForcibly() && waitForExit(h)) return null;
        } else if (!PortScanner.WINDOWS) {
            return null; // already gone
        }

        // The JVM could not do it (another user's process, a service): ask the operating system and report its answer.
        try {
            PortScanner.Exec exec = PortScanner.WINDOWS
                    ? PortScanner.exec(15, "taskkill", "/PID", Long.toString(pid), "/F")
                    : PortScanner.exec(15, "kill", "-9", Long.toString(pid));
            Optional<ProcessHandle> after = ProcessHandle.of(pid);
            if (exec.exitCode() == 0 && (after.isEmpty() || waitForExit(after.get()))) return null;
            if (after.isEmpty() && handle.isEmpty() && exec.exitCode() != 0 && !stillListed(pid)) return null;
            String message = exec.output().trim();
            return message.isEmpty() ? "PID " + pid + " could not be killed (exit code " + exec.exitCode() + ")." : message;
        } catch (IOException e) {
            return "PID " + pid + " could not be killed: " + e.getMessage();
        }
    }

    private static boolean waitForExit(ProcessHandle handle) {
        try {
            handle.onExit().get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // timeout: checked below
        }
        return !handle.isAlive();
    }

    /** For processes the JVM cannot see at all: is the PID still holding a port? */
    private static boolean stillListed(long pid) {
        try {
            for (PortEntry e : PortScanner.scan()) if (e.pid() == pid) return true;
            return false;
        } catch (IOException e) {
            return true;
        }
    }
}
