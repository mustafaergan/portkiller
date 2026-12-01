# MyDebug Port Killer

IntelliJ IDEA plugin: see which process is listening on which port and kill it without leaving the IDE.

For the "address already in use" moments: a server that did not shut down, a debug session that left its port behind.

[Türkçe](README.tr.md)

Also for VS Code: the same panel as an extension, in [`vscode/`](vscode/README.md).

## What it does

- **Port Killer** tool window (bottom): every listening TCP port with its address, PID, process name and command line.
- Search by port, PID, process name or any part of the command line.
- Kill the selected processes from the toolbar, with `Delete` or from the context menu. Nothing is killed without
  confirmation; the IDE itself and the operating system process are refused.
- **Tools | Kill Process on Port…**: type a port number, see who listens there and free it.
- `F5` lists the ports again.

## How it works

The plugin uses the tools of the operating system and nothing leaves your machine.

| System | Ports | Kill |
|---|---|---|
| Windows | `netstat -ano`, names from the JVM and `tasklist`, command lines from one CIM query | the JVM's `destroyForcibly`, then `taskkill /F` |
| macOS, Linux | `lsof -nP -iTCP -sTCP:LISTEN`, or `ss -ltnp` when `lsof` is missing | the JVM's `destroyForcibly`, then `kill -9` |

A process of another user or a system service can only be killed when the IDE runs with enough rights
(as administrator on Windows).

## Build

    ./gradlew buildPlugin     # build/distributions/portkiller-<version>.zip
    ./gradlew verifyPlugin    # Plugin Verifier against the oldest supported and the local IDE

Building needs JDK 25 (the 2026.2 platform); the plugin itself runs on IntelliJ IDEA 2025.1 and later.

Install: *Settings | Plugins | ⚙ | Install Plugin from Disk…* and pick the zip.

## License

Apache-2.0
