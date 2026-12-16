# P0 worker protocol

The worker is a single-invocation Java CLI, not an HTTP service. It starts a fresh
GraalJS context with `SandboxPolicy.UNTRUSTED` and `spawnIsolate(true)`. Required
sandbox options or platform resources being unavailable fail closed; no weaker
execution mode exists. The default P0 invocation has no database capability or public code-upload API.
P2 optionally adds a bound DML-only transaction SDK; see [P2 data SDK](../docs/p2-data-sdk.md).

## Trusted launch

```sh
java --enable-native-access=ALL-UNNAMED \
  -jar runtime-worker/target/runtime-worker-0.1.0-SNAPSHOT-exec.jar \
  --tenant tenant-a --app app-a --environment dev \
  --module runtime-worker/examples/hello.mjs <<'JSON'
{"input":{"name":"Ada"}}
JSON
```

The supervisor chooses the module file and identity arguments. An optional
`--execution-id` binds the invocation ID; otherwise the worker creates a UUID.
`--wall-timeout-ms` accepts 1–60000 and defaults to 10000. Input cannot override
source, tenant, app, environment or capabilities. Duplicate, unknown and missing
launch arguments fail. The module must be a regular file, not a symlink.

stdin is one UTF-8 JSON document containing exactly `input`, followed by EOF.
Duplicate keys, trailing JSON documents, excessive depth and oversized input are
rejected. stdout contains exactly one result JSON document:

```json
{"status":"SUCCEEDED","executionId":"...","sandbox":"UNTRUSTED","result":{},"logs":[]}
```

```json
{"status":"FAILED","executionId":"...","error":{"code":"RESOURCE_LIMIT","message":"Action resource limit exceeded"}}
```

Exit codes: 0 success, 1 execution/validation failure, 2 invalid launch/request,
3 required sandbox unavailable. A forcibly terminated/crashed process may have
no response document. The supervisor must impose its own total process deadline,
including stdin ingestion, startup and termination; the engine deadline begins
when execution is requested. JVM/native library diagnostics and bounded lifecycle
and guest-log events use stderr, never stdout. Do not log sensitive data from
actions.

## Action contract

```js
export default function (ctx, input) {
  ctx.log({event: "example"});
  return {id: ctx.ids.uuid(), tenant: ctx.identity.tenantId, input};
}
```

The entry point is synchronous, accepts immutable JSON input and returns plain
JSON. Promises, thenables, functions, non-finite numbers, BigInt, cycles and
accessor properties are rejected. `ctx.identity` is immutable trusted JSON.
Only `ctx.log(JSON)` and `ctx.ids.uuid()` are exposed in P0. Their hidden host
bridge exchanges primitive strings, not Java collections or guest objects.
Java class lookup, native access, host IO/network, environment access, process
creation, threads and polyglot access are disabled. External module imports are
not supported; this is JavaScript, not a Node.js/npm runtime.

Defaults: 256 KiB source, 64 KiB input/result, 64 log entries/8 KiB aggregate log
payload, 2 s guest CPU, 10 s engine wall time, 2 million statements, 32 MiB guest
heap quota, 256 MiB isolate heap ceiling, 128 AST depth/stack frames. Guest
stdout/stderr are independently sandbox-bounded and share an 8 KiB discard sink.
The guest cannot turn off limits. CPU/heap/statement quotas cancel the context;
wall-clock cancellation runs from a host watchdog. An external supervisor must
kill an unresponsive process. These bounds are not a replacement for container
memory/CPU/PID quotas.

## Platform build and tests

Run with JDK 21–25 (bytecode targets Java 21) and Maven 3.9.9+:

```sh
mvn -pl runtime-worker -am test
mvn -pl runtime-worker -am package -DskipTests
```

The engine POM automatically selects only the native community isolate for
macOS aarch64 or Linux amd64. Cross-building the Linux package on macOS requires
`-P '!isolate-darwin-aarch64,isolate-linux-amd64'`; do not run that package on macOS.
Other operating systems/architectures are deliberately unsupported until added
and validated. The resulting executable JAR contains platform-specific resources.

Tests execute real UNTRUSTED isolates, exercise denied capabilities and resource
limits, launch separate JVMs, verify input cannot change identity, forcibly kill
a worker after its guest loop begins, and verify a new worker can then execute.
Passing these tests is a P0 compatibility and behavior proof, not a complete
adversarial security audit or a production scheduler implementation.

For read-only containers, native isolate extraction needs a writable executable
cache or pre-extracted immutable resources. The validation environment uses
`-Duser.home=/tmp -Djava.io.tmpdir=/tmp` and a dedicated `/tmp` tmpfs. No other
writable host path or credential is mounted. Production should pin the image and
review the native cache strategy.

## P2 data binding

A trusted launcher may add `--data-binding /private/binding.json` and provide
`DSH_WORKER_DB_PASSWORD` for the bound application DML role only. The private
regular file fixes principal, tenant, application, environment and resource
catalog; it contains no password. Its structure is `WorkerBindingFile.FileBinding`.
Launch identity must exactly match it. The Worker never resolves data from HTTP
input or queries the control database, and has no migration/admin credential.
`run-worker.sh` strips inherited control credentials from the child environment.

The whole synchronous action is one JDBC transaction. `ctx.db` performs CRUD;
`ctx.tx` joins it, and `ctx.fail` irrevocably marks it rollback-only. Only validated
success commits. A caller who supplies a binding file is a trusted launcher, not an
application user.

## Dispatch mode (M1)

`runtime-dispatcher` launches application functions with:

```bash
java -Xmx256m --enable-native-access=ALL-UNNAMED -jar runtime-worker-0.1.0-SNAPSHOT-exec.jar \
  --dispatch --envelope-public-key /trusted/dispatch-envelope-public.pem
```

stdin carries one `WorkerDispatch.Request`: the envelope JSON text, its Ed25519
signature, the function source, the input JSON text and, optionally, the app's DML
binding with its password. Nothing is used before the signature, the 30-second
expiry and the SHA-256 of source and input have been verified; the data binding
must match the envelope's tenant, app and environment, and the end user named by
the envelope becomes the RLS principal. stdout carries exactly one JSON line
(`status`, `executionId`, `dryRun`, `result`, `logs`, `trace`, `error`, `timing`);
library logging is redirected to stderr. Exit codes: 0 succeeded, 1 function
failed (diagnostic in `error`), 2 dispatch rejected. Dry runs execute and then roll
back at the commit point. See [docs/m1-functions.md](../docs/m1-functions.md).
