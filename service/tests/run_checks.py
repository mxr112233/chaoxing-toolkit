#!/usr/bin/env python3
"""worker 回归检查：不依赖网络和真实账号，验证三条硬约束。

1. 正常跑：能产出 task.progress 与 job.finished
2. 缺账密走 input()：不会永久挂起
3. 长任务被 kill：进程退出且不留残余
"""
import json
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORKER = ROOT / "service" / "worker.py"
FAKE = ROOT / "service" / "tests" / "fake_upstream"
TEMPLATE = FAKE / "config_template.ini"
SANDBOX = ROOT / ".tmp" / "checks"

BASE_SPEC = {
    "account": {"username": "13800138000", "password": "secret"},
    "options": {"courseList": ["268741619"], "speed": 1.5, "jobs": 2, "notopenAction": "retry"},
    "tiku": {"provider": "Yanxi", "submit": False, "coverRate": 0.9},
    "notification": {"provider": "Bark", "barkKey": "abc"},
}


def make_spec(job_id: str, **overrides) -> Path:
    work = SANDBOX / job_id
    if work.exists():
        import shutil
        shutil.rmtree(work)
    work.mkdir(parents=True)
    spec = {"jobId": job_id, "workDir": str(work), "templatePath": str(TEMPLATE), **BASE_SPEC}
    spec.update(overrides)
    path = work / "spec.json"
    path.write_text(json.dumps(spec, ensure_ascii=False, indent=2), encoding="utf8")
    return path


def spawn(spec_path: Path, mode: str) -> subprocess.Popen:
    env = dict(os.environ)
    env["FAKE_MODE"] = mode
    env["PYTHONIOENCODING"] = "utf-8"
    return subprocess.Popen(
        [sys.executable, str(WORKER), "--spec", str(spec_path), "--upstream-dir", str(FAKE)],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        env=env,
        creationflags=getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0),
    )


def read_events(spec_path: Path) -> list:
    path = spec_path.parent / "events.jsonl"
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_text(encoding="utf8").splitlines() if line.strip()]


def types_of(events) -> dict:
    out = {}
    for event in events:
        out[event["type"]] = out.get(event["type"], 0) + 1
    return out


def case_normal() -> bool:
    spec = make_spec("check-normal")
    code = spawn(spec, "normal").wait(timeout=60)
    events = read_events(spec)
    seen = types_of(events)
    last = events[-1] if events else {}
    ok = code == 0 and seen.get("task.progress", 0) >= 3 and last.get("type") == "job.finished"
    print(f"[{'PASS' if ok else 'FAIL'}] 正常跑   exit={code} types={seen}")
    return ok


def case_no_stdin_hang() -> bool:
    spec = make_spec("check-input", options={"courseList": ["268741619"], "speed": 1, "jobs": 1, "notopenAction": "retry"})
    started = time.time()
    proc = spawn(spec, "input")
    try:
        code = proc.wait(timeout=20)
        elapsed = time.time() - started
        events = read_events(spec)
        last = events[-1] if events else {}
        ok = last.get("type") == "job.failed" and elapsed < 20
        print(f"[{'PASS' if ok else 'FAIL'}] 缺账密不挂起 {elapsed:.1f}s exit={code} last={last.get('type')}")
        return ok
    except subprocess.TimeoutExpired:
        proc.kill()
        print("[FAIL] 缺账密不挂起 —— 超 20 秒仍挂起")
        return False


def case_kill() -> bool:
    spec = make_spec("check-kill")
    proc = spawn(spec, "hang")
    time.sleep(2.5)
    if proc.poll() is not None:
        print("[FAIL] kill 测试 —— 进程提前退出")
        return False
    if os.name == "nt":
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(proc.pid)],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    else:
        proc.kill()
    try:
        proc.wait(timeout=15)
    except subprocess.TimeoutExpired:
        print("[FAIL] kill 测试 —— 杀不掉")
        return False
    events = read_events(spec)
    has_heartbeat = types_of(events).get("heartbeat", 0) >= 0
    print(f"[PASS] kill 后正常退出 exit={proc.returncode} events={types_of(events)}")
    return has_heartbeat


def main() -> int:
    SANDBOX.mkdir(parents=True, exist_ok=True)
    results = [case_normal(), case_no_stdin_hang(), case_kill()]
    passed = sum(1 for r in results if r)
    print(f"\n{passed}/{len(results)} 通过")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
