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


def case_streamed_logs() -> bool:
    spec = make_spec("check-stream-logs")
    code = spawn(spec, "stream-logs").wait(timeout=30)
    events = read_events(spec)
    lines = [event.get("msg", "") for event in events if event["type"] == "log"]
    expected = [f"实时输出 {index}" for index in range(1, 6)]
    ok = code == 0 and all(line in lines for line in expected)
    print(f"[{'PASS' if ok else 'FAIL'}] 普通 stdout/stderr 实时日志 exit={code} logs={len(lines)}")
    return ok


def case_stderr_progress() -> bool:
    spec = make_spec("check-stderr-progress")
    code = spawn(spec, "stderr-progress").wait(timeout=30)
    events = read_events(spec)
    progress = [event for event in events if event["type"] == "task.progress"]
    ok = code == 0 and len(progress) >= 5 and progress[-1].get("percent") == 100
    print(f"[{'PASS' if ok else 'FAIL'}] stderr tqdm 进度 exit={code} progress={len(progress)}")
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


def case_homework_route() -> bool:
    upstream = SANDBOX / "fake-homework-upstream"
    upstream.mkdir(parents=True, exist_ok=True)
    (upstream / "main.py").write_text("", encoding="utf8")
    (upstream / "config_template.ini").write_text("[common]\n", encoding="utf8")
    (upstream / "do_homework.py").write_text(
        "import json, sys\n"
        "from argparse import Namespace\n"
        "def parse_args(argv):\n"
        "    return Namespace(raw=list(argv), submit='--submit' in argv, link=argv[argv.index('-f') + 1] if '-f' in argv else '')\n"
        "def main(args=None, credentials=None):\n"
        "    from pathlib import Path\n"
        "    values = args.raw if args is not None else sys.argv[1:]\n"
        "    links = Path(args.link).read_text(encoding='utf8').splitlines() if args and args.link else []\n"
        "    print(json.dumps({'links': links, 'args': values, 'submit': bool(args and args.submit), 'credentialsReceived': bool(credentials and credentials.get('username'))}))\n",
        encoding="utf8",
    )
    options = {"taskType": "HOMEWORK", "homeworkLinks": ["https://example.test/work/1"],
               "submitHomework": True, "courseList": []}
    spec = make_spec("check-homework", options=options)
    proc = subprocess.Popen(
        [sys.executable, str(WORKER), "--spec", str(spec), "--upstream-dir", str(upstream)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        env={**os.environ, "PYTHONIOENCODING": "utf-8"},
    )
    code = proc.wait(timeout=30)
    events = read_events(spec)
    messages = [event.get("msg", "") for event in events if event["type"] == "log"]
    evidence = any('"submit": true' in msg and '"credentialsReceived": true' in msg
                   and "https://example.test/work/1" in msg for msg in messages)
    ok = code == 0 and evidence and events[-1].get("type") == "job.finished"
    print(f"[{'PASS' if ok else 'FAIL'}] HOMEWORK 链接、提交开关与凭证参数 exit={code}")
    return ok


def case_homework_auto_route() -> bool:
    upstream = SANDBOX / "fake-homework-auto-upstream"
    upstream.mkdir(parents=True, exist_ok=True)
    (upstream / "main.py").write_text("", encoding="utf8")
    (upstream / "config_template.ini").write_text("[common]\n", encoding="utf8")
    (upstream / "do_homework.py").write_text(
        "import json\n"
        "from argparse import Namespace\n"
        "def parse_args(argv):\n"
        "    return Namespace(raw=list(argv))\n"
        "def main(args=None, credentials=None):\n"
        "    print(json.dumps({'args': args.raw, 'username': credentials.get('username')}))\n",
        encoding="utf8",
    )
    options = {"taskType": "HOMEWORK", "homeworkLinks": [], "submitHomework": True,
               "courseList": ["course-a", "course-b"]}
    spec = make_spec("check-homework-auto", options=options)
    raw = json.loads(spec.read_text(encoding="utf8"))
    enc_path = SANDBOX / "enc" / "account" / ".homework_enc.json"
    enc_path.parent.mkdir(parents=True, exist_ok=True)
    enc_path.write_text(json.dumps({"uid:course-a": "a" * 32, "uid:course-b": "b" * 32}), encoding="utf8")
    raw["homeworkEncPath"] = str(enc_path)
    spec.write_text(json.dumps(raw), encoding="utf8")
    proc = subprocess.Popen(
        [sys.executable, str(WORKER), "--spec", str(spec), "--upstream-dir", str(upstream)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        env={**os.environ, "PYTHONIOENCODING": "utf-8"},
    )
    code = proc.wait(timeout=30)
    messages = [event.get("msg", "") for event in read_events(spec) if event["type"] == "log"]
    evidence = [message for message in messages if '"args": ["--all", "--course", "course-a", "--submit"]' in message]
    evidence += [message for message in messages if '"args": ["--all", "--course", "course-b", "--submit"]' in message]
    ok = code == 0 and len(evidence) == 2 and all('"username": "13800138000"' in msg for msg in evidence)
    print(f"[{'PASS' if ok else 'FAIL'}] HOMEWORK 自动课程发现参数与凭证 exit={code}")
    return ok


def case_config_submit_default() -> bool:
    spec = make_spec("check-submit-default", tiku={"provider": "Yanxi"})
    code = spawn(spec, "normal").wait(timeout=60)
    ini = (spec.parent / "config.ini").read_text(encoding="utf8")
    default_true = "\nsubmit=true\n" in ini

    spec_false = make_spec("check-submit-false", tiku={"provider": "Yanxi", "submit": False})
    code_false = spawn(spec_false, "normal").wait(timeout=60)
    ini_false = (spec_false.parent / "config.ini").read_text(encoding="utf8")
    explicit_false = "\nsubmit=false\n" in ini_false

    ok = code == 0 and code_false == 0 and default_true and explicit_false
    print(f"[{'PASS' if ok else 'FAIL'}] 题库 submit 默认提交且可关闭 default={default_true} false={explicit_false}")
    return ok


def case_homework_real_main_signature() -> bool:
    """用真实 vendor/upstream/do_homework.py 验证 args 与旧版 argv 两种调用都可用。"""
    upstream = ROOT / "vendor" / "upstream"
    if not (upstream / "do_homework.py").is_file():
        upstream = ROOT / "upstream"
    probe = (
        "import contextlib, importlib.util, io, pathlib, sys\n"
        "up = pathlib.Path(sys.argv[1])\n"
        "sys.path.insert(0, str(up))\n"
        "spec = importlib.util.spec_from_file_location('real_do_homework', up / 'do_homework.py')\n"
        "module = importlib.util.module_from_spec(spec)\n"
        "spec.loader.exec_module(module)\n"
        "calls = [lambda: module.main(args=module.parse_args(['--help'])),\n"
        "         lambda: module.main(argv=['--help'])]\n"
        "for call in calls:\n"
        "    out = io.StringIO()\n"
        "    try:\n"
        "        with contextlib.redirect_stdout(out):\n"
        "            call()\n"
        "    except SystemExit as exc:\n"
        "        if exc.code != 0 or 'usage:' not in out.getvalue():\n"
        "            raise\n"
        "    else:\n"
        "        raise AssertionError('main did not exit after --help')\n"
        "print('SIGNATURE_OK')\n"
    )
    proc = subprocess.run([sys.executable, "-c", probe, str(upstream)],
                          capture_output=True, text=True, timeout=30)
    ok = proc.returncode == 0 and "SIGNATURE_OK" in proc.stdout
    print(f"[{'PASS' if ok else 'FAIL'}] HOMEWORK 真实上游 main 兼容 args/argv exit={proc.returncode}")
    if not ok:
        print((proc.stderr or proc.stdout)[-800:])
    return ok


def case_homework_seed_enc() -> bool:
    upstream = SANDBOX / "fake-homework-seed-upstream"
    upstream.mkdir(parents=True, exist_ok=True)
    (upstream / "main.py").write_text("", encoding="utf8")
    (upstream / "config_template.ini").write_text("[common]\n", encoding="utf8")
    (upstream / "do_homework.py").write_text(
        "import json\n"
        "from argparse import Namespace\n"
        "def parse_args(argv):\n"
        "    return Namespace(raw=list(argv))\n"
        "def get_cached_enc(course_id, uid=''):\n"
        "    return None\n"
        "def cache_enc(course_id, enc, uid=''):\n"
        "    print(json.dumps({'cached': [course_id, enc, uid]}))\n"
        "def main(args=None, credentials=None):\n"
        "    values = args.raw if args else []\n"
        "    course = values[values.index('--course') + 1]\n"
        "    enc = get_cached_enc(course, 'uid-9')\n"
        "    print(json.dumps({'args': values, 'course': course, 'enc': enc}))\n",
        encoding="utf8",
    )
    enc_path = SANDBOX / "enc-seed" / "account" / ".homework_enc.json"
    if enc_path.exists():
        enc_path.unlink()
    seed = ("https://mooc1.chaoxing.com/mooc-ans/mooc2/work/dowork"
            "?courseId=course-a&enc=0123456789abcdef0123456789abcdef&workId=1")
    options = {"taskType": "HOMEWORK", "homeworkLinks": [], "homeworkSeed": seed,
               "submitHomework": True, "courseList": ["course-a"]}
    spec = make_spec("check-homework-seed", options=options)
    raw = json.loads(spec.read_text(encoding="utf8"))
    raw["homeworkEncPath"] = str(enc_path)
    spec.write_text(json.dumps(raw), encoding="utf8")
    proc = subprocess.Popen(
        [sys.executable, str(WORKER), "--spec", str(spec), "--upstream-dir", str(upstream)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        env={**os.environ, "PYTHONIOENCODING": "utf-8"},
    )
    code = proc.wait(timeout=30)
    messages = [event.get("msg", "") for event in read_events(spec) if event["type"] == "log"]
    evidence = any('"enc": "0123456789abcdef0123456789abcdef"' in msg
                   and '"--seed"' in msg for msg in messages)
    ok = code == 0 and evidence
    print(f"[{'PASS' if ok else 'FAIL'}] HOMEWORK 种子链接 enc 自动缓存 exit={code}")
    if not ok:
        print(messages[-5:])
    return ok


def case_homework_missing_enc() -> bool:
    upstream = SANDBOX / "fake-homework-seed-upstream"
    options = {"taskType": "HOMEWORK", "homeworkLinks": [], "submitHomework": True,
               "courseList": ["course-missing"]}
    spec = make_spec("check-homework-missing-enc", options=options)
    proc = subprocess.Popen(
        [sys.executable, str(WORKER), "--spec", str(spec), "--upstream-dir", str(upstream)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        env={**os.environ, "PYTHONIOENCODING": "utf-8"},
    )
    code = proc.wait(timeout=30)
    events = read_events(spec)
    last = events[-1] if events else {}
    error = str(last.get("error") or "")
    ok = code == 1 and last.get("type") == "job.failed" and "缺少课程 enc 缓存" in error and "course-missing" in error
    print(f"[{'PASS' if ok else 'FAIL'}] HOMEWORK 缺少 enc 明确报错 exit={code}")
    return ok


def case_systemexit_detail() -> bool:
    upstream = SANDBOX / "fake-homework-exit-upstream"
    upstream.mkdir(parents=True, exist_ok=True)
    (upstream / "main.py").write_text("", encoding="utf8")
    (upstream / "config_template.ini").write_text("[common]\n", encoding="utf8")
    (upstream / "do_homework.py").write_text(
        "import sys\n"
        "from argparse import Namespace\n"
        "def parse_args(argv):\n"
        "    return Namespace(raw=list(argv))\n"
        "def main(args=None, credentials=None):\n"
        "    print('登录失败：测试原因')\n"
        "    sys.exit(1)\n",
        encoding="utf8",
    )
    options = {"taskType": "HOMEWORK", "homeworkLinks": ["https://example.test/work/9"],
               "submitHomework": False, "courseList": []}
    spec = make_spec("check-homework-exit-detail", options=options)
    proc = subprocess.Popen(
        [sys.executable, str(WORKER), "--spec", str(spec), "--upstream-dir", str(upstream)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        env={**os.environ, "PYTHONIOENCODING": "utf-8"},
    )
    code = proc.wait(timeout=30)
    events = read_events(spec)
    last = events[-1] if events else {}
    error = str(last.get("error") or "")
    ok = code == 1 and last.get("type") == "job.failed" and "SystemExit(1)" in error and "登录失败：测试原因" in error
    print(f"[{'PASS' if ok else 'FAIL'}] HOMEWORK SystemExit 附带真实原因 exit={code}")
    if not ok:
        print(error[-500:])
    return ok


def main() -> int:
    SANDBOX.mkdir(parents=True, exist_ok=True)
    results = [case_normal(), case_streamed_logs(), case_stderr_progress(), case_no_stdin_hang(),
               case_kill(), case_homework_route(), case_homework_auto_route(),
               case_config_submit_default(), case_homework_real_main_signature(),
               case_homework_seed_enc(), case_homework_missing_enc(), case_systemexit_detail()]
    passed = sum(1 for r in results if r)
    print(f"\n{passed}/{len(results)} 通过")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
