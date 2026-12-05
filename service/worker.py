#!/usr/bin/env python3
"""单任务执行器：读 job-spec → 生成 config.ini → 运行上游 → 写 events.jsonl。

设计约束（都来自上游真实代码，见 RECON.md）：
- 上游把 cookies.txt / cache.json / chaoxing.log 写在当前工作目录 → 必须先 chdir 到任务私有目录
- 上游缺账密时走 input() → stdin 必须重定向，否则容器里永久挂起
- 上游用 print(..., flush=True) 刷进度条到 stdout → stdout 必须转存文件，不能用来传事件
- -c 配置文件与 -u/-p/-l 互斥（main.py:181-187）→ 一切都靠 ini
本脚本不改上游任何一行代码。
"""
import argparse
import json
import os
import re
import sys
import threading
import time
import traceback
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from events import EventSink
from ini_writer import build as build_ini

# api/process.py:57 的固定格式：当前任务: {name} |####| 42%  01:20/03:10
PROGRESS_RE = re.compile(r"当前任务:\s*(.+?)\s*\|[^|]*\|\s*(\d+)%\s+(\S+)/(\S+)")
HEARTBEAT_SECONDS = 15


def _redirect(stream_fd: int, target: Path, flags: int) -> None:
    fd = os.open(str(target), flags, 0o644)
    os.dup2(fd, stream_fd)
    if fd != stream_fd:
        os.close(fd)


class ProgressTailer(threading.Thread):
    """跟踪 stdout.log，把进度条正则解析成事件。"""

    def __init__(self, path: Path, emit, stop: threading.Event):
        super().__init__(daemon=True)
        self.path = path
        self.emit = emit
        self.stop = stop

    def _drain(self, offset: int, buf: str) -> tuple[int, str]:
        if not self.path.exists():
            return offset, buf
        size = self.path.stat().st_size
        if size <= offset:
            return offset, buf
        with open(self.path, "rb") as fh:
            fh.seek(offset)
            chunk = fh.read()
        buf += chunk.decode("utf8", "ignore")
        parts = re.split(r"[\r\n]+", buf)
        buf = parts.pop()
        for line in parts:
            hit = PROGRESS_RE.search(line)
            if hit:
                name, percent, cur, total = hit.groups()
                self.emit("task.progress", name=name.strip(), percent=int(percent),
                          position=cur, total=total)
        return size, buf

    def run(self) -> None:
        offset, buf = 0, ""
        while not self.stop.is_set():
            offset, buf = self._drain(offset, buf)
            time.sleep(0.5)
        self._drain(offset, buf)


class Heartbeat(threading.Thread):
    def __init__(self, emit, stop: threading.Event):
        super().__init__(daemon=True)
        self.emit = emit
        self.stop = stop

    def run(self) -> None:
        while not self.stop.wait(HEARTBEAT_SECONDS):
            self.emit("heartbeat")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--spec", required=True, help="job-spec.json 路径")
    parser.add_argument("--upstream-dir", default=None, help="上游代码目录，默认 <repo>/vendor/upstream")
    args = parser.parse_args()

    spec_path = Path(args.spec).resolve()
    spec = json.loads(spec_path.read_text(encoding="utf8"))
    job_id = spec.get("jobId") or spec_path.parent.name

    repo_root = Path(__file__).resolve().parent.parent
    upstream = (Path(args.upstream_dir).resolve() if args.upstream_dir
                else repo_root / "vendor" / "upstream")
    if not (upstream / "main.py").exists():
        print(f"[worker] 找不到上游代码：{upstream}，先跑 scripts/fetch-upstream.py", file=sys.stderr)
        return 3

    work = Path(spec.get("workDir") or spec_path.parent).resolve()
    work.mkdir(parents=True, exist_ok=True)

    events = EventSink(str(work / "events.jsonl"), job_id)
    template = Path(spec.get("templatePath") or (upstream / "config_template.ini"))
    ini_path = build_ini(template, spec, work / "config.ini")

    os.chdir(work)                                             # 上游状态文件写 CWD
    _redirect(1, work / "stdout.log", os.O_WRONLY | os.O_CREAT | os.O_APPEND)
    _redirect(0, Path(os.devnull), os.O_RDONLY)                # 防 input() 挂起

    # Windows 默认用 GBK 写重定向的 stdout，事件流会读成乱码；统一钉成 UTF-8
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass

    stop = threading.Event()
    events.emit("job.started", pid=os.getpid(), upstream=str(upstream), workDir=str(work))
    ProgressTailer(work / "stdout.log", events.emit, stop).start()
    Heartbeat(events.emit, stop).start()

    sys.path.insert(0, str(upstream))
    try:
        from loguru import logger

        logger.add(
            lambda msg: events.emit("log", level=msg.record["level"].name,
                                    msg=msg.record["message"].rstrip()),
            level="TRACE",
            format="{message}",
        )
    except ImportError:
        events.emit("log", level="WARNING", msg="loguru 未安装，上游日志不会进入事件流")

    started = time.time()
    status, error, tb = "success", None, None
    try:
        import main as upstream_main

        sys.argv = ["main.py", "-c", str(ini_path)]
        upstream_main.main()
    except SystemExit as exc:
        code = exc.code or 0
        if code:
            status, error = "failed", f"SystemExit({code})"
    except BaseException as exc:  # 上游 main() 会重抛
        status, error = "failed", f"{type(exc).__name__}: {exc}"
        tb = traceback.format_exc()

    stop.set()
    time.sleep(0.7)  # 让 tailer 收尾一次
    events.emit(
        "job.finished" if status == "success" else "job.failed",
        status=status,
        error=error,
        traceback=tb,
        elapsedSeconds=round(time.time() - started, 1),
        configPath=str(ini_path),
    )
    events.close()
    return 0 if status == "success" else 1


if __name__ == "__main__":
    sys.exit(main())
