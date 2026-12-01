package com.optona.portkiller;

/** One listening socket and the process that owns it. {@code command} is the command line, or the executable path, or empty. */
record PortEntry(int port, String address, long pid, String processName, String command) {

    PortEntry withCommand(String newCommand) {
        return new PortEntry(port, address, pid, processName, newCommand);
    }

    String describe() {
        return (processName.isEmpty() ? "process" : processName) + " (PID " + pid + ") on port " + port;
    }
}
