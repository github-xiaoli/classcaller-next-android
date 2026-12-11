"""把「遥控端网页」发布到 Cloudflare Pages（classcaller-next → classcaller.xhzx.qzz.io）。

用法：
    python tools/deploy_pages.py

做三件事：
1. 从 APK 里的 assets/web 复制一份，把 config.js 改成 CC_REMOTE=true（浏览器走 P2P）；
2. 跑 tools/patch_web_post.py（组织名称 / 隐藏本机侧设置页 / 措辞统一）；
3. 用 wrangler 发布到 Pages 项目 `classcaller-next`，自定义域名 classcaller.xhzx.qzz.io。

需要的环境变量（或放在桌面已有那两个文件里，本脚本会自动读）：
    CLOUDFLARE_API_TOKEN / CLOUDFLARE_ACCOUNT_ID
"""
from __future__ import annotations

import io
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WEB = os.path.join(ROOT, "app", "src", "main", "assets", "web")
OUT = os.path.join(ROOT, "dist", "web-remote")
PROJECT = "classcaller-next"
DOMAIN = "classcaller.xhzx.qzz.io"

CONFIG_JS = '''/* 由 tools/deploy_pages.py 生成：远端版（浏览器 == 遥控端，命令走 P2P 数据通道） */
window.CC_REMOTE = true;
window.CC_SIGNAL = "wss://signal.xhzx.qzz.io";
'''


def prepare() -> None:
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    shutil.copytree(WEB, OUT)
    with io.open(os.path.join(OUT, "static", "config.js"), "w", encoding="utf-8",
                 newline="") as f:
        f.write(CONFIG_JS)
    subprocess.run([sys.executable, os.path.join(ROOT, "tools", "patch_web_post.py"), OUT],
                   check=True)
    n = sum(len(files) for _d, _s, files in os.walk(OUT))
    print("远端版产物：%s（%d 个文件）" % (OUT, n))
    strip_device_only(OUT)
    copy_version_json(OUT)
    bump_asset_version(OUT)



def strip_device_only(out: str) -> None:
    """录制页只在手机本机（8848）提供，远端 Pages 上不能有它。

    - 删掉 rec.html（远端拿不到设备上的录像文件，点进去必然 404）
    - 顺便把其它页面里指向 /rec 的入口去掉，避免老师点出空页面
    """
    rec = os.path.join(out, "rec.html")
    if os.path.exists(rec):
        os.remove(rec)

    import re
    for name in ("index.html", "settings.html", "monitor.html", "roster.html", "logs.html"):
        f = os.path.join(out, name)
        if not os.path.exists(f):
            continue
        with open(f, encoding="utf-8") as fh:
            s = fh.read()
        new = re.sub(r"\s*<a[^>]*href=\"/rec\"[^>]*>[^<]*</a>", "", s)
        new = re.sub(r"\s*<div[^>]*>\s*<a[^>]*href=\"/rec\"[^>]*>[^<]*</a>\s*</div>", "", new)
        if new != s:
            with open(f, "w", encoding="utf-8", newline="") as fh:
                fh.write(new)


def copy_version_json(out: str) -> None:
    """把仓库根目录里的 version.json / version-beta.json 复制到发布目录。

    这两个文件**进仓库、受版本管理**：发版时随代码一起改、一起 review，
    发布只是复制。设备与网页只读这两个静态文件，
    **完全不调 GitHub API**（未鉴权每小时仅 60 次，网页一多就被限流）。
    """
    for name in ("version.json", "version-beta.json"):
        src = os.path.join(ROOT, name)
        if not os.path.isfile(src):
            print("  ! 缺少", name, "（跳过）")
            continue
        with io.open(src, encoding="utf-8-sig") as f:
            data = f.read()
        with io.open(os.path.join(out, name), "w", encoding="utf-8", newline="") as f:
            f.write(data)
        print("  + 复制", name)




def bump_asset_version(out: str) -> None:
    """把 HTML 里的 ?v=xxx 换成新的版本号，强制浏览器重新下载静态资源。

    Cloudflare Pages 的静态资源会被浏览器缓存，页面里的脚本 URL 如果不变，
    用户改了网页也看不到（一直是旧 JS）。每次发布都换一次版本号最省事。
    """
    import time as _t
    ver = "b" + _t.strftime("%m%d%H%M")
    n = 0
    for name in os.listdir(out):
        if not name.endswith(".html"):
            continue
        fp = os.path.join(out, name)
        s = io.open(fp, encoding="utf-8").read()
        new, k = re.subn(r"(\?v=)[0-9A-Za-z.]+", r"\g<1>" + ver, s)
        if k:
            io.open(fp, "w", encoding="utf-8", newline="").write(new)
            n += k
    print("静态资源版本号 -> %s（改了 %d 处）" % (ver, n))


def deploy() -> None:
    env = dict(os.environ)
    if not env.get("CLOUDFLARE_API_TOKEN"):
        p = os.path.join(os.path.expanduser("~"), "Desktop", "cf_api_token.txt")
        if os.path.isfile(p):
            env["CLOUDFLARE_API_TOKEN"] = io.open(p, "rb").read().decode("utf-8-sig").strip()
    if not env.get("CLOUDFLARE_ACCOUNT_ID"):
        p = os.path.join(os.path.expanduser("~"), "Desktop", "cloudflare密钥.txt")
        if os.path.isfile(p):
            for line in io.open(p, encoding="utf-8-sig"):
                if "账户 ID" in line or "账户ID" in line:
                    env["CLOUDFLARE_ACCOUNT_ID"] = line.split(":")[-1].split("：")[-1].strip()
                    break
    if not env.get("CLOUDFLARE_API_TOKEN") or not env.get("CLOUDFLARE_ACCOUNT_ID"):
        raise SystemExit("缺少 CLOUDFLARE_API_TOKEN / CLOUDFLARE_ACCOUNT_ID")
    cmd = ["npx", "--yes", "wrangler@3.114.0", "pages", "deploy", OUT,
           "--project-name=" + PROJECT, "--branch=main", "--commit-dirty=true"]
    print("发布中：", " ".join(cmd))
    subprocess.run(cmd, check=True, env=env, shell=(os.name == "nt"))
    print("完成。地址：https://%s/" % DOMAIN)


if __name__ == "__main__":
    prepare()
    deploy()
