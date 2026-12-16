#!/usr/bin/env python3
"""P0 acceptance against an already-built worker image; creates no database/service."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import threading
import time
import uuid


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--image", required=True)
    parser.add_argument("--report", required=True)
    args = parser.parse_args()
    cases = []
    with tempfile.TemporaryDirectory(prefix="dsh-p0-container-") as directory:
        artifacts = Path(directory)
        artifacts.chmod(0o755)

        def launch(source, request=None, timeout="10000", extra=None):
            module = artifacts / (uuid.uuid4().hex + ".mjs")
            module.write_text(source)
            module.chmod(0o644)
            name = "dsh-p0-" + uuid.uuid4().hex[:16]
            command = ["docker", "run", "--name", name, "-i", "--network", "none", "--read-only",
                       "--cap-drop", "ALL", "--security-opt", "no-new-privileges:true",
                       "--pids-limit", "128", "--memory", "1g", "--memory-swap", "1g", "--cpus", "2",
                       "--user", "10001:10001", "--tmpfs", "/tmp:rw,nosuid,nodev,exec,size=256m,mode=1777",
                       "--mount", f"type=bind,src={artifacts},dst=/artifacts,readonly",
                       args.image, "--tenant", "tenant-a", "--app", "app-a", "--environment", "dev",
                       "--module", "/artifacts/" + module.name, "--wall-timeout-ms", timeout]
            if extra:
                command.extend(extra)
            process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
            process.stdin.write(json.dumps(request if request is not None else {"input": {}}))
            process.stdin.close()
            process.stdin = None
            return name, process

        def cleanup(name):
            subprocess.run(["docker", "rm", "-f", name], capture_output=True, check=False)

        def case(label, source, expected, request=None):
            name, process = launch(source, request)
            try:
                stdout, stderr = process.communicate(timeout=30)
                result = json.loads(stdout)
                actual = "SUCCEEDED" if result["status"] == "SUCCEEDED" else result["error"]["code"]
                if actual not in expected:
                    raise AssertionError(f"{label}: {result}; diagnostics={stderr[-3000:]}")
                record = {"name": label, "status": "PASS", "exitCode": process.returncode, "result": result}
                if label == "esm_identity_and_sandbox":
                    assert result["sandbox"] == "UNTRUSTED"
                    assert result["result"]["tenant"] == "tenant-a"
                    inspection = json.loads(subprocess.check_output(["docker", "inspect", name], text=True))[0]
                    host = inspection["HostConfig"]
                    assert host["NetworkMode"] == "none" and host["ReadonlyRootfs"]
                    assert "ALL" in host["CapDrop"] and inspection["Config"]["User"] == "10001:10001"
                    record["containerControls"] = {key: host[key] for key in
                        ["NetworkMode", "ReadonlyRootfs", "CapDrop", "SecurityOpt", "Memory", "NanoCpus", "PidsLimit", "Tmpfs"]}
                    record["user"] = inspection["Config"]["User"]
                cases.append(record)
            finally:
                cleanup(name)
                if process.poll() is None:
                    process.kill()

        case("esm_identity_and_sandbox", "export default (ctx,input)=>({tenant:ctx.identity.tenantId,id:ctx.ids.uuid()})", {"SUCCEEDED"}, {"input":{"tenantId":"attacker"}})
        case("deny_java", "export default ()=>Java.type('java.lang.System').getenv()", {"SCRIPT_ERROR"})
        case("deny_file_import", "import data from 'file:///etc/passwd'; export default ()=>data", {"SCRIPT_ERROR", "INVALID_MODULE"})
        case("deny_network", "export default ()=>fetch('https://example.com')", {"SCRIPT_ERROR"})
        case("deny_async", "export default async ()=>1", {"INVALID_RESULT"})
        case("deny_input_binding_override", "export default ()=>1", {"INVALID_LAUNCH_OR_REQUEST"}, {"input":{},"tenant":"attacker"})
        case("log_limit", "export default ctx=>{ctx.log('x'.repeat(9000));return 1}", {"RESOURCE_LIMIT"})
        case("infinite_loop_limit", "export default ()=>{while(true){}}", {"RESOURCE_LIMIT", "DEADLINE_EXCEEDED"})
        name, process = launch("export default ctx=>{ctx.log('loop-start');while(true){}}", timeout="60000")
        seen = threading.Event()
        diagnostic_lines = []
        def read_diagnostics():
            for line in process.stderr:
                diagnostic_lines.append(line)
                if 'loop-start' in line:
                    seen.set()
        observer = threading.Thread(target=read_diagnostics, daemon=True)
        observer.start()
        try:
            assert seen.wait(20), "Guest did not enter loop: " + "".join(diagnostic_lines[-10:])
            subprocess.run(["docker", "kill", "--signal", "KILL", name], check=True, capture_output=True)
            process.wait(timeout=10)
            assert process.returncode == 137, f"Expected SIGKILL exit 137; got {process.returncode}"
            cases.append({"name":"external_kill_after_guest_started", "status":"PASS", "exitCode":process.returncode})
        finally:
            cleanup(name)
            if process.poll() is None:
                process.kill()
            observer.join(timeout=2)
        case("fresh_worker_after_kill", "export default ()=>42", {"SUCCEEDED"})

    report = {"image":args.image, "validatedAtEpoch":int(time.time()), "cases":cases, "passed":len(cases)}
    Path(args.report).write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({"passed":len(cases), "report":args.report}))


if __name__ == "__main__":
    main()
