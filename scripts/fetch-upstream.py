#!/usr/bin/env python3
"""按 upstream.lock 拉取上游代码到 vendor/upstream。仓库本身不含上游代码。"""
import hashlib
import json
import pathlib
import shutil
import ssl
import sys
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
LOCK = ROOT / "upstream.lock"
VENDOR = ROOT / "vendor"
TARGET = VENDOR / "upstream"


def patch_logger() -> None:
    """Windows 受限沙箱下 multiprocessing 命名管道会被拒；去掉上游 loguru 的 enqueue=True。"""
    logger_file = TARGET / "api" / "logger.py"
    if not logger_file.is_file():
        return
    text = logger_file.read_text(encoding="utf8")
    patched = text.replace("colorize=True, enqueue=True, level=", "colorize=True, level=")
    if patched != text:
        logger_file.write_text(patched, encoding="utf8")
        print("[fetch] patched api/logger.py (enqueue=True removed)")


def main() -> int:
    lock = json.loads(LOCK.read_text(encoding="utf8"))
    repo_path = lock["repo"].removeprefix("https://github.com/").rstrip("/")
    url = f"https://codeload.github.com/{repo_path}/zip/{lock['commit']}"

    # 本机若存在 TLS 中间代理，可用 SKIP_TLS_VERIFY=1 跳过校验（哈希仍会核对）
    ctx = ssl.create_default_context()
    if __import__("os").environ.get("SKIP_TLS_VERIFY") == "1":
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE

    VENDOR.mkdir(exist_ok=True)
    tmp = VENDOR / "_upstream.zip"
    print(f"[fetch] {url}")
    with urllib.request.urlopen(url, context=ctx, timeout=120) as resp:
        data = resp.read()
    tmp.write_bytes(data)

    digest = hashlib.sha256(data).hexdigest()
    expected = lock.get("archiveSha256")
    if expected and digest != expected.lower():
        print(f"[fetch] 哈希不符，拒绝解压\n  期望 {expected}\n  实际 {digest}")
        tmp.unlink(missing_ok=True)
        return 2

    if TARGET.exists():
        shutil.rmtree(TARGET)
    with zipfile.ZipFile(tmp) as zf:
        zf.extractall(VENDOR / "_tmp")
    inner = next((VENDOR / "_tmp").iterdir())
    inner.rename(TARGET)
    shutil.rmtree(VENDOR / "_tmp")
    tmp.unlink(missing_ok=True)
    patch_logger()
    print(f"[fetch] OK -> {TARGET}  ({digest[:12]})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
