"""信令服务器握手探针（不依赖任何第三方库）。

目的：在没有安卓设备的情况下，用 PC 直接对**线上**的 signal.xhzx.qzz.io 走一遍
安卓 App 里 RtcHost 依赖的那套握手，验证协议契约没理解错：

  1. POST /api/device/claim  → 用设备识别码申领主机名（App 启动时必做）
  2. wss ?role=host&id=..&room=<主机名>&code=<识别码>  → 收到 welcome
  3. wss ?role=viewer&id=.._s&room=<主机名>            → 主机收到 viewer-join
  4. 主机发 offer（带 to）  → 观众收到 offer（带 from）
  5. 观众发 answer（带 to） → 主机收到 answer
  6. POST /api/device/release → 释放主机名

用法：
    python ws_probe.py
"""
from __future__ import annotations

import base64
import json
import os
import socket
import ssl
import struct
import sys
import time
import urllib.request

HOST = "signal.xhzx.qzz.io"
CODE = "PROBE" + str(int(time.time()))[-6:]
HOSTNAME = "cc-probe-" + str(int(time.time()))[-6:]
NAME = "协议探针"


# --------------------------------------------------------------------- REST
def http(method: str, path: str, body: dict | None = None, attempts: int = 4):
    """国内到 Cloudflare 经常十几秒才握手成功、偶尔直接超时，所以重试几次。"""
    url = "https://" + HOST + path
    data = None
    headers = {"User-Agent": "ClassCallerProbe"}
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    last = None
    for i in range(attempts):
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.status, json.loads(r.read().decode() or "{}")
        except urllib.error.HTTPError as e:
            try:
                return e.code, json.loads(e.read().decode() or "{}")
            except Exception:
                return e.code, {}
        except Exception as e:  # noqa: BLE001
            last = e
            print("   （第 %d 次请求失败：%s，重试）" % (i + 1, e))
            time.sleep(2 * (i + 1))
    return 0, {"ok": False, "error": str(last)}


# ---------------------------------------------------------------- WebSocket
class WS:
    def __init__(self, query: str, timeout: float = 90.0):
        self.query = query
        self.timeout = timeout
        self.buf = b""
        # 强制走 IPv4：这台机器到 Cloudflare 的 IPv6 路由很不稳（实测 45s 超时），IPv4 正常
        info = socket.getaddrinfo(HOST, 443, socket.AF_INET, socket.SOCK_STREAM)[0]
        raw = socket.create_connection(info[4], timeout=timeout)
        raw.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        ctx = ssl.create_default_context()
        self.sock = ctx.wrap_socket(raw, server_hostname=HOST)
        key = base64.b64encode(os.urandom(16)).decode()
        req = (
            "GET /ws?%s HTTP/1.1\r\n"
            "Host: %s\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            "Sec-WebSocket-Key: %s\r\n"
            "Sec-WebSocket-Version: 13\r\n"
            "User-Agent: ClassCallerProbe\r\n\r\n" % (query, HOST, key)
        )
        try:
            self.sock.sendall(req.encode())
            head = b""
            while b"\r\n\r\n" not in head:
                chunk = self.sock.recv(4096)
                if not chunk:
                    raise RuntimeError("握手没有响应")
                head += chunk
            head, _, rest = head.partition(b"\r\n\r\n")
            self.buf = rest
            line = head.split(b"\r\n")[0].decode("latin-1")
            if "101" not in line:
                raise RuntimeError("握手失败：%s" % line)
            self.handshake = line
        except Exception:
            # 关键：握手失败必须把自己关掉。否则服务器那边会留下一个
            # 挂着同一个 id 的「僵尸 socket」，后面所有定向转发都会打到它身上。
            try:
                self.sock.close()
            except Exception:
                pass
            raise

    # --- 发送 ---
    def send(self, text: str):
        payload = text.encode()
        header = bytearray([0x81])
        n = len(payload)
        if n < 126:
            header.append(0x80 | n)
        elif n < 65536:
            header.append(0x80 | 126)
            header += struct.pack(">H", n)
        else:
            header.append(0x80 | 127)
            header += struct.pack(">Q", n)
        mask = os.urandom(4)
        header += mask
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        self.sock.sendall(bytes(header) + masked)

    def _read(self, n: int) -> bytes:
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise RuntimeError("连接已关闭")
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    # --- 接收 ---
    def recv(self, timeout: float | None = None):
        self.sock.settimeout(timeout or self.timeout)
        b0, b1 = self._read(2)
        opcode = b0 & 0x0F
        n = b1 & 0x7F
        if n == 126:
            n = struct.unpack(">H", self._read(2))[0]
        elif n == 127:
            n = struct.unpack(">Q", self._read(8))[0]
        payload = self._read(n) if n else b""
        if opcode == 0x8:
            raise RuntimeError("服务端关闭连接")
        if opcode == 0x9:  # ping → 回 pong
            self.sock.sendall(bytes([0x8A, 0x80]) + os.urandom(4))
            return self.recv(timeout)
        return payload.decode("utf-8", "replace")

    def wait_for(self, want: str, timeout: float = 40.0) -> dict | None:
        """等到指定 type 的消息（忽略 pong 等）。"""
        end = time.time() + timeout
        while time.time() < end:
            try:
                msg = json.loads(self.recv(max(1.0, end - time.time())))
            except socket.timeout:
                continue
            except Exception as e:
                print("   recv 异常：", e)
                return None
            print("   <-", json.dumps(msg, ensure_ascii=False)[:160])
            if msg.get("type") == want:
                return msg
        return None

    def close(self):
        try:
            self.sock.sendall(bytes([0x88, 0x80]) + os.urandom(4))
        except Exception:
            pass
        try:
            self.sock.close()
        except Exception:
            pass


def connect_ws(query: str, tries: int = 10) -> "WS":
    """这台机器到 Cloudflare 的 TLS 握手时快时慢（甚至 60s 超时），多试几次。"""
    last = None
    for i in range(tries):
        try:
            return WS(query)
        except Exception as exc:  # noqa: BLE001
            last = exc
            print("   （第 %d 次握手失败：%s，重试）" % (i + 1, exc))
            time.sleep(2 * (i + 1))
    raise RuntimeError("握手始终失败：%s" % last)


# ---------------------------------------------------------------------- 主流程
def main() -> int:
    ok = 0
    bad = 0

    def check(name, cond, extra=""):
        nonlocal ok, bad
        if cond:
            ok += 1
            print("  [通过] %s %s" % (name, extra))
        else:
            bad += 1
            print("  [失败] %s %s" % (name, extra))

    print("目标：wss://%s  识别码=%s  主机名=%s" % (HOST, CODE, HOSTNAME))

    print("\n1) 申领主机名 /api/device/claim")
    st, body = http("POST", "/api/device/claim",
                    {"code": CODE, "hostname": HOSTNAME, "name": NAME})
    print("   HTTP %s %s" % (st, json.dumps(body, ensure_ascii=False)[:200]))
    check("claim 成功", st == 200 and body.get("ok") is True, "hostname=%s" % body.get("hostname"))
    if not (st == 200 and body.get("ok")):
        return 1

    host = None
    viewer = None
    try:
        print("\n2) 主机接入（带 code）")
        host = connect_ws("role=host&id=probe-host&name=classroom&room=%s&code=%s"
                          % (HOSTNAME, CODE))
        w = host.wait_for("welcome", 20)
        check("主机收到 welcome", w is not None and "viewers" in (w or {}),
              str(w.get("viewers") if w else ""))

        print("\n3) 观众接入（同一房间）")
        viewer = connect_ws("role=viewer&id=probe-viewer_s&room=%s&name=%%E6%%89%%8B%%E6%%9C%%BA"
                            % HOSTNAME)
        wv = viewer.wait_for("welcome", 20)
        check("观众收到 welcome 且 host 非空", bool(wv and wv.get("host")),
              "host=%s" % (wv.get("host") if wv else None))
        vj = host.wait_for("viewer-join", 20)
        check("主机收到 viewer-join", bool(vj and vj.get("id")), str(vj.get("id") if vj else ""))

        vid = (vj or {}).get("id") or "probe-viewer_s"

        print("\n4) 主机发 offer（定向到观众）")
        host.send(json.dumps({
            "type": "offer", "to": vid,
            "sdp": {"type": "offer", "sdp": "v=0\r\n(probe)\r\n"}}))
        of = viewer.wait_for("offer", 20)
        check("观众收到 offer 且 from=probe-host",
              bool(of and of.get("from") == "probe-host"), "from=%s" % (of.get("from") if of else None))

        print("\n5) 观众发 answer（定向到主机）")
        viewer.send(json.dumps({
            "type": "answer", "to": "probe-host",
            "sdp": {"type": "answer", "sdp": "v=0\r\n(probe)\r\n"}}))
        an = host.wait_for("answer", 20)
        check("主机收到 answer 且 from 是观众",
              bool(an and an.get("from") == vid), "from=%s" % (an.get("from") if an else None))

        print("\n6) 错误识别码应被拒")
        try:
            bad_ws = WS("role=host&id=probe-bad&name=classroom&room=%s&code=NOTEXIST999"
                        % HOSTNAME)
            e = bad_ws.wait_for("error", 15)
            check("未登记识别码被拒绝", bool(e), str((e or {}).get("message", ""))[:80])
            bad_ws.close()
        except Exception as exc:  # noqa: BLE001
            check("未登记识别码被拒绝", False, "异常：" + str(exc))

    finally:
        if viewer:
            viewer.close()
        if host:
            host.close()
        print("\n7) 释放主机名 /api/device/release")
        st2, b2 = http("POST", "/api/device/release", {"code": CODE, "hostname": HOSTNAME})
        print("   HTTP %s %s" % (st2, json.dumps(b2, ensure_ascii=False)[:120]))
        check("release 成功", st2 == 200 and b2.get("ok") is True)

    print("\n===== 结果：通过 %d 项，失败 %d 项 =====" % (ok, bad))
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
