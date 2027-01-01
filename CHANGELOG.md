# DepRudder changelog

## Unreleased

## 0.6.0 - 2027-01-01

- Plan and run native services and hybrid stacks with a reviewed `deprudder.yaml` on Windows and Linux x64. Docker remains optional for native workflows. Both command names and existing Compose projects continue to work.
- Keep shared dependencies running while another workflow uses them. Recover from interrupted startup and restart services promptly after shutdown.
- Bound workspace reads by size and deadline. Check runtime compatibility before sending credentials or metadata and reject ambiguous responses and invalid acknowledgements.
- Installers now select v0.6.0. Run `down` with your existing version before switching. Retain the previous installation and project configuration for rollback.
- Verify the four downloads with [GitHub build attestations and checksums](https://github.com/hariharansubburaj20-bot/DepRudder/blob/v0.6.0/RELEASING.md). The Windows executables have no Authenticode publisher signature.

## 0.6.0-preview.3 - 2027-01-01

- Fix an interrupted startup race. The native supervisor now holds the service lock before receiving a runnable command. Releasing one workflow keeps services used by another workflow running.
- Retain the exit code when a Windows reader briefly blocks replacement of the process state file. The supervisor retries the atomic write while it still owns the service lock.
- Allow immediate Linux restarts when connections to a stopped HTTP service remain in TIME_WAIT. A live listener still blocks startup.
- Apply the 256-service dependency chain limit consistently, including graphs that declare shared prerequisites first. The local manifest limit remains 512 services.
- Exercise offline installs, side-by-side Windows upgrades and rollback from the preview to v0.5.0. Run `down` for active workflows before switching versions. Stable installer defaults are unchanged.
- Verify the GitHub build attestation for each download using the [release guide](https://github.com/hariharansubburaj20-bot/DepRudder/blob/v0.6.0-preview.3/RELEASING.md). The Windows executable does not carry an Authenticode publisher signature.

## 0.6.0-preview.2 - 2026-12-31

- Preserve optional dependency names in runtime snapshots. A change from required to optional now fails `compare --check`. Older runtime snapshots show unknown information where comparison would be misleading.
- Count missing native environment references once per name without including environment names or values in snapshots.
- Check server support before sending new runtime data. Upgrade the receiver first or use `sync --offline --dry-run` locally. Existing Compose sync remains compatible.
- Improve recovery guidance and preserve ownership checks when a native supervisor exits unexpectedly. Review [native process limits](https://github.com/hariharansubburaj20-bot/DepRudder/blob/v0.6.0-preview.2/docs/native-process.md) before switching versions.

## 0.6.0-preview - 2026-12-30

This is an early preview for trusted local development. Use Java 21 and the [Docker-free example](https://github.com/hariharansubburaj20-bot/DepRudder/tree/v0.6.0-preview/examples/native). Review project commands before using `--trust`. Release workflows before upgrading. Detached child processes, remote lifecycle control and live gRPC interoperability remain outside the verified scope.

- Add runtime manifests with native supervisors, observe-only endpoints, Compose mappings, profiles, readiness, discovery and shared workflows.
- Add offline installation and hybrid integration tests, dependency updates, release SBOMs and a vulnerability gate.

- DevSkipper is now DepRudder. The new `deprudder` command and the existing `devskipper` alias share the same workflow state.
- Read `deprudder.yaml` and `DEPRUDDER_*` settings first. Existing setup files and workspace credentials still work.
- New packages use the DepRudder name. Published DevSkipper releases retain their original filenames and version banners.

## 0.5.0 - 2026-12-21

### Team productivity

- Run `devskipper setup` from a checkout. Review requirements, health checks and Compose jobs with `--dry-run`. Migrations and development data jobs require approval.
- Use `compare --against team` or a baseline file for prioritized local differences, JSON output and optional CI checks.
- Opt into numeric toolchain and Flyway checkout versions with `sync --with-versions`. Ordinary sync retains the previous payload.
- The Windows package includes a working devskipper.yaml example.

## 0.4.0 - 2026-12-20

### Environment doctor

- Check Java, JAVA_HOME, Maven and Gradle launchers, Node.js and Python against local manifests. Use `doctor --tools-only` without Docker.
- Trace unhealthy dependencies, configuration failures and port conflicts to affected services. See an available alternative for supported host port conflicts.
- Use `doctor --json` for a local report or `fix --preview` for guided remedies. Only interactive `fix --apply` can create a missing .env after approval. Existing files stay intact.
- The source launchers can fall back to Java on PATH when JAVA_HOME points to a missing installation.

## 0.3.0 - 2026-12-20

### Added

- Merge Compose overrides automatically or select ordered files with repeated `-f`. Filter services with `--profile`.
- Preview metadata with `devskipper sync --dry-run` and connect directly to a workspace with optional watch mode. Sync requires explicit approval.
- Install the CLI with checksum-verified PowerShell and shell scripts. The Windows ZIP includes Java.
- Recognize additional common development images and check ownership against the full ordered list of Compose files.

Single-file offline use stays independent of Docker and any workspace. Multi-file projects require a recent Docker Compose CLI.

## 0.1.1 - 2026-12-19

### Fixed

- Spring Boot detection now handles alternate paths to a project, including Windows short directory names.
- Stable version tags now publish the Windows ZIP, Java 21 JAR and checksums automatically after testing and upload verification.
- Maintainers can rehearse the full release with a verification tag or rerun a missed tag event without moving the tag.

## 0.1.0 - 2026-12-19

First public version of the local DevSkipper CLI.

### Added

- Inspect a Compose project offline with `init` and preview a service's dependencies with `plan`.
- Check environment variables, project files, Docker connectivity and host ports with `doctor`.
- Start only required services, wait for health checks and preserve shared or independently running containers on shutdown.
- Inspect status, stream logs and restart a managed service.
- Try a Spring Boot service with PostgreSQL and Kafka in the trading example.

### Known limits

Use one local Compose file and one container per service. The Windows x64 bundle includes a Java runtime and is unsigned. The standalone JAR needs Java 21.
