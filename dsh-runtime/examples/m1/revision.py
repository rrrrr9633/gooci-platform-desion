#!/usr/bin/env python3
"""Print the revision upload body for an example app directory: {"manifest": app.json, "functions": {name: source}}."""
import json, pathlib, sys
root = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else pathlib.Path(__file__).parent / "orders")
functions = {p.stem: p.read_text(encoding="utf-8") for p in sorted((root / "functions").glob("*.mjs"))}
print(json.dumps({"manifest": json.loads((root / "app.json").read_text(encoding="utf-8")), "functions": functions}, ensure_ascii=False))
