# -*- coding: utf-8 -*-
"""0.2.53 界面验收：
1) 网页 /rec 是否含「按时间调取」输入、按小时分组标题、事故中文类型；
2) 安卓界面：常规录制页有「按时间调取」，事故列表带【类型】。

用法: python tools/ui_accept.py <pin> [base] [serial]
"""
import json
import re
import subprocess
import sys
import time
import urllib.request
import http.cookiejar

PIN = sys.argv[1] if len(sys.argv) > 1 else "461801"
BASE = sys.argv[2] if len(sys.argv) > 2 else "http://192.168.1.8:8848"
SERIAL = sys.argv[3] if len(sys.argv) > 3 else ""
ADB = r"C:\AndroidToolchain\sdk\platform-tools\adb.exe"


def adb(*args):
    cmd = [ADB] + (["-s", SERIAL] if SERIAL else []) + list(args)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="ignore").stdout


def dump():
    adb("shell", "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1")
    return adb("shell", "cat /data/local/tmp/ui.xml")


def tap_text(txt, tries=1):
    for _ in range(tries):
        x = dump()
        m = re.search(r'text="' + re.escape(txt) + r'[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
        if m:
            cx = (int(m.group(1)) + int(m.group(3))) // 2
            cy = (int(m.group(2)) + int(m.group(4))) // 2
            adb("shell", "input tap %d %d" % (cx, cy))
            return True
        time.sleep(1)
    return False


def main():
    ok = True
    print("== 网页 ==")
    try:
        html = urllib.request.urlopen(BASE + "/rec", timeout=15).read().decode("utf-8", "ignore")
        for token in ("rec-jump-time", "按时间调取"):
            hit = token in html
            print("   /rec 含 %-14s %s" % (token, "OK" if hit else "缺失"))
            ok = ok and hit
        js = urllib.request.urlopen(BASE + "/static/rec.js", timeout=20).read().decode("utf-8", "ignore")
        for token in ("rec-jump-btn", "rec-hour", "fmtClock", "【"):
            hit = token in js
            print("   rec.js 含 %-14s %s" % (token, "OK" if hit else "缺失"))
            ok = ok and hit
    except Exception as e:
        print("   网页检查失败:", e)
        ok = False

    print("== 安卓界面 ==")
    if not adb("devices").strip().splitlines()[1:]:
        print("   没有 adb 设备，跳过")
        return 0 if ok else 1
    adb("shell", "am force-stop com.xiaoli.xhzx.classcaller")
    adb("shell", "am start -n com.xiaoli.xhzx.classcaller/.ui.MainActivity")
    time.sleep(6)
    if not tap_text("设置", 3):
        print("   找不到「设置」按钮")
        ok = False
    time.sleep(3)
    x = dump()
    if "需要密码" in x:
        tap_text("重置密码")
        time.sleep(3)
    tap_text("录制", 2)
    time.sleep(3)
    x = dump()
    for token in ("按时间调取", "最近录像"):
        hit = token in x
        print("   常规录制页含 %-10s %s" % (token, "OK" if hit else "缺失"))
        ok = ok and hit
    tap_text("事故录制")
    time.sleep(2)
    x = dump()
    has_label = ("【" in x)
    print("   事故列表带【类型】标签: %s" % ("OK" if has_label else "缺失"))
    adb("shell", "screencap -p /data/local/tmp/ui1.png")
    adb("pull", "/data/local/tmp/ui1.png", r"C:\Users\李语晨\Desktop\叫号器安卓版\ui_check.png")
    print("   截图: C:\\Users\\李语晨\\Desktop\\叫号器安卓版\\ui_check.png")
    print("\n==== %s ====" % ("PASS" if ok else "FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
