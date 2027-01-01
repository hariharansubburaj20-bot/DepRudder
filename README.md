# DepRudder CLI

Plan, start and diagnose a service with its dependencies. Use native processes, Docker Compose, external endpoints or a combination. You can discover projects and run the native workflow with Java 21 alone.

[Runtime guide](docs/runtimes.md) · [Process safety](docs/native-process.md) · [Runnable example](examples/native/deprudder.yaml)

[MIT license](LICENSE) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

## Try without Docker

Build this checkout with JDK 21 on PATH as described below. Read [Orders.java](examples/native/Orders.java) and its manifest first. The sample binds only to loopback and needs port 18743.

```sh
java -jar target/deprudder.jar -C examples/native discover
java -jar target/deprudder.jar -C examples/native plan orders
java -jar target/deprudder.jar -C examples/native doctor orders
java -jar target/deprudder.jar -C examples/native up orders --trust
java -jar target/deprudder.jar -C examples/native status
java -jar target/deprudder.jar -C examples/native logs orders
java -jar target/deprudder.jar -C examples/native down orders --trust
```

Open [order 42](http://127.0.0.1:18743/orders/42) between startup and shutdown. A stopped service before first use is expected. Runtime manifests require DepRudder 0.6.0 or a compatible preview. The old v0.5.0 binaries support Compose.

## Install the CLI

DepRudder was previously called DevSkipper. The CLI works locally without a Cloud account.

### Stable v0.6.0

Download the [stable binaries, dependency inventory and checksums](https://github.com/hariharansubburaj20-bot/DepRudder/releases/tag/v0.6.0). Verify the [GitHub build attestation](RELEASING.md#verify-provenance-and-practice-rollback) and SHA-256 before use. Run `java -jar deprudder-0.6.0.jar --version` with Java 21 or extract the full Windows ZIP. The included orders example needs a JDK 21 on PATH. Use only trusted projects and release active workflows before changing versions.

The installers below default to v0.6.0. Windows executables have no Authenticode signature. Choose the attested JAR if your device requires a publisher-signed executable. [Supported configurations and test coverage](docs/release-0.6.0.md).

### Build DepRudder from this checkout

Use JDK 21. The Maven wrapper downloads Maven and dependencies on the first build. The following example previews the startup plan without starting containers.

**Windows PowerShell**

```powershell
.\mvnw.cmd -B -ntp clean verify
.\deprudder.cmd --version
.\deprudder.cmd -C examples\trading plan trade-service
```

**Linux and macOS**

```sh
./mvnw -B -ntp clean verify
./deprudder --version
./deprudder -C examples/trading plan trade-service
```

Add the checkout directory to your PATH to use `deprudder` in another project. The standalone Java command is `java -jar target/deprudder.jar`. Both the source launchers and newly built packages also accept `devskipper`.

### Install from release downloads

The published v0.5.0 files still identify themselves as **DevSkipper**. Use `devskipper` instead of `deprudder` with those files. Keep `devskipper.yaml` and the `DEVSKIPPER_` environment variable names until everyone using your project has upgraded.

Save and review the appropriate installer from the versioned release. Each verifies the SHA-256 before installing. Use `-Version 0.5.0` on Windows or `VERSION=0.5.0` on Linux only for the [original binaries](https://github.com/hariharansubburaj20-bot/DepRudder/releases/tag/v0.5.0).

**Windows x64** · [install.ps1](https://raw.githubusercontent.com/hariharansubburaj20-bot/DepRudder/v0.6.0/scripts/install.ps1) includes a bundled runtime in the installed ZIP. Run from the download folder. Omit `-AddToPath` to leave your user PATH unchanged. Change the destination to suit your machine.

```powershell
.\install.ps1 -InstallRoot 'D:\Tools\DepRudder' -AddToPath
deprudder --version
```

**Linux and macOS** · [install.sh](https://raw.githubusercontent.com/hariharansubburaj20-bot/DepRudder/v0.6.0/scripts/install.sh) requires Java 21 and curl. Run from the download folder.

```sh
sh ./install.sh
export PATH="$HOME/.local/bin:$PATH"
deprudder --version
```

For a custom location set `PREFIX` to an absolute path before running the shell installer. To uninstall, remove the installed launcher files and versioned JAR from that prefix, or the installed version directory and its PATH entry on Windows. Compose workflow records stay in `~/.devskipper`. Runtime manifests use `~/.deprudder` for local state.

## Upgrading an existing project

- Keep your current checkout and Compose project name. Both commands use the existing workflow records in `~/.devskipper/workflows`. Leave that directory in place.
- New builds read `deprudder.yaml` first and fall back to `devskipper.yaml` if it is absent. An invalid new file stops setup. The trading example keeps the older filename for compatibility.
- The new `DEPRUDDER_URL`, `DEPRUDDER_SYNC_KEY`, `DEPRUDDER_BASELINE_KEY` and source launcher `DEPRUDDER_JAVA_HOME` settings take precedence over their `DEVSKIPPER_` counterparts. Review the destination and rotate or remove stale keys before switching workspaces.
- Doctor JSON retains the `devskipper.doctor.v1` schema. Existing sync, comparison and IDE integrations use the same data formats.

## Try the Windows build

For the published v0.5.0 ZIP, use **Try DevSkipper.cmd** and `DevSkipper.exe`. For a new DepRudder build, extract the whole ZIP, then double-click **Try DepRudder.cmd**. This opens a terminal in the included example and shows a read-only preview. The portable Windows x64 build includes a Java runtime. No installer or global Java change is needed.

You can also open PowerShell in the extracted DepRudder folder and run the following commands. From the source checkout, substitute `.\deprudder.cmd` for `.\DepRudder.exe` after building.

```powershell
.\DepRudder.exe -C examples\trading init --details
.\DepRudder.exe -C examples\trading plan trade-service
```

Expected startup order

```text
STEP  SERVICE        WAIT FOR  NEEDS
1     postgres       healthy   -
2     kafka          healthy   -
3     trade-service  healthy   postgres, kafka
```

To run the demo, start Docker Desktop in Linux container mode. The first run downloads public images and builds the included Spring Boot application, which can take a few minutes. Only the application publishes a host port. The sample password is for this isolated demo.

```powershell
.\DepRudder.exe -C examples\trading doctor
.\DepRudder.exe -C examples\trading up trade-service
.\DepRudder.exe -C examples\trading status
Invoke-RestMethod http://127.0.0.1:18080/
Invoke-RestMethod http://127.0.0.1:18080/actuator/health
.\DepRudder.exe -C examples\trading logs --all --tail 5
.\DepRudder.exe -C examples\trading restart trade-service
.\DepRudder.exe -C examples\trading down trade-service
```

The root endpoint queries PostgreSQL for the database name and Kafka for the broker count. Expect `trades` and `1`. Actuator should return `UP`. If port 18080 is occupied, set `$env:TRADE_PORT = '18081'` before the first run and use that port in the URLs.

## Use your own project

Add the extracted folder to the current shell's PATH. Change into the project containing your Compose file or a subdirectory.

```powershell
$env:Path = "$((Get-Location).Path);$env:Path"
Set-Location D:\path\to\your-project
deprudder init
deprudder plan api
deprudder doctor api
deprudder up api
deprudder logs api --follow
```

Replace `api` with a name from `init`. Press Ctrl+C to leave the log stream. Use `deprudder down api` to release the workflow. Run live commands only on trusted projects. Docker builds, bind mounts and container entry points can execute project code or access local files.

| Command | Behavior |
| --- | --- |
| `setup [SERVICE] [--dry-run]` | Check a checkout and start its configured workflow. |
| `compare --against team\|FILE [--json] [--check]` | Diagnose differences from a team or file baseline. |
| `sync [--with-versions] [--url ORIGIN] [--dry-run] [--offline] [--watch] [--yes]` | Review and optionally send metadata to your workspace. |
| `init [--details] [--json]` | Read local YAML and list service types, declared ports, dependencies and health checks. Details include image, container, environment key names, networks, mount targets, Compose profiles and Spring Boot hints. Writes no project files. |
| `plan SERVICE [--json]` | Show the required subgraph in dependency order and each readiness condition. Works offline, as does `up SERVICE --dry-run`. |
| `doctor [SERVICE] [--offline] [--json]` | Trace toolchain, configuration, runtime and port problems to affected services. Use `--tools-only` for the current project directory. |
| `fix [SERVICE] [--preview] [--offline] [--json]` | Review guided fixes. Use `--apply` instead of preview or JSON to approve a new .env interactively. |
| `up SERVICE [--timeout 120]` | Validate with Compose, create missing containers, start dependencies first and wait for readiness. Timeout is in seconds per container after start. |
| `status [SERVICE] [--json]` | Show running state, health, last exit code, ownership and configured ports. A service filter includes its dependencies. Alias `health`. |
| `logs SERVICE` or `logs --all` | Read stdout and stderr with service prefixes. Add `--tail N` or `--follow`. Defaults to 100 lines per container. Streams are interleaved by arrival. Logs can contain application secrets. |
| `restart SERVICE` | Restart an active, unshared target owned by that workflow, rechecking its dependencies. |
| `down SERVICE` | Release a workflow in reverse dependency order. Keep pre-existing running containers and shared dependencies. Containers, networks, images and volumes stay on disk. |

Use `-C DIR` to set the starting directory, `-f FILE` to specify a file relative to it, and `-p NAME` to select an isolated Compose project name. Use the same options throughout a workflow. Discovery searches the nearest directory first, then its parents. Each directory is checked for `compose.yaml`, `compose.yml`, `docker-compose.yaml` and `docker-compose.yml` in that order. Use `--help` for command syntax and `--no-color` for plain output. Exit codes are 0 for success, 1 for diagnostics or runtime problems and 2 for syntax errors.

## Set up a checkout

From a trusted repository, run `deprudder setup --dry-run` to review the plan, then `deprudder setup`. Without a setup file, pass a service name or let DepRudder choose the single top-level service. For repeatable onboarding, check in `deprudder.yaml` beside the first Compose file.

```yaml
version: 1
target: api
timeout: 180
requireHealthy: true
requirements:
  java: ">=21"
  node: ">=20 <25"
migrations: [migrate]
seed: [fixtures]
links:
  app: http://localhost:8080/
  docs: https://example.org/development
```

Only `version` and `target` are required for a stack without jobs. See [the trading example](examples/trading/devskipper.yaml). Use the same global Compose flags for setup and shutdown. The preview checks declarations offline. Live setup also checks the engine, host ports, environment and readiness. Host tool requirements in this file are enforced. Doctor findings about other host build tools are advisory for container builds. If setup proposes a missing .env, confirm creation, fill the commented keys locally and run setup again.

**Jobs run as Compose services.** Declare each one-shot dependency with `condition: service_completed_successfully`. For the example, api depends on fixtures, fixtures depends on migrate and migrate depends on a healthy database. List those jobs in graph order under `migrations` followed by `seed`. The CLI rejects undeclared or out-of-order jobs. Review the Compose definitions before approving any run. The normal prompt requires `yes` before startup with jobs. For previously reviewed automation only, use `setup --approve-jobs`. The setup file accepts no shell hooks. Other services can still execute their image entrypoints as they do with `up`.

Successful jobs are reused, including on subsequent setup runs. If a migration changes, review the database state and recreate that job deliberately. A failed job stops startup. Setup never rolls back database writes. Use only disposable development data. The target requires a passing health check by default. Set `requireHealthy: false` only to allow a running target without a probe. The timeout is per service. Links are displayed after startup, never opened. Run `deprudder down api` to release the workflow without deleting volumes.

## Compare with a working baseline

```sh
deprudder sync --dry-run --with-versions
deprudder compare --against team --url http://127.0.0.1:8787
deprudder compare --against ./baseline.json --offline --check --json
```

In a workspace with a pinned baseline, open **Compare**, generate a short-lived read key and paste it into the CLI's hidden prompt. An unattended run can use `DEPRUDDER_BASELINE_KEY`. Keep this key separate from the write-only sync key. Use HTTPS outside localhost. Team comparison retrieves just the baseline. Your current environment is compared locally and never uploaded by this command.

Alternatively, export the pinned baseline JSON or save a colleague's `sync --dry-run` JSON privately. Use a path relative to `-C`. Add `--offline` to skip live status when using a file. Use `--check` to exit 1 for differences. Missing runtime data is reported separately. Compare checks services, numeric versions, dependencies, host ports, health, and missing-variable counts. High-priority findings point to potential blockers and include next steps.

Optional `sync --with-versions` adds available numeric host versions for Java, Node.js and Python, and the highest versioned Flyway SQL filename in a single detected `src/main/resources/db/migration` directory under the root or a local build context. Multiple migration folders are ambiguous and skipped. This describes checkout files only. Verify applied database migrations separately. Review the preview before sharing. File names, SQL, credentials, local paths and variable values stay on your machine.

## Environment doctor

Run these commands in your project. A service name limits diagnostics to that service and its required dependencies. Without a name, the doctor checks every selected service. Use the same `-C`, `-p`, `-f` and `--profile` options as your workflow.

```sh
deprudder doctor
deprudder doctor trade-service --offline
deprudder doctor --tools-only
deprudder doctor --json
deprudder fix --preview
```

**Read the evidence first.** The doctor checks the dependency graph, project files, required variables, Compose validation, local Docker status, container health and fixed host ports. A finding lists the downstream services it may affect. A running container without a confirmed health check is reported separately. A completed one-shot dependency with exit code zero is a successful job. Port alternatives are tested on the same address and protocol and can become unavailable later.

**Check your build tools.** The doctor inspects the project root and selected local service folders within it. It also works in a standalone project with a supported manifest. Use `-C path/to/service doctor --tools-only` for a specific folder. Host build tools are optional if you build entirely in Docker. These findings do not block `up`.

- Java checks read JDK release metadata for `JAVA_HOME` and PATH, look for the compiler and detect Maven or Gradle launchers. Common numeric POM properties and Gradle compatibility levels give a minimum. A Gradle toolchain or `.java-version` pins the major version. If Maven reports an invalid `JAVA_HOME`, set it to the JDK directory containing `bin`. Open a new terminal and run `java -version` and `javac -version`. The Windows bundle can inspect the host even when the host JDK is missing.
- Node.js uses `package.json` engines, `.nvmrc` and `.node-version`. Python uses `pyproject.toml`, `.python-version` and `requirements.txt`. Checks query installed binaries on PATH with a short timeout. They never run a project wrapper, install packages or execute a build.
- Numeric pins, comparison operators and simple combined bounds are supported. Version-manager aliases and complex ranges may require manual review. Dynamic builds, inherited properties and container-only runtimes are outside this check.
- `--offline` skips the Docker Engine, live Compose validation and host port binding. Multiple files still require Docker Compose for merging. Offline mode still checks manifest requirements, missing variables and duplicate declarations.

**Preview before writing.** `fix` defaults to a read-only preview. For single-file projects, it can propose a new `.env` with commented placeholders and numeric port assignments for eligible default mappings such as `"${API_PORT:-8080}:80"`. Assignments require one reference to a dedicated, unset port key. Port literals, shared variables, existing files, multi-file overlays and system settings require manual changes.

Run `deprudder fix --apply` with the same options to see the proposal again. Type `yes` at the terminal prompt to create the file. No file is replaced. Review commented keys and supply values locally. Keep `.env` out of Git. Re-run `deprudder doctor` to verify the result. No containers are started or stopped by either command.

The `devskipper.doctor.v1` JSON includes local variable **names**, service names and findings. Treat the report as private. Sync never uploads doctor reports. Doctor and preview exit with 1 for errors and 0 for warnings or clean results. A successful file creation returns 0, even if manual steps remain.

## Compose overrides and profiles

Discovery also picks up the first corresponding override name in the same directory, such as `compose.override.yaml` or `docker-compose.override.yml`. Specify a single `-f` to ignore automatic overrides. Repeat `-f` to merge local files in order and `--profile` to include selected profiles alongside unprofiled services. With no profile filter, DepRudder shows all profiles. Keep these options before the command.

```sh
deprudder -f compose.yaml -f compose.dev.yaml --profile tools plan api
deprudder -f compose.yaml -f compose.dev.yaml --profile tools sync --offline --dry-run
```

Merging requires Docker Compose with `config --format json --no-interpolate --no-env-resolution` support, even for offline commands. A running daemon is only needed for live operations. Single-file discovery and planning still work without Docker.

## Optional workspace sync

From your project, run `deprudder sync --dry-run` to review the JSON locally. For example, to connect a local workspace, create a key in **Connect CLI**, then run the command below. Review the destination, approve the metadata and paste the key into the hidden prompt.

```sh
deprudder sync --url http://127.0.0.1:8787 --watch
```

Omit `--watch` for a single snapshot. Watch checks every 30 seconds and sends changes or a five-minute heartbeat until Ctrl+C. `--offline` skips the Docker status lookup and reports unknown states. **Only `--dry-run` disables sending.** Server URLs require HTTPS except on localhost or 127.0.0.1. For unattended runs provide `DEPRUDDER_URL` and `DEPRUDDER_SYNC_KEY` through your secret manager and pass `--yes`. Never put a key in command arguments, project files or reports.

The upload includes service and dependency names, runtime family, numeric version hints, individual ports, health check presence, state and missing-variable counts. Ranges are omitted. It excludes file paths, raw Compose content, environment entries, logs and image references. Review names for sensitive information. Sync is outbound and opt-in. Other commands work independently of any workspace.

## How Compose lifecycle safety works

- Live startup uses the resolved Compose JSON model and checks it against the offline graph. Compose handles builds, networks and creation with `up --no-start --no-deps --no-recreate`. Docker Engine API calls start, inspect, log and stop individual containers.
- A declared or image-defined health check must pass. A dependency marked `service_completed_successfully` must exit with code zero. With no health check, the CLI explicitly reports that readiness is unverified.
- The local state folder `~/.devskipper/workflows` holds workflow membership, exact container IDs and start timestamps, scoped by endpoint, ordered Compose files and project name. State updates use a lock and file replacement. Changing the project name, moving the checkout or losing the record prevents ownership recognition.
- A failed start leaves earlier containers inspectable. Use `logs` and `status`, then retry `up` or use `down` with the original target. If the process is killed between a Docker start and the state write, an unrecorded container is treated as external.
- To see sharing, run `up trade-service`, `up postgres`, then `down trade-service` in the example. PostgreSQL remains up until `down postgres`. Independently restarted or replaced containers are left alone. Avoid simultaneous manual Docker changes while a workflow is changing.
- Existing containers keep their original configuration and image. Restart reuses them. If you change the image, port or configuration, release the workflow and use native Compose to deliberately rebuild or recreate the affected containers. To remove just the demo containers and network after releasing them, run `docker compose -f examples/trading/compose.yaml down` from the bundle root. This retains the database volume.

## Compose scope

Designed for local Compose projects with one container per service. The Windows build was exercised with Docker Desktop and Linux containers. The JAR targets Java 21 and also accepts local Unix socket contexts. Live Compose use requires the Docker CLI, Compose with JSON config support, and Engine API 1.44 support. TCP, SSH and remote daemons are excluded.

- Custom YAML merge tags, includes, extends, lifecycle hooks, external providers, scaled services and remote builds are outside this version. Startup selects the named service and required dependencies from the chosen profiles. Optional dependencies are skipped.
- Offline checks support common .env assignments, defaults, required variables and passthrough keys. They are conservative about unbound variables. Complex nested expansions and multiline .env syntax may need simplification. Compose performs final validation. Health and service relationships come from Compose and Docker, without inferring undocumented calls from application code.
- Port probes check fixed TCP and UDP publications on the local machine. Dynamic ports, ranges and SCTP are displayed without probing. Status shows declared mappings. Port probes cannot reserve ports or detect every external change.
- Spring Boot and Actuator hints come from Maven or Gradle files under local build contexts or matching service folders. Actuator requires an explicit health check for readiness, as shown in the example. Kafka is managed like other Compose dependencies.
- Project discovery and planning require no Docker daemon or account. The CLI sends no telemetry. Live Docker pulls and builds may use registries and package repositories. Reports omit environment values and health check commands. Treat raw logs and any metadata placed in names or paths as sensitive.

## Build and test from source

Use JDK 21. The Maven wrapper downloads Maven and dependencies on the first build.

```powershell
.\mvnw.cmd clean package
.\deprudder.cmd -C examples\trading init
java -jar target\deprudder.jar --help
```

On Linux or macOS use `sh mvnw clean package` followed by `sh deprudder -C examples/trading init`. The Windows source launcher checks IntelliJ's local .jdks folder. Set `DEPRUDDER_JAVA_HOME` to force a particular JDK. The Maven build uses `JAVA_HOME`.

For the optional live Docker test, set `$env:DEVSKIPPER_DOCKER_TEST = '1'` and run `.\mvnw.cmd test`. It creates a uniquely named temporary Compose project using the public postgres:16-alpine image as a shell fixture. It tests logs, health checks, restart, dependency reuse and cleanup. The full Spring Boot example is separate.

To build the Windows ZIP, run `.\scripts\package-windows.ps1 -Jdk $env:JAVA_HOME` from a Windows x64 source checkout. It writes a Windows ZIP, a standalone JAR and SHA-256 checksums under `dist/v<VERSION>/`. See [Releasing](RELEASING.md) for patch instructions. The Windows executable is unsigned.

Source lives under `src/main/java/dev/devskipper`. The Java entry point retains its original name for compatibility. Start with `DevSkipper` for the commands, `RuntimeManifest` and `RuntimeProject` for configuration, `ServiceWorkflow` for scheduling and `RuntimeProvider` for capabilities. Both paths use `ServiceGraph`. The direct Compose path retains `ComposeReader`, `Project`, `Workflow` and `Engine`. The sample under `examples/trading` has its own Maven project and Dockerfile.

## License

DepRudder's CLI and example are available under the [MIT license](LICENSE). Third-party libraries, the Maven wrapper and any bundled Java runtime retain their own licenses.
