"""把上游项目的前端页面渲染成本机/局域网版，塞进 APK 的 assets/web。

背景
----
「网络设置」里要求：同一个 WiFi 下，老师用浏览器打开 http://手机IP:8848/ 就能叫号。
那套页面就是上游项目（github-xiaoli/class-call-system，v3）的同一份前端。
上游的 `v3/tools/build_remote.py` 会把它渲染成「远端版」（CC_REMOTE=true，走 P2P）；
本机/局域网版只需要把 `static/config.js` 里的那一行改成 CC_REMOTE=false，
页面代码一行不改 —— 所有命令自动走 /api/rpc，也就是本 APK 内嵌的 HTTP 服务。

产物是**提交进仓库**的（app/src/main/assets/web），
所以跑 CI 出包不需要上游源码；只有上游页面更新时才需要重新跑一遍这个脚本。

用法
----
    git clone --depth 1 -b 测试 https://github.com/github-xiaoli/class-call-system.git ../upstream
    python tools/build_web.py --src ../upstream/v3
"""

from __future__ import annotations

import argparse
import os
import shutil
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "web")

PAGE_FILES = {
    "index": "index.html",
    "roster": "roster.html",
    "monitor": "monitor.html",
    "logs": "logs.html",
    "settings": "settings.html",
    "files": "files.html",
    "remote": "remote.html",
    "devices": "devices.html",
}

PARTIALS = ("index", "roster", "monitor", "logs", "settings",
            "files", "remote", "devices")

CONFIG_JS = """/* 由 tools/build_web.py 生成：局域网/本机版（命令走 /api/rpc，不走 P2P） */
window.CC_REMOTE = false;
window.CC_SIGNAL = "%s";
"""

# 安卓版只迁移了 叫号 / 消息 / 监控 / 个性化设置 / 网络设置，
# 文件传输、远程控制、设备管理这三个入口从侧边栏隐藏（页面还在，直接输网址会提示未迁移）。
LOCAL_CSS = """/* 由 tools/build_web.py 生成：安卓版隐藏未迁移的入口 */
.app-item[href="/files"],
.app-item[href="/remote"],
.app-item[href="/devices"] { display: none !important; }
"""

INJECT = '<link rel="stylesheet" href="/static/local.css">'


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True,
                    help="上游 v3 目录（里面要有 templates/ 和 static/）")
    ap.add_argument("--signal", default="wss://signal.xhzx.qzz.io")
    args = ap.parse_args()

    src = os.path.abspath(args.src)
    if not os.path.isdir(os.path.join(src, "templates")):
        print("找不到 templates/：" + src)
        return 2

    try:
        from jinja2 import Environment, FileSystemLoader, select_autoescape
    except ImportError:
        print("需要 jinja2：python -m pip install jinja2")
        return 2

    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)

    env = Environment(
        loader=FileSystemLoader(os.path.join(src, "templates")),
        autoescape=select_autoescape(["html"]),
    )
    env.globals["version"] = "3.1.0"
    env.globals["asset_v"] = "3.1.0b3"

    # 每个页面一个外壳（URL 用 /roster 这种形式，由内嵌 HTTP 服务做映射）
    for name, out in PAGE_FILES.items():
        html = env.get_template("app.html").render(initial=name)
        with open(os.path.join(OUT, out), "w", encoding="utf-8") as f:
            f.write(html)
        print("render", out)

    os.makedirs(os.path.join(OUT, "partials"), exist_ok=True)
    for name in PARTIALS:
        html = env.get_template("partials/%s.html" % name).render(active="")
        with open(os.path.join(OUT, "partials", name + ".html"), "w", encoding="utf-8") as f:
            f.write(html)
        print("render partials/%s.html" % name)

    # 静态资源原样拷过来，只改 config.js
    shutil.copytree(os.path.join(src, "static"), os.path.join(OUT, "static"))
    with open(os.path.join(OUT, "static", "config.js"), "w", encoding="utf-8") as f:
        f.write(CONFIG_JS % args.signal)
    print("write static/config.js（CC_REMOTE=false）")
    with open(os.path.join(OUT, "static", "local.css"), "w", encoding="utf-8") as f:
        f.write(LOCAL_CSS)
    print("write static/local.css（隐藏未迁移入口）")

    # 给每个页面注入 local.css（把侧边栏里没迁移的入口藏掉）
    for name, out in PAGE_FILES.items():
        path = os.path.join(OUT, out)
        with open(path, "r", encoding="utf-8") as f:
            html = f.read()
        if "</head>" in html and INJECT not in html:
            html = html.replace("</head>", INJECT + "\n</head>", 1)
            with open(path, "w", encoding="utf-8") as f:
                f.write(html)

    total = 0
    for dirpath, _dirs, files in os.walk(OUT):
        for fn in files:
            total += os.path.getsize(os.path.join(dirpath, fn))
    print("\n产物：%s（%.1f KB）" % (OUT, total / 1024.0))
    return 0


if __name__ == "__main__":
    sys.exit(main())
