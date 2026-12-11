# -*- coding: utf-8 -*-
"""
录制功能自测脚本：装包 → 授权 → 开录制 → 等分段 → 触发事件 → 等合并 → 下载成品校验。

用法：
    python tools/rec_selftest.py                     # 自动找唯一设备
    python tools/rec_selftest.py --apk D:\\x.apk     # 指定安装包
    python tools/rec_selftest.py --serial emulator-5554

设计要点：
* 用 `adb forward tcp:18848 tcp:8848` 把手机（或模拟器）的局域网端口映射到本机，
  请求来自 127.0.0.1，属于"本地访问"，不需要登录 PIN。
* 为了跑得快，测试期间把 pre_sec 调到 20 秒、post_sec 调到 10 秒，跑完再恢复。
"""
import argparse
import json
import os
import subprocess
import sys
import time
import urllib.parse
import urllib.request

ADB = r"C:\AndroidToolchain\sdk\platform-tools\adb.exe"
PKG = "com.xiaoli.xhzx.classcaller"
LOCAL_PORT = 18848
BASE = "http://127.0.0.1:%d" % LOCAL_PORT
PERMS = [
    "android.permission.CAMERA",
    "android.permission.RECORD_AUDIO",
    "android.permission.WRITE_EXTERNAL_STORAGE",
    "android.permission.READ_EXTERNAL_STORAGE",
]


def sh(args, serial=None, check=False, timeout=120):
    cmd = [ADB]
    if serial:
        cmd += ["-s", serial]
    cmd += args
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if check and p.returncode != 0:
        raise RuntimeError("adb %s 失败：%s %s" % (" ".join(args), p.stdout, p.stderr))
    return (p.stdout or "").strip()


def pick_serial(explicit=None):
    if explicit:
        return explicit
    out = sh(["devices"])
    serials = [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]
    if not serials:
        raise SystemExit("没有检测到设备（adb devices 为空）")
    if len(serials) > 1:
        print("检测到多台设备，使用第一台：", serials[0])
    return serials[0]


def rpc(cmd, payload=None, timeout=60):
    body = json.dumps({"cmd": cmd, "payload": payload or {}}, ensure_ascii=False).encode()
    req = urllib.request.Request(BASE + "/api/rpc", data=body,
                                 headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        raw = r.read().decode("utf-8") or "{}"
    j = json.loads(raw)
    if isinstance(j, dict) and j.get("error"):
        raise RuntimeError("%s -> %s" % (cmd, j["error"]))
    return j.get("data", j) if isinstance(j, dict) else j


def http_get(path, timeout=120):
    with urllib.request.urlopen(BASE + path, timeout=timeout) as r:
        return r.read()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", default=r"D:\cc-build\classcaller-next-android\app\build\outputs\apk\release\app-release.apk")
    ap.add_argument("--serial", default=None)
    ap.add_argument("--skip-install", action="store_true")
    ap.add_argument("--synthetic", action="store_true",
                    help="用合成帧代替摄像头（没有摄像头的模拟器用这个）")
    args = ap.parse_args()

    serial = pick_serial(args.serial)
    print("设备:", serial)
    print("型号:", sh(["shell", "getprop", "ro.product.model"], serial))
    print("Android:", sh(["shell", "getprop", "ro.build.version.release"], serial),
          "API", sh(["shell", "getprop", "ro.build.version.sdk"], serial))

    if not args.skip_install:
        if not os.path.exists(args.apk):
            raise SystemExit("找不到 APK：" + args.apk)
        print("安装:", args.apk)
        print(sh(["install", "-r", args.apk], serial, timeout=300))

    for p in PERMS:
        sh(["shell", "pm", "grant", PKG, p], serial)

    print(sh(["shell", "am", "start", "-n", PKG + "/.ui.MainActivity"], serial))
    time.sleep(6)

    print("端口映射…")
    sh(["forward", "tcp:%d" % LOCAL_PORT, "tcp:8848"], serial)
    time.sleep(1)

    ok = True

    def check(name, cond, extra=""):
        nonlocal ok
        print(("  PASS  " if cond else "  FAIL  ") + name + ("   " + str(extra) if extra else ""))
        if not cond:
            ok = False

    try:
        st = rpc("rec.status")
        print("初始状态:", json.dumps({k: st.get(k) for k in
              ("on", "width", "height", "fps", "bps", "segs", "events", "free_bytes")},
              ensure_ascii=False))
        check("rec.status 可访问", isinstance(st, dict))

        # 为了测试快：窗口 20s / 事后 10s
        rpc("rec.set", {"rec_on": True, "rec_pre_sec": 20, "rec_post_sec": 10,
                        "rec_seg_sec": 5, "rec_fps": 10, "rec_bps": 1200000})
        print("已开启录制（测试参数 pre=20s post=10s）")
        if args.synthetic:
            r = rpc("rec.test.synthetic", {"on": True, "w": 640, "h": 480})
            print("合成帧源:", r)
        print("等摄像头出画面 12 秒…")
        time.sleep(12)
        st = rpc("rec.status")
        print("录制中:", json.dumps({k: st.get(k) for k in
              ("width", "height", "segs", "frames", "last_error")}, ensure_ascii=False))
        check("编码器已出分辨率", int(st.get("width") or 0) > 0,
              "%sx%s" % (st.get("width"), st.get("height")))
        check("已产生分段", int(st.get("segs") or 0) > 0, st.get("segs"))

        seg = rpc("rec.segments", {"limit": 10})
        segs = seg.get("segments") or []
        check("分段列表非空", len(segs) > 0, len(segs))
        if segs:
            data = http_get("/rec/ring/" + urllib.parse.quote(segs[0]["name"]))
            check("分段可下载", len(data) > 1000, "%d 字节" % len(data))

        print("触发一次事件，等待事后窗口…")
        rpc("rec.trigger", {"type": "manual"})
        time.sleep(16)

        ev = rpc("rec.events")
        events = ev.get("events") or []
        check("事件成品已生成", len(events) > 0, len(events))
        if events:
            name = events[0]["name"]
            body = http_get("/rec/event/" + urllib.parse.quote(name))
            out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "selftest_event.mp4")
            out = os.path.abspath(out)
            with open(out, "wb") as f:
                f.write(body)
            print("  已保存样本:", out, len(body), "字节")
            check("事件成品可下载且非空", len(body) > 20000, "%d 字节" % len(body))

        logs = rpc("logs.list", {"limit": 200})
        kinds = [l for l in (logs.get("logs") or [])
                 if str(l.get("kind", "")).startswith("rec.")]
        print("录制日志（最近 8 条）:")
        for l in kinds[-8:]:
            print("   ", l.get("kind"), str(l.get("detail"))[:90])

    finally:
        try:
            if args.synthetic:
                rpc("rec.test.synthetic", {"on": False})
        except Exception:
            pass
        try:
            rpc("rec.set", {"rec_pre_sec": 180, "rec_post_sec": 180})
        except Exception:
            pass
        try:
            sh(["forward", "--remove", "tcp:%d" % LOCAL_PORT], serial)
        except Exception:
            pass

    print("\n结果:", "全部通过 ✅" if ok else "有失败项 ❌")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
