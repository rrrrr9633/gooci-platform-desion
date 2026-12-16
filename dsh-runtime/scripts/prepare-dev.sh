#!/usr/bin/env bash
set -euo pipefail
runtime_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$runtime_root"
./scripts/generate-dev-keys.sh
umask 077
mkdir -p .local
if [[ ! -e .local/application-dev.yml ]]; then
cat > .local/application-dev.yml <<'YAML'
runtime:
  auth:
    issuer: http://localhost:8080
    audience: dsh-runtime-management
    token-endpoint-audience: http://localhost:8080/oauth/token
    subject-audience: dsh-runtime-token-exchange
    signing-private-key-path: .local/keys/platform-private.pem
    signing-public-key-path: .local/keys/platform-public.pem
    signing-key-id: platform-dev-1
    access-token-ttl-seconds: 120
    clients:
      dsh-local:
        public-key-path: .local/keys/dsh-client-public.pem
        subject-issuer: dsh-local
        allowed-scopes: [tenant:read, tenant:create, member:read, member:write, app:read, app:create, app:manage, action:execute, datasource:manage, schema:manage, data:read, data:write, publish:call]
    subject-issuers:
      dsh-local:
        issuer: https://dsh.local
        public-key-path: .local/keys/dsh-subject-public.pem
YAML
fi
# Upgrade only the exact allowlists emitted by previous versions of this script (publish:call: M4 publish links).
python3 - <<'PYCONFIG'
from pathlib import Path
p=Path('.local/application-dev.yml')
current='allowed-scopes: [tenant:read, tenant:create, member:read, member:write, app:read, app:create, app:manage, action:execute, datasource:manage, schema:manage, data:read, data:write, publish:call]'
s=p.read_text()
for old in ['allowed-scopes: [tenant:read, tenant:create, member:read, member:write, app:read, app:create, app:manage, action:execute]',
            'allowed-scopes: [tenant:read, tenant:create, member:read, member:write, app:read, app:create, app:manage, action:execute, datasource:manage, schema:manage, data:read, data:write]']:
    s=s.replace(old+'\n', current+'\n')
p.write_text(s)
PYCONFIG
if [[ ! -e .local/keys/data-master.key ]]; then
  openssl rand 32 > .local/keys/data-master.key
fi
if [[ ! -e .local/application-data.yml ]]; then
cat > .local/application-data.yml <<'YAML'
dsh:
  data:
    enabled: true
    master-key-path: .local/keys/data-master.key
    allowed-targets: ["192.168.0.223:5432/gooci_dsh_apps"]
YAML
fi
if [[ ! -e .local/application-dispatch.yml ]]; then
{
cat <<'YAML'
dsh:
  # The one capacity setting: business transactions held at once (production default 32 for an 8-core PostgreSQL).
  capacity:
    db-concurrency: 16
  dispatch:
    enabled: true
    # A fixed pool of Worker processes for every application: workers x worker-slots invocations at once, at least the
    # database concurrency; each process is replaced after worker-max-age-ms (default 4 h).
    workers: 2
    worker-slots: 8
    # Workers hold no credential and need no network: on macOS they run in a sandbox that denies all network access.
    # run-api.sh sets DSH_WORKER_JAVA to the selected JDK 25.
    worker-command:
YAML
if [[ -x /usr/bin/sandbox-exec ]]; then
cat <<'YAML'
      - /usr/bin/sandbox-exec
      - -p
      - (version 1)(allow default)(deny network*)
YAML
fi
cat <<'YAML'
      - ${DSH_WORKER_JAVA:java}
      - -Xmx256m
      - --enable-native-access=ALL-UNNAMED
      - -jar
      - runtime-worker/target/runtime-worker-0.1.0-SNAPSHOT-exec.jar
YAML
} > .local/application-dispatch.yml
fi
echo 'Development auth, data and dispatch configuration ready. Set DB_MASTER_PASSWORD before starting the API.'

