#!/usr/bin/env python3
"""事件发射器：一行一个 JSON，写入 events.jsonl，逐条 flush。"""
import json
import os
import threading
import time


class EventSink:
    def __init__(self, path: str, job_id: str):
        self._lock = threading.Lock()
        self._seq = 0
        self._job_id = job_id
        self._fh = open(path, "a", encoding="utf8", buffering=1)

    def emit(self, type_: str, **fields) -> None:
        with self._lock:
            self._seq += 1
            record = {
                "seq": self._seq,
                "ts": round(time.time(), 3),
                "jobId": self._job_id,
                "type": type_,
            }
            record.update(fields)
            self._fh.write(json.dumps(record, ensure_ascii=False) + "\n")
            self._fh.flush()
            try:
                os.fsync(self._fh.fileno())
            except OSError:
                pass

    def close(self) -> None:
        with self._lock:
            try:
                self._fh.close()
            except Exception:
                pass
