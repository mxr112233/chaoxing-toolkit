#!/usr/bin/env python3
"""One-shot account login/course probe. Credentials arrive only through stdin."""
import contextlib
import json
import os
import sys
import traceback

from upstream_compat import prepare_upstream


def main() -> int:
    request = json.load(sys.stdin)
    upstream_dir = os.environ.get("SUPERSTAR_UPSTREAM_DIR", "")
    if not upstream_dir or not os.path.isdir(upstream_dir):
        print(json.dumps({"ok": False, "code": "UPSTREAM_MISSING", "message": "找不到上游程序目录"}))
        return 0
    prepare_upstream()
    sys.path.insert(0, upstream_dir)
    try:
        from api.base import Account, Chaoxing

        client = Chaoxing(Account(request["username"], request["password"]))
        with contextlib.redirect_stdout(sys.stderr):
            result = client.login()
            if not result.get("status"):
                # The upstream's msg2 is remote-controlled text. Keep it out of API responses.
                response = {"ok": False, "code": "LOGIN_FAILED", "message": "学习通账号或密码验证失败"}
            elif request.get("action") == "courses":
                courses = client.get_course_list()
                response = {"ok": True, "courses": courses}
            else:
                response = {"ok": True, "message": "登录成功"}
        print(json.dumps(response, ensure_ascii=False))
        return 0
    except Exception as error:
        # Do not serialize exception locals or request data, which may contain credentials.
        print(json.dumps({"ok": False, "code": "UPSTREAM_ERROR", "message": "上游登录或课程读取失败", "raw": type(error).__name__}, ensure_ascii=False))
        traceback.print_exc(file=sys.stderr)
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
