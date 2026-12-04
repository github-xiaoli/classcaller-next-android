"""把浏览器端的前端页面打包进 APK 的 assets/web。

为什么要这个脚本
----------------
「网络设置」里要求：同一个 WiFi 下，老师用浏览器打开 http://手机IP:8848/ 就能叫号。
那套页面就是上游项目（class-call-system）的同一份前端，本仓库不重复造，
而是从已部署的 Cloudflare Pages 站点抓下来，改一行 config.js 后塞进 APK。

抓的是「远端版」（配置里 CC_REMOTE=true，靠 P2P 直连）；
本机/局域网版只需要把那一行改成 CC_REMOTE=false，页面代码一行都不用动 ——
所有命令会自动走 /api/rpc，也就是本 APK 内嵌的 HTTP 服务。

用法
----
    python tools/fetch_web.py                    # 默认抓上游 Pages 站点
    python tools/fetch_web.py --base https://xxx # 换成别的镜像/自建站

产物
----
    app/src/main/assets/web/...
"""

from __future__ import annotations

import argparse
import os
import sys
import urllib.request

DEFAULT_BASE = "https://classcaller.pages.dev"

FILES = [
    "index.html",
    "roster.html",
    "monitor.html",
    "logs.html",
    "settings.html",
    "app.html",
    "files.html",
    "remote.html",
    "devices.html",
    "partials/index.html",
    "partials/roster.html",
    "partials/monitor.html",
    "partials/logs.html",
    "partials/settings.html",
    "partials/files.html",
    "partials/remote.html",
    "partials/devices.html",
    "static/style.css",
    "static/cc.js",
    "static/p2p.js",
    "static/app.js",
    "static/roster.js",
    "static/monitor.js",
    "static/logs.js",
    "static/settings.js",
    "static/files.js",
    "static/remote.js",
    "static/devices.js",
    "static/login.js",
    "static/router.js",
    "static/shell.js",
]

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "web")

CONFIG_JS = """/* 由 tools/fetch_web.py 生成：局域网/本机版（命令走 /api/rpc，不走 P2P） */
window.CC_REMOTE = false;
window.CC_SIGNAL = "%s";
"""


def fetch(url: str, timeout: float = 30.0) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "ClassCallerAndroid-build"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=DEFAULT_BASE)
    ap.add_argument("--signal", default="wss://signal.xhzx.qzz.io")
    args = ap.parse_args()
    base = args.base.rstrip("/")

    ok = 0
    miss = []
    for rel in FILES:
        url = "%s/%s" % (base, rel)
        dst = os.path.join(OUT, rel.replace("/", os.sep))
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        try:
            data = fetch(url)
        except Exception as exc:  # noqa: BLE001
            print("!! %-28s %s" % (rel, exc))
            miss.append(rel)
            continue
        with open(dst, "wb") as f:
            f.write(data)
        print("   %-28s %6d bytes" % (rel, len(data)))
        ok += 1

    os.makedirs(os.path.join(OUT, "static"), exist_ok=True)
    with open(os.path.join(OUT, "static", "config.js"), "w", encoding="utf-8") as f:
        f.write(CONFIG_JS % args.signal)
    print("   %-28s (本地生成)" % "static/config.js")

    print("\n完成：%d 个文件；缺失 %d 个" % (ok, len(miss)))
    if miss:
        print("缺失清单：")
        for m in miss:
            print("  -", m)
        print("\n缺失的页面只影响对应功能（本版也没迁移那些功能），不影响叫号/消息/监控/设置。")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
