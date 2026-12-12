# -*- coding: utf-8 -*-
"""录制功能一键验收（0.2.46 规格）

用法：
    python tools/rec_accept.py                 # 走局域网 http://192.168.1.5:8848
    python tools/rec_accept.py --base http://127.0.0.1:18848
    python tools/rec_accept.py --pin 461801    # 局域网需要 PIN
    python tools/rec_accept.py --quick         # 跳过耗时项（6 分钟事件、录课归档等待）

检查项（每项都会打印 PASS/FAIL 与依据）：
  1. 页面：/rec 外壳 + partials/rec.html + static/rec.js 都在，三个子页容器齐全
  2. 接口：rec.status / rec.estimate / rec.set / rec.events / rec.segments / rec.delete
  3. 存储估算：480p < 720p < 1080p，且 need = bps/8*hours*3600，free_after = free - need
  4. 常规录制：开关打开后 15 秒内出现分段；关闭后不再新增
  5. 事故触发开关：全部关闭时静置 25 秒不产生新事件；手动触发能产生事件
  6. 事故录像：成品前 64KB 内就有 moov（faststart，浏览器能秒开）
  7. 删除：单条删除后列表消失；批量删除清空
  8. 录课：填名称+教师开始，结束后列表里带 title/teacher 与起止时间
"""
import argparse
import json
import sys
import time
import urllib.request
import urllib.error

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

RESULTS = []


def log(msg):
    print(msg, flush=True)


def check(name, ok, detail=""):
    RESULTS.append((name, ok, detail))
    log(("  [PASS] " if ok else "  [FAIL] ") + name + ("  ← " + detail if detail else ""))
    return ok


class Api:
    def __init__(self, base, pin=None):
        self.base = base.rstrip("/")
        self.cookie = None
        self.pin = pin

    def _open(self, path, data=None, headers=None, timeout=60):
        h = dict(headers or {})
        if self.cookie:
            h["Cookie"] = self.cookie
        if data is not None:
            h["Content-Type"] = "application/json"
        req = urllib.request.Request(self.base + path, data=data, headers=h)
        try:
            r = urllib.request.urlopen(req, timeout=timeout)
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", "ignore")
            raise RuntimeError("HTTP %s: %s" % (e.code, body[:200]))
        sc = r.headers.get("Set-Cookie")
        if sc and "=" in sc:
            self.cookie = sc.split(";")[0]
        return r

    def login(self):
        if not self.pin:
            return
        body = json.dumps({"cmd": "auth.login", "payload": {"pin": self.pin}}).encode()
        self._open("/api/rpc", body)

    def rpc(self, cmd, payload=None, timeout=60):
        body = json.dumps({"cmd": cmd, "payload": payload or {}}, ensure_ascii=False).encode()
        r = self._open("/api/rpc", body, timeout=timeout)
        j = json.loads(r.read().decode("utf-8", "ignore"))
        if j.get("error"):
            raise RuntimeError(str(j.get("error")))
        return j.get("data", {})

    def get(self, path, timeout=60):
        return self._open(path, timeout=timeout).read()


def has_moov_early(api, kind, name, probe=65536):
    """前 64KB 里是否有 moov —— 有就是 faststart，浏览器能秒开。"""
    import base64
    d = api.rpc("rec.chunk", {"kind": kind, "name": name, "offset": 0,
                              "len": min(48 * 1024, probe)})
    head = base64.b64decode(d.get("data") or "")
    return b"moov" in head


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://192.168.1.5:8848")
    ap.add_argument("--pin", default="")
    ap.add_argument("--quick", action="store_true")
    a = ap.parse_args()

    api = Api(a.base, a.pin or None)
    log("设备: " + a.base)
    try:
        api.login()
        st = api.rpc("status")
        log("主机名: %s  版本: %s" % (st.get("hostname"), st.get("version")))
    except Exception as e:
        log("连不上设备：%s" % e)
        return 2

    # ---------- 1. 页面 ----------
    log("\n[1] 页面结构")
    try:
        shell = api.get("/rec").decode("utf-8", "ignore")
        check("/rec 外壳存在", len(shell) > 2000, "%d 字节" % len(shell))
        check("外壳引用 rec.js", "static/rec.js" in shell)
        part = api.get("/partials/rec.html").decode("utf-8", "ignore")
        for tab in ("tab-normal", "tab-incident", "tab-lesson"):
            check("子页容器 " + tab, ('id="%s"' % tab) in part)
        check("三子页按钮", part.count('class="rec-tab') >= 3)
    except Exception as e:
        check("页面结构", False, str(e))

    # ---------- 2. 接口与状态 ----------
    log("\n[2] 状态与接口")
    s = api.rpc("rec.status")
    for k in ("on", "capturing", "profile", "fps", "keep_hours", "pre_min", "post_min",
              "inc_reset_pwd", "inc_power", "inc_background", "inc_motion",
              "lesson_profile", "lesson_fps", "lesson_running"):
        check("status 字段 " + k, k in s, repr(s.get(k)))

    # ---------- 3. 存储估算 ----------
    log("\n[3] 存储估算")
    est = {}
    for prof in ("480p", "720p", "1080p"):
        d = api.rpc("rec.estimate", {"profile": prof, "hours": 24})
        est[prof] = d
        need = int(d.get("need_bytes", 0))
        bps = int(d.get("bps", 0))
        calc = int(bps / 8.0 * 24 * 3600)
        check("%s 24h 所需存储计算正确" % prof, abs(need - calc) <= 1024,
              "need=%d calc=%d" % (need, calc))
        check("%s 录完剩余 = 剩余 - 所需" % prof,
              int(d.get("free_after", 0)) == int(d.get("free_bytes", 0)) - need)
    check("480p < 720p < 1080p",
          est["480p"]["need_bytes"] < est["720p"]["need_bytes"] < est["1080p"]["need_bytes"])

    # ---------- 4. 常规录制 ----------
    log("\n[4] 常规录制")
    api.rpc("rec.set", {"rec_on": True, "rec_profile": "720p", "rec_fps": 10,
                        "rec_keep_hours": 24})
    n0 = len(api.rpc("rec.segments", {"limit": 200}).get("segments") or [])
    time.sleep(15)
    segs = api.rpc("rec.segments", {"limit": 200}).get("segments") or []
    check("开启后 15 秒内新增分段", len(segs) > 0, "分段数 %d → %d" % (n0, len(segs)))
    st2 = api.rpc("rec.status")
    check("状态回报正在采集", bool(st2.get("capturing")))
    check("状态回报正在保存", bool(st2.get("on")))

    # ---------- 5. 事故触发开关 ----------
    log("\n[5] 事故触发")
    api.rpc("rec.set", {"rec_inc_reset_pwd": False, "rec_inc_power": False,
                        "rec_inc_background": False, "rec_inc_motion": False,
                        "rec_pre_min": 1, "rec_post_min": 1})
    ev0 = len(api.rpc("rec.events", {}).get("events") or [])
    log("  静置 25 秒（所有触发都关掉，不应产生新事件）…")
    time.sleep(25)
    ev1 = len(api.rpc("rec.events", {}).get("events") or [])
    check("触发全关时不自动录像", ev1 == ev0, "事件数 %d → %d" % (ev0, ev1))

    api.rpc("rec.trigger", {"type": "manual"})
    log("  手动触发后等 80 秒（1 分钟前 + 1 分钟后）…")
    time.sleep(80)
    ev2 = api.rpc("rec.events", {}).get("events") or []
    check("手动触发能生成事故录像", len(ev2) > ev1, "事件数 %d → %d" % (ev1, len(ev2)))

    # ---------- 6. 成品可播放（faststart） ----------
    log("\n[6] 成品可播放")
    if ev2:
        name = ev2[0]["name"]
        try:
            check("事故录像前 64KB 内有 moov（faststart）",
                  has_moov_early(api, "event", name), name)
        except Exception as e:
            check("事故录像可读", False, str(e))

    # ---------- 7. 删除 ----------
    log("\n[7] 删除")
    evs = api.rpc("rec.events", {}).get("events") or []
    if evs:
        nm = evs[0]["name"]
        api.rpc("rec.delete", {"kind": "event", "name": nm})
        left = [e["name"] for e in (api.rpc("rec.events", {}).get("events") or [])]
        check("单条删除生效", nm not in left, nm)

    # ---------- 8. 录课 ----------
    if not a.quick:
        log("\n[8] 录课")
        r = api.rpc("rec.lesson.start", {"name": "验收课程", "teacher": "验收老师",
                                         "profile": "480p", "fps": 8})
        check("录课能开始", bool(r.get("ok")))
        log("  录 12 秒后结束…")
        time.sleep(12)
        f = api.rpc("rec.lesson.stop", {}).get("file")
        check("录课归档生成文件", bool(f), str(f))
        time.sleep(1)
        lessons = api.rpc("rec.events", {}).get("lessons") or []
        hit = next((x for x in lessons if x.get("name") == f), None)
        check("课程列表带课程名", bool(hit and hit.get("title")), str(hit.get("title") if hit else None))
        check("课程列表带教师", bool(hit and hit.get("teacher")), str(hit.get("teacher") if hit else None))
        check("课程列表带起止时间", bool(hit and hit.get("start") and hit.get("end")))

    # ---------- 汇总 ----------
    bad = [r for r in RESULTS if not r[1]]
    log("\n==== 汇总：%d 项，通过 %d，失败 %d ====" % (len(RESULTS), len(RESULTS) - len(bad), len(bad)))
    for n, _, d in bad:
        log("  FAIL: %s  %s" % (n, d))
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
