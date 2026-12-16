#!/usr/bin/env bash
set -euo pipefail
runtime_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$runtime_root"
# A tool-local JDK is convenient on this development host; no global Java setting is changed.
if [[ -z "${JAVA_HOME:-}" ]]; then
  runtime_jdk="$HOME/.cache/dsh-js-runtime-tools/jdk-25.0.5+8/Contents/Home"
  if [[ -x "$runtime_jdk/bin/java" ]]; then export JAVA_HOME="$runtime_jdk"; fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if [[ -x "$runtime_root/mvnw" ]]; then
  exec "$runtime_root/mvnw" --settings "$runtime_root/.mvn/settings.xml" "$@"
fi
exec mvn --settings "$runtime_root/.mvn/settings.xml" "$@"
