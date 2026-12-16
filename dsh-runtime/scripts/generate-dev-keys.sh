#!/usr/bin/env bash
set -euo pipefail
runtime_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
runtime_keys="${1:-$runtime_root/.local/keys}"
umask 077
mkdir -p "$runtime_keys"
for runtime_key in platform dsh-client dsh-subject; do
  if [[ -e "$runtime_keys/$runtime_key-private.pem" || -e "$runtime_keys/$runtime_key-public.pem" ]]; then
    if [[ ! -f "$runtime_keys/$runtime_key-private.pem" || ! -f "$runtime_keys/$runtime_key-public.pem" ]]; then
      echo "Incomplete key pair: $runtime_key; refusing to overwrite." >&2; exit 1
    fi
    continue
  fi
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$runtime_keys/$runtime_key-private.pem" 2>/dev/null
  openssl pkey -in "$runtime_keys/$runtime_key-private.pem" -pubout -out "$runtime_keys/$runtime_key-public.pem" 2>/dev/null
done
# Execution envelopes need no key pair: the dispatcher gives each Worker its own random key when it starts it.
echo "Development key pairs ready in $runtime_keys (private keys are not printed)."
