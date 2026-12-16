#!/usr/bin/env bash
set -euo pipefail
runtime_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$runtime_root"
if [[ -z "${JAVA_HOME:-}" && -x "$HOME/.cache/dsh-js-runtime-tools/jdk-25.0.5+8/Contents/Home/bin/java" ]]; then
  export JAVA_HOME="$HOME/.cache/dsh-js-runtime-tools/jdk-25.0.5+8/Contents/Home"
fi
runtime_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
exec env -i PATH="$PATH" HOME="$HOME" LANG="${LANG:-en_US.UTF-8}" \
  "$runtime_java" -Xmx256m --enable-native-access=ALL-UNNAMED \
  -jar runtime-worker/target/runtime-worker-0.1.0-SNAPSHOT-exec.jar "$@"
