# Services across runtimes

The optional runtime manifest is supported by v0.6.0 on Windows and Linux x64. The published v0.5.0 binaries predate this feature. Start with the [native orders example](../examples/native/deprudder.yaml) and JDK 21 on PATH.

| Runtime | Operations | Prerequisites |
|---|---|---|
| `process` | Start, observe, stream combined logs, restart and release owned foreground processes | Local executable, writable private state and application tools |
| `external` | Observe TCP, HTTP(S) or gRPC endpoints only | Read-only endpoint and approval outside loopback |
| `docker-compose` | Delegate lifecycle, logs, health and internal dependencies to the existing Compose workflow | Local Docker CLI, Compose and Engine for live operations |

IDE processes, systemd units, Windows services, VMs and managed databases can expose an external endpoint. The original owner retains lifecycle control. SSH, Kubernetes, Podman, OpenShift and Nomad have no control adapters.

## Review the graph

Run `deprudder -C path/to/checkout discover`. Repeat `--root ../another-repo` for additional roots. Evidence includes relative paths and root numbers in input order. Build files and scripts are candidates. The scan skips symlinks and common build and package directories and reports incomplete scans after permission errors, depth 20, 50,000 entries or 2,000 candidates. Confirm services and dependencies explicitly. Probes do not infer edges.

`init` uses a version 1.0 manifest directly under the selected directory. Otherwise it retains Compose discovery including parent directories and falls back to candidates. Legacy version 1 setup files still use Compose. Pass `-f` to select Compose directly, including ordered overlays, profiles and project-name override. A manifest mapping points at one Compose file. Internal service dependencies appear in direct Compose plans. The outer plan shows declared mappings.

## Configure an existing project

This template assumes a built JAR, an existing Compose file and an approved database address. Omit the broker and its dependency edge if unused.

```yaml
version: "1.0"
project: {name: orders, target: api}
services:
  database:
    runtime: external
    health-check: {type: tcp, host: db.internal, port: 5432, timeout: 2, retries: 2}
  broker:
    runtime: docker-compose
    compose-file: infra/compose.yaml
    service: kafka
  catalog:
    runtime: external
    health-check: {type: http, url: "http://127.0.0.1:8082/health", retries: 2}
  api:
    runtime: process
    working-directory: ./backend
    command: [java, -jar, orders.jar]
    environment:
      DB_USER: "${DEV_USER}"
      DB_PASSWORD: {secret: DEV_DB_PASSWORD}
      MODE: development
    depends-on: [database, broker]
    optional-depends-on: [catalog]
    ports: [8080]
    health-check:
      type: http
      url: http://127.0.0.1:8080/health
      interval-ms: 450
      timeout: 2
    startup-timeout: 45
    shutdown-timeout: 5
profiles:
  integration:
    services:
      api:
        environment: {MODE: integration}
        startup-timeout: 90
```

Selected profiles apply in command-line order. Environment keys merge and other fields replace. Overlays can only override existing services and cannot change runtime. Only selected overlays are validated. Working directories and Compose files must stay inside the checkout. Quote numeric arguments. Environment values accept `${NAME}` and `{secret: NAME}`. Commands use literal argument lists. DepRudder and DevSkipper variables are reserved.

```sh
deprudder --profile integration init --details
deprudder --profile integration graph api
deprudder --profile integration doctor api --offline
deprudder --profile integration doctor api --allow-host db.internal
deprudder --profile integration up api --trust --allow-host db.internal
deprudder --profile integration status api --allow-host db.internal
deprudder --profile integration logs api --tail 50
deprudder --profile integration restart api --trust --allow-host db.internal
deprudder --profile integration down api --trust
```

Use `setup --dry-run` and `setup --trust` with a configured project target. Review overlays, builds and all referenced code before granting trust for each invocation. Legacy Compose commands retain their prior trust model. `fix` provides guidance without writing manifest secrets. A nonzero doctor exit indicates errors. Status reports individual failures as data. Select a target to avoid checking unrelated runtimes.

## Checks and limits

- TCP reports connectivity. HTTP and HTTPS GET require 2xx for readiness. Redirects, embedded credentials, fragments and URL queries are disallowed. Use endpoints with no side effects. Only literal 127.0.0.1 and ::1 are allowed by default. Other hosts including localhost need `--allow-host HOST`. OS network controls still govern DNS, proxies, commands and containers.
- HTTPS uses JVM trust and hostname verification. Have administrators provision trusted roots and any client identity. The `TlsSmoke` fixture uses disposable test-only identities. Keep real credentials out of arguments.
- `health-check: {type: grpc, host: rpc.internal, port: 443}` requires an absolute `--grpc-probe` path to a trusted [grpc_health_probe](https://github.com/grpc-ecosystem/grpc-health-probe) and host approval. DepRudder requests TLS and interprets success as SERVING. The helper has its own trust configuration. Live gRPC interoperability is unverified.
- A native `health-check: {type: command, command: [./check], timeout: 3}` requires `--trust`. Zero exit indicates readiness. Output is discarded. Use short foreground commands. Sync and compare skip command probes. Without a probe a running process has unknown readiness.
- Limits are 512 services, chains of 256 and four workers for independent startup and status. Compose mutations serialize within a manifest. Required failures block dependents. Optional failures generate warnings. Shared dependencies survive until their last release.
- As of 0.6.0-preview.3 the depth check counts the full chain through shared dependencies in every declaration order. If an older version accepted a longer chain, release that workflow with the original CLI before reducing its depth.
- The readiness limit defaults to 120 seconds. The smaller of `--timeout` and the configured startup timeout applies. Probes default to 2 seconds and 350 ms between attempts. Positive `retries` limits additional attempts. DNS, process handshakes, individual nested Compose steps and builds can increase elapsed time. There is no automatic crash restart.
- Use `logs --all` for a snapshot. Follow one managed service at a time. On partial startup inspect status and logs, then release the original target. Other branches might already be running. See [native process management](native-process.md) for shutdown behavior.
- Keep the same checkout, user, profile, files and Docker context through shutdown. Release before changing them. Running processes are reused by name. Restart explicitly to apply process configuration changes. The local event log records requested actions, names and times. It is diagnostic evidence only.
- Review `sync --offline --dry-run` locally. Manifest nodes add runtime to the service projection. Commands, probe URLs, secrets, working directories, logs and PIDs are excluded. Names and ports can still be sensitive. The CLI checks `GET /api/capabilities` for `runtimeSnapshots` version 2 or later before sending a full manifest snapshot. An older receiver needs an upgrade. Direct Compose sync retains its original format. No trace payload is sent.

Manifest snapshots keep all dependency names in `deps`. The `optionalDeps` list identifies the optional subset. An empty list means all dependencies are required. Its absence on an older manifest means the types and native missing-setting count are unverified. Comparison reports them as unknown. The new `missing` count includes each distinct unset or empty native environment reference once, without sending its name or value. Runtime manifests support up to 512 services locally and 120 per sync. Use `sync --offline --dry-run` for a completely local preview.

## Install and remove

Transfer the shaded JAR and a trusted checksum. Verify it against an authenticated source and run `java -jar deprudder-VERSION.jar` with Java 21. Native operation requires no global installation, Cloud account, database or Docker. For offline installation place the JAR and SHA256SUMS together and use `ASSET_DIR`, `VERSION` and a writable absolute `PREFIX` with `sh scripts/install.sh`. The Windows installer accepts `-AssetDirectory`, `-Version` and `-InstallRoot` for an offline ZIP. Its bundled runtime runs the CLI. Each application needs its own tools. Source builds require Maven artifacts or an approved mirror or cache.

Release all workflows before moving or upgrading. Keep the previous distribution for rollback. Uninstall versioned binaries and their PATH entries. Inspect supervisors before removing private state. Native records live in `~/.deprudder/runtime` and Compose ownership in `~/.devskipper/workflows`. Deleting active records can prevent safe shutdown.

## Reproduce checks

Build with JDK 21 using `./mvnw -B -ntp -Psbom clean verify` or `.\mvnw.cmd` on Windows. Set `DEVSKIPPER_DOCKER_TEST=1` for live Compose tests.

```sh
java -cp target/deprudder.jar scripts/RuntimeSmoke.java target/deprudder.jar
java scripts/TlsSmoke.java target/deprudder.jar
sh scripts/test-offline.sh target/deprudder.jar
java -cp target/deprudder.jar scripts/RuntimeSmoke.java target/deprudder.jar --hybrid
```

The shell check requires a Docker-free environment. The hybrid check requires local Docker, Compose and fixture images. It starts separate PostgreSQL, Kafka under Compose, a Java backend and a native HTTP frontend. It checks connectivity, Kafka's topic-list health check, HTTP traffic and ownership. It does not test message production or SQL transactions. Windows 11 x64, Ubuntu under WSL2 and isolated Linux JDK environments have run the native acceptance flow. Other editions, macOS and ARM64 remain unverified.

## Preview 3 local measurements

From the repository root after a build, use PowerShell 7 to collect one row per invocation.

```powershell
./scripts/benchmark-runtime.ps1 -Jar target/deprudder.jar -Runs 3
```

Each invocation starts a new JVM with a 128 MiB heap ceiling and two active processors. The script generates binary trees of stopped native services, runs `plan n0 --json` and `status n0 --json` and checks the results. The measured time includes JVM startup, manifest parsing and JSON output. No service is launched. Status reads local ownership records with four workers and performs no network probes.

Windows 11 x64, Core i5-11320H, 8 GB RAM, Microsoft OpenJDK 21.0.13.1. All 24 commands succeeded. Numbers show medians across three runs per command and the highest observed process working set, sampled every 10 ms. CPU time sums work across threads. Other tasks shared this machine.

| Services | Command | Wall ms | CPU ms | Peak MiB |
| ---: | --- | ---: | ---: | ---: |
| 10 | plan | 1430 | 1750 | 99.0 |
| 10 | status | 1417 | 1766 | 92.9 |
| 50 | plan | 1258 | 1859 | 81.8 |
| 50 | status | 1370 | 1844 | 83.5 |
| 120 | plan | 1452 | 2234 | 85.5 |
| 120 | status | 1251 | 2125 | 87.4 |
| 512 | plan | 1648 | 3453 | 103.3 |
| 512 | status | 1477 | 3000 | 105.5 |

In one separate Windows JAR acceptance run, starting two native HTTP services against a loopback TCP fixture took 3.83 s through readiness. Restarting the frontend took 3.74 s and releasing both took 2.16 s. These local samples cannot establish capacity for hundreds of running applications. Each active native service adds its own supervisor and application memory.
