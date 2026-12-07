"""命令契约核对：浏览器页面调用的命令，安卓端是不是都实现了。

为什么需要它
------------
安卓端和浏览器端靠一张「命令表」通信（`{cmd, payload}`）。
如果页面调 `camera.snapshot`、安卓端写成 `cameras.snapshot`，编译期完全看不出来，
只有到真机上点一下才会发现「点了没反应」。这个脚本把这类错在第 0 秒就抓出来。

做法
----
1. 扫 `app/src/main/assets/web/**`（打包进 APK 的那套页面），
   提取所有 `api("xxx")` / `api('xxx')` 里的命令名；
2. 扫 `core/Api.java`，看每个命令名是不是出现过（`"xxx".equals(c)` 或分支判断）；
3. 排除「按需求明确不迁移」的命令（文件传输 / 远程控制 / 在线升级），
   剩下的只要缺一个就报错退出（CI 里会拦住）。

用法
----
    python tools/check_contract.py
"""

from __future__ import annotations

import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WEB = os.path.join(ROOT, "app", "src", "main", "assets", "web")
API_JAVA = os.path.join(ROOT, "app", "src", "main", "java", "com", "xiaoli", "xhzx",
                        "classcaller", "core", "Api.java")

# 按需求明确不迁移的功能：页面里还留着入口（侧边栏已隐藏），但安卓端会回「未迁移」
NOT_MIGRATED = {"input", "input.combo",
                # 上游「在线升级」里这三条是 Windows 版的做法，安卓版用 update.check/
                # download/install 自实现了，这三个入口页面已隐藏，留着不算漏实现
                "update.channel", "update.rollback", "update.start"}
NOT_MIGRATED_PREFIX = ("fs.",)

CALL_RE = re.compile(r"""api\(\s*["']([A-Za-z][A-Za-z0-9._]*)["']""")


def web_commands() -> dict[str, set[str]]:
    found: dict[str, set[str]] = {}
    for dirpath, _dirs, names in os.walk(WEB):
        for fn in names:
            if not fn.endswith((".js", ".html")):
                continue
            path = os.path.join(dirpath, fn)
            text = io.open(path, encoding="utf-8", errors="ignore").read()
            for m in CALL_RE.finditer(text):
                found.setdefault(m.group(1), set()).add(
                    os.path.relpath(path, ROOT).replace(os.sep, "/"))
    return found


def main() -> int:
    if not os.path.isdir(WEB):
        print("找不到 assets/web，先跑 tools/build_web.py")
        return 2
    api = io.open(API_JAVA, encoding="utf-8", errors="ignore").read()
    cmds = web_commands()
    print("页面调用到的命令：%d 个" % len(cmds))

    missing = []
    skipped = []
    for cmd in sorted(cmds):
        if cmd in NOT_MIGRATED or cmd.startswith(NOT_MIGRATED_PREFIX):
            skipped.append(cmd)
            continue
        if ('"%s"' % cmd) in api:
            continue
        missing.append(cmd)

    print("\n已实现（或不迁移）共 %d 个；不迁移 %d 个：%s"
          % (len(cmds) - len(missing), len(skipped), "、".join(skipped) or "无"))
    if missing:
        print("\n!! 安卓端没有实现这些命令（页面点了会没反应）：")
        for cmd in missing:
            print("   - %-24s 被这些页面调用：%s"
                  % (cmd, "、".join(sorted(cmds[cmd]))))
        return 1
    print("\n命令契约一致：页面调用的每个命令，安卓端都有对应处理。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
