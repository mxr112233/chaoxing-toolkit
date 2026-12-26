#!/usr/bin/env python3
"""把 job-spec 渲染成上游认的 config.ini。

**这里不做字段名映射。** job-spec 里的 `tiku` / `notification` 两个对象，
用的就是 upstream/config_template.ini 里 [tiku] / [notification] 段的键名，
原样写进去即可。

为什么删掉原来的映射表：那套表是照着"猜"写的——比如通知曾经拆成
`bark_key` / `telegram_chat_id`，而上游 api/notification.py 只读 `url` 和 `tg_chat_id`，
题库 GO题 的 token 上游叫 `go_authorization` 而不是 `tokens`。映射表的存在
让"猜错"变成了一件安静的事：ini 生成了、键名错了、上游默默不生效。
现在错只会在一个地方显形——设置页存了什么，ini 里就是什么。
"""
import configparser
from pathlib import Path

# 这两个对象里的键名与 ini 完全一致，只有 "extra" 是历史包袱，写进去会变成无意义的键
PASSTHROUGH_SKIP = {"extra"}


def _truthy(value) -> str:
    return "true" if value is True or str(value).lower() in {"1", "true", "yes"} else "false"


def _str(value) -> str:
    if isinstance(value, bool):
        return _truthy(value)
    return str(value)


def _write_section(cp: configparser.ConfigParser, name: str, values: dict) -> None:
    """把一个对象原样写成 ini 段。None 表示"这项没配"，跳过；其余照写。"""
    if not values:
        return
    if not cp.has_section(name):
        cp.add_section(name)
    for key, value in values.items():
        if value is None or key in PASSTHROUGH_SKIP:
            continue
        cp.set(name, key, _str(value))


def build(template_path: Path, spec: dict, out_path: Path) -> Path:
    cp = configparser.ConfigParser()
    cp.optionxform = str  # 保留键名大小写
    cp.read(template_path, encoding="utf8")

    account = spec.get("account") or {}
    options = spec.get("options") or {}

    if not cp.has_section("common"):
        cp.add_section("common")
    # 课程 id 列表必须拼成 "id,id,id"：上游按逗号切分，直接 str(list) 会写成
    # "['268741619', '268741620']" 这种 Python 列表字面量，上游会当成一个非法课程 id。
    courses = options.get("courseList") or []
    if isinstance(courses, (list, tuple)):
        course_list = ",".join(str(item).strip() for item in courses if str(item).strip())
    else:
        course_list = str(courses).strip()

    common = {
        "use_cookies": "false",
        "username": account.get("username", ""),
        "password": account.get("password", ""),
        "course_list": course_list,
        # 下面三个是 job-spec 的驼峰名 → ini 键名，属于 worker 协议的一部分（见 PLAN §4）
        "speed": _str(options.get("speed", 1)),
        "jobs": _str(options.get("jobs", 4)),
        "notopen_action": options.get("notopenAction", "retry"),
    }
    for key, value in common.items():
        cp.set("common", key, _str(value))

    # 题库与通知：键名就是上游的键名，一个字都不改。
    # 上游模板默认 submit=false（只保存不提交）；本工具默认交卷，
    # 旧设置里的 tiku JSON 没带 submit 字段时也按 true 处理。
    tiku = dict(spec.get("tiku") or {})
    tiku.setdefault("submit", True)
    _write_section(cp, "tiku", tiku)
    _write_section(cp, "notification", spec.get("notification") or {})

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with open(out_path, "w", encoding="utf8") as fh:
        cp.write(fh, space_around_delimiters=False)
    return out_path
