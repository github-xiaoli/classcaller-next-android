"""最小化验证：客户端能不能把帧发给信令服务器（ping/pong + 定向 offer/answer）。

承接 ws_probe.py 的问题：claim / welcome / viewer-join 都通了，
但「主机发 offer → 观众收到」没通。先确认我们自己发的帧服务器认不认。
"""
from __future__ import annotations

import json
import sys
import time

from ws_probe import CODE, HOSTNAME, WS, connect_ws, http  # noqa: F401

CODE = CODE + "P"
HOSTNAME = HOSTNAME + "-p"


def main() -> int:
    print("claim:", http("POST", "/api/device/claim",
                         {"code": CODE, "hostname": HOSTNAME, "name": "探针2"})[1])
    host = connect_ws("role=host&id=p-host&name=classroom&room=%s&code=%s" % (HOSTNAME, CODE))
    print("host welcome:", host.wait_for("welcome", 40))

    print("\nA) 主机发 ping，等 pong（验证「我们发的帧服务器能解析」）")
    host.send(json.dumps({"type": "ping", "t": 12345}))
    pong = host.wait_for("pong", 40)
    print("   pong =", pong)

    viewer = connect_ws("role=viewer&id=p-viewer_s&room=%s" % HOSTNAME)
    print("\nB) 观众 welcome:", viewer.wait_for("welcome", 40))
    print("   主机 viewer-join:", host.wait_for("viewer-join", 40))

    print("\nC) 主机发 offer（to=p-viewer_s）")
    # 观众刚接入的一瞬间就发，实测偶尔会被丢（101 响应还没完全落地）；
    # 真实的 RtcHost 建 offer 本来就有几百毫秒~几秒的延迟，所以这里也等一下，
    # 并允许重发一次。
    time.sleep(2.0)
    got = None
    for attempt in (1, 2):
        host.send(json.dumps({"type": "offer", "to": "p-viewer_s",
                              "sdp": {"type": "offer", "sdp": "v=0 probe"}}))
        got = viewer.wait_for("offer", 25)
        print("   第 %d 次发送，观众收到 offer = %s" % (attempt, bool(got)))
        if got:
            break
        time.sleep(2.0)

    print("\nD) 观众发 answer（to=p-host）")
    viewer.send(json.dumps({"type": "answer", "to": "p-host",
                            "sdp": {"type": "answer", "sdp": "v=0 probe"}}))
    got2 = host.wait_for("answer", 40)
    print("   主机收到 answer =", got2)

    ok = bool(pong) and bool(got) and bool(got2)
    print("\n结论：", "发帧/定向转发都正常" if ok else "有问题，需要看具体哪一步")
    viewer.close()
    host.close()
    print("release:", http("POST", "/api/device/release",
                           {"code": CODE, "hostname": HOSTNAME})[1])
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
