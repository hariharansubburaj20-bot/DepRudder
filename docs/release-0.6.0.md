# DepRudder CLI 0.6.0 verification

The supported native runtime targets are Windows x64 and Linux x64 with Java 21. The Windows ZIP bundles the launcher runtime. Applications started by a manifest still need their own tools. macOS, ARM, and remote process management are outside the tested native matrix. Review [runtime limits](runtimes.md) and [process ownership](native-process.md) before running a repository for the first time.

## Candidate assessment

These results cover the local CLI and its optional workspace client. The [tag workflow](https://github.com/hariharansubburaj20-bot/DepRudder/actions/workflows/release.yml) must also pass on the release commit. Inspect that run for Linux, Docker, TLS, vulnerability databases and published asset provenance.

| Area | Result | Evidence and scope |
| --- | --- | --- |
| Functional completeness | PASS | Packaged Windows launcher exercised discovery, configuration, planning, diagnostics, trusted lifecycle, status and logs in RuntimeSmoke. |
| Architecture | PASS | One local planner delegates to runtime adapters. External endpoints are observation only. Native acceptance runs without a container engine. |
| Code quality | PASS | Java 21 clean verify and workflow lint. Shared deadline and size checks apply to sync and baseline reads. |
| Authentication | PASS | CloudSyncTest covers origin validation, capability probing without credentials and rejection after revocation. |
| Authorization | PASS | Untrusted startup and shutdown refused. Shared and external dependencies retain their owner. |
| Tenant isolation | NOT APPLICABLE | No multi-tenant server in this package. Run as an ordinary local user and protect its home directory. |
| Data integrity | PASS | Atomic process records, invalid acknowledgements, stale heartbeats, interrupted startup and ownership recovery are exercised. |
| Security vulnerabilities | PASS | The [v0.6.0 tag run](https://github.com/hariharansubburaj20-bot/DepRudder/actions/runs/53174010221) passed the high and critical vulnerability gate on its CycloneDX inventory. This is a point-in-time scan. |
| Privacy | PASS | Metadata tests exclude credentials, environment contents, host paths, private images and health commands. Sync is explicit. |
| Error handling | PASS | Loopback tests cover oversized, stalled, duplicate and trailing responses, malformed IDs and unsupported servers. |
| Reliability | PASS | RuntimeSmoke verifies restart, dependency sharing, interruptions, rejection paths and cleanup. |
| Scalability | PASS | Tested stopped service graphs to 512 nodes. Deeper chains than 256 and oversized manifests are refused. Workspace snapshots have a separate 120-service ceiling. |
| Performance | PASS | 40 cold commands returned complete results. See the bounded measurement below. |
| Critical tests | PASS | 64 Windows tests passed. All 67 Linux tests passed with Docker enabled. Publishing tests exercise interruptions and digest refusal. |
| Accessibility | PASS | Keyboard commands, line-oriented text, JSON and explicit status names work without interpreting color. OS screen reader behavior remains unverified. |
| Observability | PASS | Status, diagnostics, log tails and nonzero failure exits exercised against live local services. |
| Reproducible installation | PASS | Built from the Maven wrapper and packaged with jpackage. Verified both command names and an offline plan. No byte-for-byte reproducibility claim. |
| Backup and recovery | PASS | Interrupted starts and retained dependency recovery tested. Keep manifests in version control and back up service data separately. Runtime records are machine-specific. |
| Rollback | PASS | Installed v0.5.0, upgraded side by side, removed the new installation and verified the earlier command again. Stop owned services before switching. |
| Documentation | PASS | [Quick start](../README.md), [release procedure](../RELEASING.md) and [changelog](../CHANGELOG.md) cover both installations and compatibility. |

The first Windows job saw the suggested port become unavailable before the test could claim it. The unchanged tag passed on rerun. The follow-up test fixture on main binds loopback below the default ephemeral range. It still verifies refusal after a port is taken and successful application after the listener closes. The release binaries are unchanged.

## Cold command measurements

Windows 11 x64, 8 GB RAM, Java 21, two active processors and 128 MiB maximum heap. Run `./scripts/benchmark-runtime.ps1 -Runs 5` in PowerShell 7 after building. Each row covers five plan and five status commands against a synthetic stopped tree. Each invocation starts a JVM.

| Services | Wall time range in ms | Maximum CPU ms | Peak working set MiB |
| ---: | ---: | ---: | ---: |
| 10 | 696–867 | 1578 | 85.8 |
| 50 | 708–838 | 1594 | 84.9 |
| 120 | 787–961 | 1875 | 89.6 |
| 512 | 913–1078 | 2328 | 106.0 |

These figures exclude application startup, network probes, running service memory and container costs. No service throughput or latency guarantee is implied.

## Verify before use

Check the [release downloads](https://github.com/hariharansubburaj20-bot/DepRudder/releases/tag/v0.6.0) against SHA256SUMS and GitHub attestations as described in the release procedure. The Windows executables have no Authenticode signature. Follow your organization's installation policy.
