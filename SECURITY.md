# Security

Use the latest published patch. DepRudder is intended for trusted local development projects. Live commands can run code, pull images and mount host files. Treat application logs as sensitive.

Doctor reports can include service names and missing variable names. Keep them local. Use a trusted PATH when checking runtimes. Review every line of a proposed .env before confirming creation and keep the file out of Git. The doctor never needs secret values pasted into a prompt.

## Runtime manifests

Discovery and planning do not run application scripts. Review all profiles, builds, executables, arguments, scripts, probes, endpoint URLs and environment references before using `--trust`. This flag authorizes execution with your OS permissions for one invocation. It creates no sandbox. Use a trusted PATH. Prefer local read-only endpoints. Use `--offline` with doctor, compare and sync for restricted network environments. The host allowlist applies to built-in probes only. Commands, package managers, containers and the OS DNS resolver have their own network access.

Keep the user home and event logs private. Launch arguments may appear in process listings. Masking is best effort. See [native process safety](docs/native-process.md) before terminating a service or sharing output. Legacy Compose lifecycle commands still assume a trusted checkout, including all overlays. Avoid granting access to an untrusted Docker socket.

## Reporting a vulnerability

Use **Security → Report a vulnerability** on the GitHub repository when available. If the private reporting link is unavailable, open a public issue requesting a private contact method without posting vulnerability details.

In a private report include the affected version, operating system, Docker and Compose versions, impact and reproduction steps using synthetic data. Remove credentials, private logs and personal paths. Never attach your .env file.
