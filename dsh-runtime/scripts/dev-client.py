#!/usr/bin/env python3
"""Local development client: signs two distinct assertions; never prints access tokens."""
import argparse
import base64
import json
import pathlib
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


def b64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=")


def assertion(key, issuer, subject, audience):
    now = int(time.time())
    header = b64(json.dumps({"alg": "RS256", "typ": "JWT"}, separators=(",", ":")).encode())
    claims = {"iss": issuer, "sub": subject, "aud": audience, "iat": now,
              "exp": now + 45, "jti": str(uuid.uuid4())}
    payload = b64(json.dumps(claims, separators=(",", ":")).encode())
    signing_input = header + b"." + payload
    signature = subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key)],
                               input=signing_input, capture_output=True, check=True).stdout
    return (signing_input + b"." + b64(signature)).decode()


def request(url, method, data, headers):
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as response:
            body = response.read()
            if response.headers.get_content_type() == "text/plain":
                return body.decode("utf-8")
            return json.loads(body) if body else {"status": response.status}
    except urllib.error.HTTPError as error:
        print(error.read().decode(), file=sys.stderr)
        raise SystemExit(1) from None


def main():
    root = pathlib.Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", nargs="?", default="/v1/me/tenants")
    parser.add_argument("--method", default="GET")
    data_group = parser.add_mutually_exclusive_group()
    data_group.add_argument("--data", help="JSON request body")
    data_group.add_argument("--data-file", help="Read JSON from a private file or - for stdin; avoids secrets in argv")
    parser.add_argument("--subject", default="developer-alice")
    parser.add_argument("--tenant-id")
    parser.add_argument("--app-id")
    parser.add_argument("--scope")
    parser.add_argument("--identity", action="store_true", help="Show verified platform-issued identity metadata only")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--token-audience", default="http://localhost:8080/oauth/token")
    parser.add_argument("--keys", type=pathlib.Path, default=root / ".local/keys")
    args = parser.parse_args()
    if not args.path.startswith("/") or args.path.startswith("//"):
        parser.error("path must be an API path starting with a single /")
    form = {
        "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange",
        "subject_token_type": "urn:ietf:params:oauth:token-type:jwt",
        "client_assertion_type": "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
        "client_id": "dsh-local",
        "client_assertion": assertion(args.keys / "dsh-client-private.pem", "dsh-local", "dsh-local", args.token_audience),
        "subject_token": assertion(args.keys / "dsh-subject-private.pem", "https://dsh.local", args.subject, "dsh-runtime-token-exchange"),
    }
    for field in ("tenant_id", "app_id", "scope"):
        value = getattr(args, field)
        if value:
            form[field] = value
    token = request(args.base_url.rstrip("/") + "/oauth/token", "POST",
                    urllib.parse.urlencode(form).encode(), {"Content-Type": "application/x-www-form-urlencoded"})["access_token"]
    if args.identity:
        payload = token.split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        result = {key: claims.get(key) for key in ("sub", "tenant_id", "app_id", "scope", "exp")}
    else:
        raw = args.data
        # Revision uploads carry function sources and allow 5 MiB; other JSON bodies 128 KiB.
        limit = 5 * 1024 * 1024 if args.path.endswith("/envs/dev/revisions") else 131072
        if args.data_file:
            raw = sys.stdin.read(limit + 1) if args.data_file == "-" else pathlib.Path(args.data_file).read_text()
        if raw is not None and len(raw.encode()) > limit:
            parser.error("request body exceeds %d KiB" % (limit // 1024))
        body = json.dumps(json.loads(raw)).encode() if raw is not None else None
        result = request(args.base_url.rstrip("/") + args.path, args.method, body,
                         {"Authorization": "Bearer " + token, "Content-Type": "application/json"})
    print(result if isinstance(result, str) else json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
