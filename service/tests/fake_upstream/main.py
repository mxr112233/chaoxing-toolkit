"""测试用假上游：模拟 main.py 行为，不需要网络和真实账号。

FAKE_MODE 环境变量：
- normal（默认）：正常刷 3 个章节
- input：模拟缺账密走 input() 分支（验证不会永久挂起）
- hang：长时间睡眠（验证能被杀掉且不留进程）
- mixed：课程 ID 999999999 长时间运行，其余任务正常完成（验证动态并发）
"""
import argparse
import os
import sys
import time


def parse_args():
    parser = argparse.ArgumentParser()
    parser.add_argument("-c", "--config", default=None)
    return parser.parse_args()


def main():
    mode = os.environ.get("FAKE_MODE", "normal")
    args = parse_args()
    print(f"假上游启动 mode={mode} config={args.config}", file=sys.stderr)
    if not args.config:
        raise SystemExit(2)

    if mode == "input":
        input("请输入你的手机号")

    if mode == "stderr-progress":
        for pct in (0, 25, 50, 75, 100):
            print(f"video-1.mp4: {pct}%|{'#' * (pct // 10):<10}| 00:{pct // 5:02d}/00:20", file=sys.stderr, flush=True)
            time.sleep(0.12)
        return

    if mode == "stream-logs":
        for index in range(5):
            print(f"实时输出 {index + 1}", file=sys.stderr, flush=True)
            time.sleep(0.12)
        return

    if mode == "hang":
        for _ in range(120):
            time.sleep(1)
        return

    if mode == "mixed":
        with open(args.config, encoding="utf-8") as config_file:
            if "999999999" in config_file.read():
                for _ in range(120):
                    time.sleep(1)
                return

    for chapter in range(1, 4):
        print(f"开始学习章节 {chapter}", file=sys.stderr)
        for pct in (0, 25, 50, 75, 100):
            bar = "#" * (pct // 10)
            print(f"\r当前任务: 章节{chapter}视频 |{bar}| {pct}%  00:{pct // 100:02d}/00:20",
                  end="", flush=True)
            time.sleep(0.12)
    print("")
    print("所有课程学习任务已完成", file=sys.stderr)
