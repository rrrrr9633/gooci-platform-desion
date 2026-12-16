#!/usr/bin/env python3
"""Load test of the runtime's database concurrency (docs/m5-capacity.md section 9). Never prints tokens or passwords.

  setup    create tenants, apps, dev bindings, entities, functions and seed rows; writes a state file
  run      drive calls for a duration with a concurrency and a mix; prints throughput, latency, queue time and 429s
  cleanup  delete the apps of a state file (their schemas and roles); tenants stay in the control catalog

Use a disposable runtime (its own control schema and object prefix) or the development runtime. The datasource
credentials come from DB_MASTER_* in the environment (source .local/db.env), the developer keys from .local/keys.
"""
import argparse
import collections
import http.client
import importlib.util
import json
import os
import pathlib
import random
import statistics
import sys
import threading
import time
import urllib.parse
import uuid

ROOT = pathlib.Path(__file__).resolve().parent.parent
_spec = importlib.util.spec_from_file_location("dev_client", ROOT / "scripts/dev-client.py")
dev_client = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(dev_client)

FUNCTIONS = {
    "ping": "export default () => 1;",
    # One statement.
    "read1": "export default (ctx) => ctx.db.select('items', {limit: 1}).length;",
    # About ten statements in one transaction.
    "read10": "export default (ctx) => { let n = 0; for (let i = 0; i < 10; i++) n += ctx.db.select('items', {limit: 5, offset: i * 3}).length; return n; };",
    # A committed write transaction that leaves the table unchanged: insert, update, delete.
    "write": ("export default (ctx, input) => { const row = ctx.db.insert('items', {name: 'w-' + input.n, qty: 1});"
              " ctx.db.update('items', {qty: 2}, [{field: 'id', op: 'EQ', value: row.id}]);"
              " ctx.db.delete('items', [{field: 'id', op: 'EQ', value: row.id}]); return 1; };"),
}
ITEMS = {"name": "items", "fields": [{"name": "name", "type": "TEXT", "required": True}, {"name": "qty", "type": "INTEGER", "required": True}]}


class Api:
    """Developer tokens per tenant (refreshed before they expire) and one keep-alive connection per thread."""

    def __init__(self, base_url, token_audience, keys, subject):
        self.base = urllib.parse.urlsplit(base_url.rstrip("/"))
        self.token_audience, self.keys, self.subject = token_audience, keys, subject
        self.tokens, self.lock, self.local = {}, threading.Lock(), threading.local()

    def token(self, tenant=None):
        with self.lock:
            cached = self.tokens.get(tenant)
            if cached and cached[1] > time.time():
                return cached[0]
        form = {
            "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange",
            "subject_token_type": "urn:ietf:params:oauth:token-type:jwt",
            "client_assertion_type": "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
            "client_id": "dsh-local",
            "client_assertion": dev_client.assertion(self.keys / "dsh-client-private.pem", "dsh-local", "dsh-local", self.token_audience),
            "subject_token": dev_client.assertion(self.keys / "dsh-subject-private.pem", "https://dsh.local", self.subject, "dsh-runtime-token-exchange"),
        }
        if tenant:
            form["tenant_id"] = tenant
        status, body, _ = self.send("POST", "/oauth/token", urllib.parse.urlencode(form).encode(), None, "application/x-www-form-urlencoded")
        if status != 200:
            raise SystemExit("token exchange failed: %s" % status)
        value = json.loads(body)
        with self.lock:
            self.tokens[tenant] = (value["access_token"], time.time() + max(10, value.get("expires_in", 120) - 30))
        return value["access_token"]

    def connection(self):
        conn = getattr(self.local, "conn", None)
        if conn is None:
            cls = http.client.HTTPSConnection if self.base.scheme == "https" else http.client.HTTPConnection
            conn = self.local.conn = cls(self.base.hostname, self.base.port, timeout=60)
        return conn

    def send(self, method, path, body, token, content_type="application/json"):
        headers = {"Content-Type": content_type}
        if token:
            headers["Authorization"] = "Bearer " + token
        for attempt in (1, 2):
            conn = self.connection()
            try:
                conn.request(method, path, body=body, headers=headers)
                response = conn.getresponse()
                return response.status, response.read(), response
            except (http.client.HTTPException, OSError):
                conn.close()
                self.local.conn = None
                if attempt == 2:
                    raise

    def json(self, method, path, value, tenant=None, expect=(200, 201, 204)):
        status, body, _ = self.send(method, path, None if value is None else json.dumps(value).encode(), self.token(tenant))
        if status not in expect:
            raise SystemExit("%s %s -> %s %s" % (method, path, status, body[:400].decode("utf-8", "replace")))
        return json.loads(body) if body else None


def setup(args, api):
    run = uuid.uuid4().hex[:6]
    password = os.environ.get("DB_MASTER_PASSWORD")
    if not password:
        raise SystemExit("DB_MASTER_PASSWORD is required (source .local/db.env)")
    datasource = {"name": "load test", "host": os.environ.get("DB_MASTER_HOST", "192.168.0.223"), "port": int(os.environ.get("DB_MASTER_PORT", "5432")),
                  "database": os.environ.get("DB_MASTER_DATABASE", "gooci_dsh_apps"), "username": os.environ.get("DB_MASTER_USERNAME", "postgres"),
                  "password": password, "sslMode": "disable"}
    state = {"run": run, "baseUrl": args.base_url, "tokenAudience": args.token_audience, "subject": args.subject, "apps": []}
    manifest = {"name": "Load test", "pages": [{"path": "index.html", "title": "Load"}],
                "functions": {name: {} for name in FUNCTIONS}, "entities": {"items": {"pageRead": True}}}
    for t in range(args.tenants):
        tenant = api.json("POST", "/v1/tenants", {"name": "Load %s %d" % (run, t), "code": "lt%s%d" % (run, t)})["id"]
        source = api.json("POST", "/v1/tenants/%s/datasources" % tenant, datasource, tenant)["id"]
        for a in range(args.apps):
            app = api.json("POST", "/v1/tenants/%s/apps" % tenant, {"name": "Load app %d" % a, "code": "load-%d" % a}, tenant)["id"]
            path = "/v1/tenants/%s/apps/%s" % (tenant, app)
            binding = api.json("POST", path + "/bindings", {"datasourceId": source, "environment": "dev"}, tenant)["id"]
            api.json("POST", path + "/bindings/%s/resources" % binding, ITEMS, tenant)
            api.json("POST", path + "/envs/dev/revisions", {"manifest": dict(manifest, code="load-%d" % a), "functions": FUNCTIONS}, tenant)
            rows = [{"name": "seed-%d" % i, "qty": i} for i in range(args.rows)]
            api.json("POST", path + "/envs/dev/data:seed", {"seed": {"items": rows}}, tenant)
            state["apps"].append({"tenant": tenant, "tenantIndex": t, "app": app})
            print("tenant %d app %d ready" % (t, a), file=sys.stderr)
    out = pathlib.Path(args.state or ROOT / (".local/load-test-%s.json" % run))
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(state, indent=2))
    print(out)


def percentile(values, p):
    if not values:
        return None
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, int(len(ordered) * p / 100))], 1)


def run(args, api, state):
    mix = []
    for part in args.mix.split(","):
        name, weight = part.split(":")
        if name not in FUNCTIONS and name != "query":
            raise SystemExit("unknown operation " + name)
        mix.append((name, float(weight)))
    names, weights = [m[0] for m in mix], [m[1] for m in mix]
    apps = state["apps"]
    hot = [a for a in apps if a["tenantIndex"] == 0]
    for tenant in {a["tenant"] for a in apps}:
        api.token(tenant)
    results, lock, stop = [], threading.Lock(), time.time() + args.duration
    counter = iter(range(10 ** 12))

    def worker():
        rng = random.Random()
        local = []
        while time.time() < stop:
            target = rng.choice(hot) if hot and rng.random() < args.hot_share else rng.choice(apps)
            op = rng.choices(names, weights)[0]
            path = "/v1/tenants/%(tenant)s/apps/%(app)s" % target
            if op == "query":
                path, body = path + "/envs/dev/data/items:query", {"query": {"limit": 10}}
            else:
                path, body = path + "/envs/dev/functions/%s:run" % op, {"input": {"n": next(counter)}, "dryRun": False}
            started = time.perf_counter()
            try:
                status, raw, _ = api.send("POST", path, json.dumps(body).encode(), api.token(target["tenant"]))
            except OSError:
                status, raw = 0, b""
            elapsed = (time.perf_counter() - started) * 1000
            queue, rule, ok = None, None, False
            try:
                value = json.loads(raw) if raw else {}
                queue = (value.get("timing") or {}).get("queueMs")
                rule = (value.get("details") or {}).get("rule")
                ok = status == 200 and (op == "query" or value.get("status") == "SUCCEEDED")
            except ValueError:
                pass
            local.append((op, target["tenantIndex"], status, ok, elapsed, queue, rule))
        with lock:
            results.extend(local)

    threads = [threading.Thread(target=worker, daemon=True) for _ in range(args.concurrency)]
    began = time.time()
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    seconds = time.time() - began
    summary = {"seconds": round(seconds, 1), "concurrency": args.concurrency, "requests": len(results),
               "throughputPerSecond": round(len(results) / seconds, 1),
               "succeeded": sum(1 for r in results if r[3]),
               "status": dict(collections.Counter(r[2] for r in results)),
               "rejected429": dict(collections.Counter(r[6] or "other" for r in results if r[2] == 429)),
               "operations": {}, "tenants": {}}
    for op in names:
        lat = [r[4] for r in results if r[0] == op and r[3]]
        queue = [r[5] for r in results if r[0] == op and r[5] is not None]
        summary["operations"][op] = {"ok": len(lat), "p50": percentile(lat, 50), "p95": percentile(lat, 95), "p99": percentile(lat, 99),
                                     "meanQueueMs": round(statistics.fmean(queue), 1) if queue else None}
    for index in sorted({r[1] for r in results}):
        lat = [r[4] for r in results if r[1] == index and r[3]]
        summary["tenants"][index] = {"requests": sum(1 for r in results if r[1] == index), "p95": percentile(lat, 95),
                                     "rejected429": sum(1 for r in results if r[1] == index and r[2] == 429)}
    print(json.dumps(summary, ensure_ascii=False, indent=2))


def cleanup(api, state):
    for target in state["apps"]:
        status, body, _ = api.send("DELETE", "/v1/tenants/%(tenant)s/apps/%(app)s" % target, None, api.token(target["tenant"]))
        print("delete app %s -> %s" % (target["app"], status), file=sys.stderr)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["setup", "run", "cleanup"])
    parser.add_argument("--state", help="state file (setup writes it, run and cleanup read it)")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--token-audience", help="default: <base-url>/oauth/token")
    parser.add_argument("--subject", default="load-tester")
    parser.add_argument("--keys", type=pathlib.Path, default=ROOT / ".local/keys")
    parser.add_argument("--tenants", type=int, default=5)
    parser.add_argument("--apps", type=int, default=2, help="apps per tenant")
    parser.add_argument("--rows", type=int, default=50, help="seed rows per app")
    parser.add_argument("--duration", type=float, default=30)
    parser.add_argument("--concurrency", type=int, default=32, help="client threads")
    parser.add_argument("--mix", default="ping:1,read1:4,read10:2,write:1,query:2", help="operation:weight,...")
    parser.add_argument("--hot-share", type=float, default=0.0, help="share of requests sent to tenant 0 (a tenant surge)")
    args = parser.parse_args()
    state = None
    if args.command != "setup":
        if not args.state:
            parser.error("--state is required")
        state = json.loads(pathlib.Path(args.state).read_text())
        args.base_url, args.subject = state["baseUrl"], state["subject"]
        args.token_audience = args.token_audience or state["tokenAudience"]
    args.token_audience = args.token_audience or args.base_url.rstrip("/") + "/oauth/token"
    api = Api(args.base_url, args.token_audience, args.keys, args.subject)
    if args.command == "setup":
        setup(args, api)
    elif args.command == "run":
        run(args, api, state)
    else:
        cleanup(api, state)


if __name__ == "__main__":
    main()
