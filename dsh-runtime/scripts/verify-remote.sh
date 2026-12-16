#!/usr/bin/env bash
set -euo pipefail
runtime_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$runtime_root"
: "${DB_MASTER_PASSWORD:?Set DB_MASTER_PASSWORD for the authorized remote PostgreSQL database}"
export DSH_REMOTE_PG_TESTS=true
exec ./scripts/mvn.sh -B -ntp clean verify "$@"
