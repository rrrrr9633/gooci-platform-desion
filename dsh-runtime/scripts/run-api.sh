#!/usr/bin/env bash
set -euo pipefail
runtime_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$runtime_root"
: "${DB_MASTER_PASSWORD:?Set DB_MASTER_PASSWORD for the remote PostgreSQL database}"
if [[ ! -f .local/application-dev.yml ]]; then
  echo 'Run ./scripts/prepare-dev.sh first.' >&2; exit 1
fi
if [[ -z "${JAVA_HOME:-}" && -x "$HOME/.cache/dsh-js-runtime-tools/jdk-25.0.5+8/Contents/Home/bin/java" ]]; then
  export JAVA_HOME="$HOME/.cache/dsh-js-runtime-tools/jdk-25.0.5+8/Contents/Home"
fi
runtime_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
# Function runs start Worker JVMs with the same JDK.
export DSH_WORKER_JAVA="$(command -v "$runtime_java")"
exec "$runtime_java" -jar runtime-api/target/runtime-api-0.1.0-SNAPSHOT.jar --spring.config.additional-location=file:.local/application-dev.yml,optional:file:.local/application-data.yml,optional:file:.local/application-dispatch.yml "$@"
