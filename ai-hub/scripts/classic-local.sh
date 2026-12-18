#!/bin/bash
# bash scripts/classic-local.sh [--check|--start]; registration is supplied by the deployment environment.
set +x
set -euo pipefail
umask 077
mode=${1:---check}
case "$mode" in --check|--start) ;; *) echo 'Expected --check or --start' >&2; exit 64;; esac
[[ $# -le 1 ]] || exit 64
root=$(cd -P "$(dirname "$0")/.." && pwd -P)
cd "$root"
state="$root/.classic-local"
export DSH_HOME="$state/home"
work="$state/default-workspace"
export GOOCI_DELIVERY_EDITION=local
export GOOCI_LOCAL_HARNESS_ORIGIN=http://127.0.0.1:20004
export GOOCI_LOCAL_WORKBENCH_ORIGIN=http://127.0.0.1:20000
fail() { echo "$1" >&2; exit 1; }
git check-ignore -q .classic-local/home || fail 'Runtime path not ignored by git'
for dir in "$state" "$DSH_HOME" "$work"; do
  [[ ! -L "$dir" ]] || fail 'Runtime path must not be a symlink'
  [[ -d "$dir" ]] || mkdir -m 700 "$dir"
  [[ -O "$dir" && -w "$dir" && -x "$dir" ]] || fail 'Runtime directory ownership or permissions invalid'
  chmod 700 "$dir"
done
for file in apps/cli/lib/bin.js apps/web/dist/index.html packages/bundle/web-app/lib/index.js; do
  [[ -f "$file" && -s "$file" ]] || fail "Missing build: $file"
done
web="$root/packages/bundle/web-app"
for source in "$web/src/gooci-employee-origin.ts" "$web/src/index.ts"; do
  [[ ! "$source" -nt "$web/lib/index.js" ]] || fail 'Rebuild the web-app host bundle'
done
node=$(command -v node)
cd "$work"
# Never load dotenv files or pass deployment secrets to the self-check.
for file in "$work/.env" "$state/.env"; do
  [[ ! -e "$file" && ! -L "$file" ]] || fail 'Use deployment environment injection, not workspace dotenv files'
done
env -i PATH="$PATH" HOME="$DSH_HOME" DSH_HOME="$DSH_HOME" \
  GOOCI_DELIVERY_EDITION=local GOOCI_LOCAL_HARNESS_ORIGIN="$GOOCI_LOCAL_HARNESS_ORIGIN" \
  GOOCI_LOCAL_WORKBENCH_ORIGIN="$GOOCI_LOCAL_WORKBENCH_ORIGIN" \
  "$node" --input-type=module - "$web" <<'JS'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
const base = pathToFileURL(process.argv[2] + '/lib/')
const policy = await import(new URL('types/gooci-employee-origin.js', base))
const { apply } = await import(new URL('index.js', base))
const classic = 'http://127.0.0.1:20004'
const local = { GOOCI_DELIVERY_EDITION: 'local', GOOCI_LOCAL_HARNESS_ORIGIN: classic, GOOCI_LOCAL_WORKBENCH_ORIGIN: 'http://127.0.0.1:20000' }
assert.equal(policy.goociLocalEmployeeOrigin(), classic)
assert.equal(policy.isClassicListener(classic, '127.0.0.1', 20004), true)
for (const [host, port] of [['localhost', 20004], ['0.0.0.0', 20004], ['127.0.0.1', 20009]]) {
  assert.throws(() => policy.isClassicListener(classic, host, port))
}
assert.throws(() => policy.isClassicListener(undefined, '127.0.0.1', 20004))
assert.throws(() => policy.goociEmployeeOrigin(classic, {}))
assert.throws(() => policy.goociLocalEmployeeOrigin({ GOOCI_EMPLOYEE_PUBLIC_ORIGIN: classic }))
assert.throws(() => policy.goociLocalEmployeeOrigin({ ...local, GOOCI_LOCAL_WORKBENCH_ORIGIN: 'http://127.0.0.1:8080' }))
for (const origin of [classic+'/', classic+'/foo', 'http://localhost:20004', 'http://example.invalid:20004', 'http://127.0.0.1:20008']) {
  assert.throws(() => policy.goociLocalEmployeeOrigin({ ...local, GOOCI_LOCAL_HARNESS_ORIGIN: origin }))
}
for (const [method, url] of Object.entries({redeem: policy.goociRedeemUrl, access: policy.goociAccessUrl, implant: policy.goociImplantUrl, offline: policy.goociOfflineUrl})) {
  assert.equal(url(classic), `http://127.0.0.1:20000/api/cloud-launch/${method}`)
  assert.throws(() => url(classic, 'http://127.0.0.1:20006'))
}
for (const port of [8888, 20009]) {
  const origin = `http://127.0.0.1:${port}`
  assert.equal(policy.goociEmployeeOrigin(origin, {}).origin, origin)
  assert.equal(policy.goociAccessUrl(origin, 'http://127.0.0.1:20006'), 'http://127.0.0.1:20006/api/cloud-launch/access')
  assert.equal(policy.isClassicListener(origin, '127.0.0.1', port), false)
}
assert.equal(policy.goociEmployeeOrigin('https://example.invalid', {}).protocol, 'https:')
assert.throws(() => apply({webServer: {host: '127.0.0.1', port: 20004}}, {}), /Missing classic local deployment registration/)
console.log('PASS classic policy, workbench URLs, compatibility and compiled registration guard')
JS
# Test availability only; never print, copy or pass registration values as arguments.
blocked=0
if [[ -z ${GOOCI_LOCAL_DEPLOYMENT_ID:+set} ]]; then echo 'Missing GOOCI_LOCAL_DEPLOYMENT_ID' >&2; blocked=1; fi
if [[ -z ${GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL:+set} ]]; then echo 'Missing GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL' >&2; blocked=1; fi
command -v lsof >/dev/null || fail 'Cannot check local listener'
if listener=$(lsof -nP -iTCP:20004 -sTCP:LISTEN -Fp); then
  echo 'Port 20004 in use; no process will be stopped' >&2
  blocked=1
else
  [[ $? == 1 && -z "$listener" ]] || fail 'Listener check failed'
fi
[[ $blocked == 0 ]] || exit 2
echo 'Local checks passed; registration has not been redeemed or validated remotely.'
[[ "$mode" == --start ]] || exit 0
# Use the original authenticated CLI. Its startup URL may contain a token.
exec "$node" "$root/apps/cli/lib/bin.js" --profile web --host 127.0.0.1 --port 20004 --no-open >/dev/null 2>&1
