# Native processes

Use `runtime: process` for a foreground application you can start and stop under your own OS account. Use `external` for an existing server, a Windows service, a systemd unit or a process someone else owns.

On Linux, a service that supports address reuse can restart while connections from its previous run are still closing. A live listener still fails the TCP preflight. Applications that disable address reuse can still report a bind error until the OS releases the port. Windows keeps exclusive preflight behavior.

## First run

For an existing Java service that answers `GET /health` on port 8080, put this in the checkout's `deprudder.yaml`. Replace the JAR path and endpoint with the ones used by your app. Set `LOCAL_DB_PASSWORD` in your local environment before startup.

```yaml
version: "1.0"
project:
  name: orders
  target: api
services:
  api:
    runtime: process
    working-directory: .
    command: ["java", "-jar", "build/orders.jar"]
    environment:
      DB_PASSWORD: {secret: LOCAL_DB_PASSWORD}
    ports: [8080]
    health-check:
      type: http
      url: http://127.0.0.1:8080/health
    startup-timeout: 60
    shutdown-timeout: 5
```

Review every executable, script, build file, profile, dependency and probe before granting `--trust`. The application runs using your account's privileges. No sandbox is created.

```text
deprudder plan api
deprudder doctor api --offline
deprudder up api --trust
deprudder status api
deprudder logs api --tail 50
deprudder logs api --follow
deprudder restart api --trust
deprudder down api --trust
```

Use Ctrl+C to leave log follow. If the application ignores cooperative shutdown, review its status and logs before using `deprudder down api --trust --force`. Forced termination can lose unsaved work. Keep your original manifest and checkout path until shutdown completes.

## Choosing a command

Each list item is one argument. Quote numeric arguments. The executable is resolved before starting the process. Bare names search absolute host PATH entries, excluding the service working directory and paths beneath it. Use an explicit path for an executable in the checkout, including a local virtual environment. The working directory must be inside the checkout.

| Application | Example argument list |
| --- | --- |
| Node.js | `["node", "server.js"]` |
| Python | `["python3", "-m", "orders"]` |
| .NET | `["dotnet", "Orders.dll"]` |
| Java | `["java", "-jar", "orders.jar"]` |
| Unix Maven wrapper | `["./mvnw", "spring-boot:run"]` |
| Unix Gradle wrapper | `["./gradlew", "--no-daemon", "bootRun"]` |
| Windows Maven wrapper | `["cmd.exe", "/d", "/c", "mvnw.cmd", "spring-boot:run"]` |
| Windows Gradle wrapper | `["cmd.exe", "/d", "/c", "gradlew.bat", "--no-daemon", "bootRun"]` |
| Go, Rust or another native executable | `["./bin/orders"]` or `["./bin/orders.exe"]` |
| PowerShell | `["pwsh", "-NoProfile", "-File", "./start.ps1"]` |
| POSIX shell | `["sh", "./start.sh"]` |

These are configuration examples. Install the required runtime and check that the application stays in the foreground. Avoid shared build daemons. Prefer a built executable or JAR for reliable process ownership. On Windows, use an installed `.exe` or name a trusted script interpreter explicitly. Windows Store aliases are skipped during PATH lookup. Explicit interpreters apply their own quoting and expansion rules. Never pass untrusted strings to an interpreter.

## What persists

Each running service has one small Java supervisor. Its classpath comes from the same CLI installation. The supervisor has a 48 MiB Java heap ceiling plus JVM overhead. It holds a file lock under `~/.deprudder/runtime/<checkout-id>/<service-id>/` and accepts a stop request for the active run only. It opens no control port. The launcher passes command, working directory and environment over a private pipe. The state file records a run ID, PID, process start time, lifecycle state and exit code. Use a private local home directory with OS permissions that exclude other users.

The supervisor keeps the original process handle and tracks observed child processes. Closing the CLI leaves the supervisor running. An unexpected application exit is recorded as `exited`. Review the exit code and logs, then use `up` to start it again. There is no automatic crash retry.

### Recover after interrupting the CLI

The supervisor acquires its service lock before accepting a launch command. If the launcher exits before that exchange completes, the missing command cannot run later. Once the command has been delivered the service may continue starting. Use `status`, wait for startup to settle and run `down` on the original target with the original profile and `--trust`. This releases partial work while preserving services still needed by other workflows.

If a shutdown client is interrupted, allow the configured grace period to finish, inspect `status` and retry `down` to release the workflow. An active supervisor can still act on the original request. If a different command holds the project lock, let it finish first. Avoid switching versions or deleting state during recovery.

### Recover after losing the supervisor

1. Run `deprudder status orders` from the original checkout with the same profile. If startup is still in progress, wait and recheck. If the supervisor disappeared while the original process may still be alive, the state is `unknown`.
2. Confirm the application’s identity and inspect its children using OS tools. Close the application through its own controls. DepRudder refuses to take over or terminate a process by stored PID, even with `--force`. Keep the local state files intact.
3. Recheck status. Once the original process is gone and you have checked for remaining children, release the workflow with `deprudder down orders --trust` before starting again. If ownership remains uncertain, leave the workflow in place and contact the process owner.

Windows shutdown requests EOF on stdin. Programs which ignore EOF can require explicit force. On systems supporting normal process termination, shutdown also requests it for the tracked tree. An explicit force request takes effect after the configured grace period. Child discovery uses process snapshots. Very fast forks, detached daemons, inaccessible process metadata and abrupt supervisor termination can leave untracked descendants. Use an external service manager where OS-level process containment or restart across reboot is required.

## Environment and logs

The CLI passes selected OS paths, home and temporary directories, locale, and toolchain locations including `JAVA_HOME` to the worker. Configure additional variables explicitly. `DEPRUDDER_*` and `DEVSKIPPER_*` names are reserved. Keep credentials out of arguments because OS process listings can expose them. Use secret references in the environment.

The supervisor combines stdout and stderr as UTF-8, masks configured values and their variable references, and strips control characters before writing. Lines over 8,192 characters are omitted. It retains the current log and one previous file of up to 1 MiB each. Rotation can drop older messages during bursts. Disk errors can interrupt capture. Redaction cannot recognize arbitrary encoded, transformed or application-generated credentials. Prevent secret logging in the application and review output before sharing it.

## Evidence

`NativeProcessTest` uses real Java child processes, a separate launcher JVM and temporary local storage. The focused suite passed on Windows with JDK 21. It covers exit codes, restart, EOF, shutdown timeout, explicit force, child cleanup, unsafe and stale identity, private environment transfer, redaction, rotation and follow. Other OS signal paths and the non-Java examples require validation on the intended host.
