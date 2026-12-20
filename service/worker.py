#!/usr/bin/env python3
"""单任务执行器：读 job-spec → 生成 config.ini → 运行上游 → 写 events.jsonl。

设计约束（都来自上游真实代码，见 RECON.md）：
- 上游把 cookies.txt / cache.json / chaoxing.log 写在当前工作目录 → 必须先 chdir 到任务私有目录
- 上游缺账密时走 input() → stdin 必须重定向，否则容器里永久挂起
- 上游用 print(..., flush=True) 刷进度条到 stdout → stdout 必须转存文件，不能用来传事件
- -c 配置文件与 -u/-p/-l 互斥（main.py:181-187）→ 一切都靠 ini
课程任务调用上游 main.py，作业任务调用上游 do_homework.py 的自动课程模式或链接模式。
"""
import argparse
import json
import os
import re
import shutil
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
TQDM_PROGRESS_RE = re.compile(r"^\s*(.+?):\s*(\d+)%\|.*?\|\s*(\S+)/([^\s]+)")
ANSI_RE = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
HEARTBEAT_SECONDS = 15


def _redirect(stream_fd: int, target: Path, flags: int) -> None:
    fd = os.open(str(target), flags, 0o644)
    os.dup2(fd, stream_fd)
    if fd != stream_fd:
        os.close(fd)


class ProgressTailer(threading.Thread):
    """跟踪上游 stdout/stderr，将文本日志与进度统一转成事件。"""

    def __init__(self, paths: tuple[Path, ...], emit, stop: threading.Event):
        super().__init__(daemon=True)
        self.paths = paths
        self.emit = emit
        self.stop = stop
        self.offsets = {path: 0 for path in paths}
        self.buffers = {path: "" for path in paths}

    def _parse_line(self, line: str) -> None:
        line = ANSI_RE.sub("", line).strip()
        if line:
            self.emit("log", level="INFO", msg=line)
        hit = PROGRESS_RE.search(line)
        if hit:
            name, percent, cur, total = hit.groups()
        else:
            hit = TQDM_PROGRESS_RE.search(line)
            if not hit:
                return
            name, percent, cur, total = hit.groups()
        self.emit("task.progress", name=name.strip(), percent=int(percent),
                  position=cur, total=total)

    def _drain(self, path: Path) -> None:
        offset = self.offsets[path]
        if not path.exists():
            return
        size = path.stat().st_size
        if size <= offset:
            return
        with open(path, "rb") as fh:
            fh.seek(offset)
            chunk = fh.read()
        buf = self.buffers[path] + chunk.decode("utf8", "ignore")
        parts = re.split(r"[\r\n]+", buf)
        self.buffers[path] = parts.pop()
        self.offsets[path] = size
        for line in parts:
            self._parse_line(line)

    def run(self) -> None:
        while not self.stop.is_set():
            for path in self.paths:
                self._drain(path)
            time.sleep(0.25)
        for path in self.paths:
            self._drain(path)
            if self.buffers[path]:
                self._parse_line(self.buffers[path])
                self.buffers[path] = ""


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
    task_type = spec.get("options", {}).get("taskType", "COURSE")
    required_entry = "do_homework.py" if task_type == "HOMEWORK" else "main.py"
    if not (upstream / required_entry).exists():
        print(f"[worker] 找不到上游入口 {required_entry}：{upstream}，先跑 scripts/fetch-upstream.py", file=sys.stderr)
        return 3

    work = Path(spec.get("workDir") or spec_path.parent).resolve()
    work.mkdir(parents=True, exist_ok=True)

    events = EventSink(str(work / "events.jsonl"), job_id)
    template = Path(spec.get("templatePath") or (upstream / "config_template.ini"))
    ini_path = build_ini(template, spec, work / "config.ini")

    os.chdir(work)                                             # 上游状态文件写 CWD
    _redirect(1, work / "stdout.log", os.O_WRONLY | os.O_CREAT | os.O_APPEND)
    _redirect(2, work / "stderr.log", os.O_WRONLY | os.O_CREAT | os.O_APPEND)
    _redirect(0, Path(os.devnull), os.O_RDONLY)                # 防 input() 挂起

    # Windows 默认用 GBK 写重定向的 stdout，事件流会读成乱码；统一钉成 UTF-8
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass

    stop = threading.Event()
    events.emit("job.started", pid=os.getpid(), upstream=str(upstream), workDir=str(work))
    ProgressTailer((work / "stdout.log", work / "stderr.log"), events.emit, stop).start()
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
        task_type = spec.get("options", {}).get("taskType", "COURSE")
        if task_type == "HOMEWORK":
            import importlib.util
            homework_script = upstream / "do_homework.py"
            if not homework_script.is_file():
                raise FileNotFoundError(f"上游作业脚本不存在：{homework_script}")
            options = spec.get("options", {})
            homework_links = options.get("homeworkLinks", [])
            course_ids = options.get("courseList", [])
            module_spec = importlib.util.spec_from_file_location("upstream_do_homework", homework_script)
            homework = importlib.util.module_from_spec(module_spec)
            module_spec.loader.exec_module(homework)
            shared_enc_cache = Path(spec.get("homeworkEncPath", ""))
            local_enc_cache = work / ".homework_enc.json"
            if shared_enc_cache and shared_enc_cache.is_file():
                shutil.copy2(shared_enc_cache, local_enc_cache)
            submit = bool(options.get("submitHomework", False))
            account = spec.get("account", {})
            try:
                if homework_links:
                    links_file = work / "homework-links.txt"
                    links_file.write_text("\n".join(homework_links) + "\n", encoding="utf8")
                    argv = (["--submit"] if submit else []) + ["-f", str(links_file)]
                    homework.main(args=homework.parse_args(argv), credentials=account)
                else:
                    if not course_ids:
                        raise ValueError("作业自动模式至少需要选择一门课程")
                    for course_id in course_ids:
                        argv = ["--all", "--course", str(course_id)] + (["--submit"] if submit else [])
                        homework.main(args=homework.parse_args(argv), credentials=account)
            finally:
                if local_enc_cache.is_file() and str(spec.get("homeworkEncPath", "")).strip():
                    shared_enc_cache.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(local_enc_cache, shared_enc_cache)
        else:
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
