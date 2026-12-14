# -*- coding: utf-8 -*-
"""0.2.53 录制验收：整分钟分段 + 事故精确时长 + 中文标签 + 按小时分组数据。

用法: python tools/rec_accept2.py <pin> [base_url]
默认 base 为 http://127.0.0.1:18848 （adb forward 过来）。
"""
import base64
import http.cookiejar
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.request

B = sys.argv[2] if len(sys.argv) > 2 else "http://127.0.0.1:18848"
PIN = sys.argv[1] if len(sys.argv) > 1 else "461801"
cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))


def call(path, payload, t=180):
    body = json.dumps(payload, ensure_ascii=False).encode()
    r = urllib.request.Request(B + path, data=body, headers={"Content-Type": "application/json"})
    return json.loads(op.open(r, timeout=t).read().decode("utf-8", "ignore"))


call("/api/auth/login", {"pin": PIN})


def rpc(cmd, p=None):
    return call("/api/rpc", {"cmd": cmd, "payload": p or {}}).get("data", {})


def pull(kind, name, out):
    size = rpc("rec.chunk", {"kind": kind, "name": name, "offset": 0, "len": 1024}).get("size")
    off, parts = 0, []
    while off < size:
        d = rpc("rec.chunk", {"kind": kind, "name": name, "offset": off, "len": 49152})
        raw = base64.b64decode(d.get("data") or "")
        if not raw:
            break
        parts.append(raw)
        off += len(raw)
        if d.get("eof"):
            break
    open(out, "wb").write(b"".join(parts))
    return size


def probe(path):
    r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration",
                        "-show_entries", "stream=codec_type,duration,nb_frames",
                        "-of", "default=noprint_wrappers=1", path],
                       capture_output=True, text=True, encoding="utf-8", errors="ignore")
    out = {"duration": 0.0, "video": 0.0, "audio": 0.0}
    for line in r.stdout.splitlines():
        if line.startswith("duration=") and out["duration"] == 0.0:
            out["duration"] = float(line.split("=")[1])
    return out


def main():
    ok = True
    print("== 1. 配置 ==")
    rpc("rec.set", {"rec_on": True, "rec_profile": "720p", "rec_pre_min": 1, "rec_post_min": 1})
    print("   前 1 分钟 / 后 1 分钟，720P")
    print("== 2. 攒 3 分钟，检查分段是否整分钟 ==")
    time.sleep(200)
    segs = rpc("rec.segments", {"limit": 500}).get("segments") or []
    segs.sort(key=lambda x: x["name"])
    import re as _re
    bad = []
    for s in segs:
        m = _re.search(r"_(\d{6})_(\d{3})", s["name"])
        if not m:
            continue
        ss = int(m.group(1)[4:6])
        if ss > 2:            # 起头秒数应在 0~2 秒内（整分钟）
            bad.append(s["name"])
    print("   分段数 %d，非整分钟起点的 %d 个" % (len(segs), len(bad)))
    if bad:
        print("   ! ", bad[:5])
        ok = False
    print("== 3. 触发事故 ==")
    rpc("rec.trigger", {"type": "manual"})
    # 合并已推迟到"覆盖 to 的整分钟之后再 +3 秒"，所以这里多等一会儿
    time.sleep(155)
    ev = rpc("rec.events").get("events") or []
    if not ev:
        print("   FAIL 没有生成事件")
        return 1
    e = ev[0]
    print("   事件 %s  type=%s label=%s" % (e["name"], e.get("type"), e.get("label")))
    if e.get("label") != "手动保存":
        print("   FAIL 中文标签不对")
        ok = False
    tmp = os.path.join(tempfile.gettempdir(), "rec_accept2.mp4")
    size = pull("event", e["name"], tmp)
    p = probe(tmp)
    print("   成品 %.1f MB  时长 %.1f 秒 (期望 120 秒 ± 5)" % (size / 1048576.0, p["duration"]))
    if abs(p["duration"] - 120) > 5:
        print("   FAIL 时长偏差过大")
        ok = False
    print("== 4. 按小时分组数据 ==")
    hours = {}
    for s in segs:
        hours.setdefault(time.strftime("%Y-%m-%d %H", time.localtime(s["at"] / 1000.0)), 0)
        hours[time.strftime("%Y-%m-%d %H", time.localtime(s["at"] / 1000.0))] += 1
    print("   分组:", hours)
    if not hours:
        ok = False
    print("\n==== %s ====" % ("PASS" if ok else "FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
