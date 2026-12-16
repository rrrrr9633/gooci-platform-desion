# P0 execution validation — 2026-10-28

The implementation was exercised on macOS aarch64 and in Linux amd64 Docker.
No PostgreSQL instance was installed, started or accessed for this validation.
No existing service or system Java installation was changed.

## Results

- macOS: 23 real GraalJS engine cases and 4 separate-JVM worker cases passed.
  The engine suite separately checks CPU cancellation, wall deadline cancellation,
  guest heap exhaustion, output/log/result limits, rejected host capabilities,
  synchronous JSON results and fresh invocation contexts.
- Linux amd64 Docker: **10/10 passed**. Machine-readable evidence is in
  [linux-container-results.json](linux-container-results.json).
- The kill tests wait for a log emitted from inside the actual guest loop.
  They then terminate the process/container externally and require exit 137,
  followed by successful execution in a new worker. The JVM test additionally
  requires no normal response frame from the killed worker.
- All successful executions used GraalJS community isolate **25.4.4.1.1**,
  `SandboxPolicy.UNTRUSTED`, and explicit `spawnIsolate(true)`.

The Docker test verified these actual `docker inspect` values: UID/GID
`10001:10001`, network `none`, read-only rootfs, capabilities dropped `ALL`,
`no-new-privileges:true`, 2 CPU quota, 1 GiB memory with no extra swap, 128 PIDs,
and a 256 MiB `/tmp` tmpfs with `rw,nosuid,nodev,exec`. Only read-only action
fixtures were bind-mounted. The writable executable tmpfs is for Graal's native
resource extraction; it is not a writable host mount. `--enable-native-access`
allows the trusted host to load the isolate; guest `allowNativeAccess(false)`
remains in force.

## Reproduce the Linux package

On Linux with JDK 25, Maven automatically selects the Linux native artifact:

```sh
mvn -pl runtime-worker -am package
```

Cross-build on macOS aarch64 with JDK 25, without running Linux native tests there:

```sh
mvn -pl runtime-worker -am package -DskipTests \
  -P '!isolate-darwin-aarch64,isolate-linux-amd64'
```

The tested Linux JAR SHA-256 was
`d3044868563ab293d4e8f75888f4fb64d32060f9cce41933ef2e2b960075f81d`.
Build timestamps mean subsequent otherwise-identical builds may have a different
archive hash.

## Reproduce the container test

Production uses the separate `deploy/Dockerfile.worker`. During this validation,
the production registry was unavailable, so a temporary image was built with
the already-cached Debian bookworm-slim base and an official user-space Linux
Temurin **25.0.5+8** JDK. The cached-base recipe here is an acceptance fallback,
not a replacement production base. It does not include or execute Node.js.

Official archive:

`https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5%2B8/OpenJDK25U-jdk_x64_linux_hotspot_25.0.5_8.tar.gz`

Its adjacent `.sha256.txt` was fetched from the same official release and
verified before extraction. Expected archive SHA-256:

`68982529869257d0ee6b824ec5aa270ff8b118bb438670da0b97ebdab178d7fb`

Create a dedicated build directory with the following layout; do not put its
downloaded tools or JAR in Git:

```text
validation-work/
  runtime-worker.jar
  tools/jdk-25.0.5+8/
  Dockerfile.validation
```

Copy [Dockerfile.cached-debian](Dockerfile.cached-debian) to
`Dockerfile.validation`, then run from that directory:

```sh
docker build --pull=false -f Dockerfile.validation \
  -t dsh-runtime-p0-validation:20261028 .
python3 /path/to/repo/runtime-worker/validation/validate_container.py \
  --image dsh-runtime-p0-validation:20261028 \
  --report ./linux-container-results.json
```

The script creates only uniquely named temporary containers and action fixtures,
removes them on exit, and writes a report. It checks success, Java class denial,
file import denial, network denial, async denial, identity override rejection,
log quota, loop cancellation, external SIGKILL and new-worker recovery.

Recorded base image ID:
`sha256:d4c45f66efc59f89b0597d343a9bd72808493c0eacecde5285961743252cee23`.
Recorded validation image ID:
`sha256:026af6025aa5f2cbac299ea27f0adc5414c4c84d0486f13b7a304682cfeeb374`.

These tests establish P0 compatibility and specific isolation behaviors. They
do not establish a complete adversarial security audit, production scheduler,
multi-tenant credential isolation or database transaction support. Those
components are not present in this worker yet.
