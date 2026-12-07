"""把生成好的网页再做一遍「安卓版定制」：可重复执行，幂等。

build_web.py 渲染完上游模板后会调用这里的 apply_all()。

做三件事：
1. 个性化里加「组织名称」输入框，并让网页标题跟着它走；
2. **整页删除「内网服务」**（/settings/network）——那是教室本机才有的配置，
   在遥控端露出来全是「—」，纯误导；
3. 顺带把侧边栏里没迁移的入口（文件传输 / 手机远控 / 设备管理）藏掉。
"""
from __future__ import annotations

import io
import os
import re

ORG_FIELD = """    <label class="field">
      <span>组织名称（会显示在网页标题和本机叫号屏上）</span>
      <input id="set-org-name" maxlength="24" placeholder="例如：幸福小学 三年级二班" />
    </label>
"""


def read(path: str) -> str:
    with io.open(path, encoding="utf-8") as f:
        return f.read()


def write(path: str, text: str) -> None:
    with io.open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


# 遥控端先隐藏起来的设置页（页面保留，以后要用再把规则去掉即可）
HIDDEN_TABS = ("network", "control", "update")
HIDDEN_NEW_ONLY = ("files", "remote", "devices")


def hide_pages(out: str) -> None:
    """只**隐藏**入口，不删页面。

    这几页是教室本机侧的（端口/PIN/P2P 开关/软件升级），遥控端用不上；
    但代码留着，将来要恢复，把 local.css 里的规则删掉就行。
    同时把设置页的路由收窄成只有「个性化」，避免直接输网址进去看到空白页。
    """
    # 侧栏隐藏规则写进 local.css（每次都从固定头部重建，避免反复执行越叠越多）
    css = os.path.join(out, "static", "local.css")
    head = ("/* 由 tools/patch_web_post.py 生成：隐藏安卓版用不到的入口 */\n"
            ".app-item[href=\"/files\"],\n"
            ".app-item[href=\"/remote\"],\n"
            ".app-item[href=\"/devices\"] { display: none !important; }\n")
    rules = "".join('.app-item[href=\"/settings/%s\"] { display: none !important; }\n' % tab
                    for tab in HIDDEN_TABS)
    write(css, head + rules)

    # 设置页路由只剩 个性化
    js = os.path.join(out, "static", "settings.js")
    if os.path.isfile(js):
        src = read(js)
        src = src.replace('["personal", "network", "control", "update"]', '["personal"]')
        src = src.replace('if ($("tab-network")) await loadNetwork();', '')
        write(js, src)


def add_org_field(out: str) -> None:
    part = os.path.join(out, "partials", "settings.html")
    if not os.path.isfile(part):
        return
    html = read(part)
    if "set-org-name" in html:
        return
    anchor = '    <textarea id="set-phrase" rows="3"></textarea>'
    if anchor in html:
        write(part, html.replace(anchor, ORG_FIELD + anchor, 1))

    js = os.path.join(out, "static", "settings.js")
    if os.path.isfile(js):
        src = read(js)
        if "set-org-name" not in src:
            src = src.replace('  const PERSONAL = [\n    { id: "set-phrase", key: "phrase" },',
                              '  const PERSONAL = [\n    { id: "set-org-name", key: "org_name" },\n'
                              '    { id: "set-phrase", key: "phrase" },')
            src = src.replace('  function fill() {\n    $("set-phrase").value = cfg.phrase || "";',
                              '''  /* 组织名称：改完立刻反映到网页标题上 */
  function applyOrgName() {
    const name = String(cfg.org_name || "").trim();
    const el = document.getElementById("cc-title");
    if (el) el.textContent = name || "班级叫号器";
    document.title = name ? name + " · 班级叫号器" : "班级叫号器";
    try { localStorage.setItem("cc_org", name); } catch (e) { /* 隐私模式忽略 */ }
  }

  function fill() {
    if ($("set-org-name")) $("set-org-name").value = cfg.org_name || "";
    $("set-phrase").value = cfg.phrase || "";''')
            src = src.replace("    previewPhrase();\n  }\n\n  async function save(",
                              "    previewPhrase();\n    applyOrgName();\n  }\n\n  async function save(")
            src = src.replace("      cfg = d.config;\n      toast(",
                              "      cfg = d.config;\n      applyOrgName();\n      toast(")
            write(js, src)


def patch_router(out: str) -> None:
    """让网页标题/顶栏全局跟随组织名称（切页、刷新都生效）。"""
    r = os.path.join(out, "static", "router.js")
    if not os.path.isfile(r):
        return
    src = read(r)
    if "function applyOrg" in src:
        return
    helper = """
/* ---------------- 组织名称 ---------------- */
function applyOrg() {
  const org = String(localStorage.getItem("cc_org") || "").trim();
  if (!org) return;
  const el = document.getElementById("cc-title");
  if (el) el.textContent = org;
  const page = CC_PAGE_TITLES[ccCurrent] || "";
  document.title = page && page !== org ? org + " · " + page : org;
}

async function refreshOrg() {
  try {
    const st = await CC.api("status");
    const name = String((st && st.org_name) || "").trim();
    localStorage.setItem("cc_org", name);
    applyOrg();
  } catch (e) { /* 没登录就先不管 */ }
}
"""
    src = src.replace("let ccBusy = false;", "let ccBusy = false;\n" + helper, 1)
    src = src.replace("    markActiveNav(target);", "    applyOrg();\n    markActiveNav(target);", 1)
    src = src.replace('  navigate(CC_PAGEDEFS[start] ? start : "index", false);',
                      '  navigate(CC_PAGEDEFS[start] ? start : "index", false);\n  refreshOrg();', 1)
    write(r, src)


def fix_wording(out: str) -> None:
    """措辞统一：把「教室电脑 / 教室手机」都改成「设备」。"""
    pairs = [("教室电脑", "设备"), ("教室手机", "设备"), ("教室本机", "设备本机")]
    for dirpath, _dirs, files in os.walk(out):
        for name in files:
            if not name.endswith((".html", ".js", ".css")):
                continue
            path = os.path.join(dirpath, name)
            text = read(path)
            new = text
            for old, since in pairs:
                new = new.replace(old, since)
            if new != text:
                write(path, new)


def patch_p2p_reauth(out: str) -> None:
    """网页端：遇到 need_login 自动用存着的 PIN 补一次授权再重试。"""
    p = os.path.join(out, "static", "p2p.js")
    if not os.path.isfile(p):
        return
    src = read(p)
    if "rpcOnce" in src:
        return
    src = src.replace("  function rpc(cmd, payload) {\n    return new Promise((resolve, reject) => {",
                      "  function rpcOnce(cmd, payload) {\n    return new Promise((resolve, reject) => {", 1)
    wrapper = (
        "\n  /* 重连后主机侧授权归零 -> 自动补一次 auth.login 再重试 */\n"
        "  async function rpc(cmd, payload) {\n"
        "    try {\n      return await rpcOnce(cmd, payload);\n    } catch (e) {\n"
        "      const pin = S.pin || savedPin();\n"
        "      if (e && e.code === \"need_login\" && pin && cmd !== \"auth.login\") {\n"
        "        try {\n          await rpcOnce(\"auth.login\", { pin: pin });\n"
        "          S.authorized = true;\n          return await rpcOnce(cmd, payload);\n"
        "        } catch (e2) { throw e2; }\n      }\n      throw e;\n    }\n  }\n\n")
    idx = src.index("  function rpcOnce(cmd, payload) {")
    src = src[:idx] + wrapper + src[idx:]
    write(p, src)


def fix_cc_autoreconnect(out: str) -> None:
    """补上缺失的 armAutoReconnect()。

    上游 cc.js 的 ensureP2P() 连上之后会调 armAutoReconnect()，但这个函数
    **从来没定义过** —— 于是连上之后每个 RPC 都抛
    `armAutoReconnect is not defined`，摄像头列表、听教室声音、对讲全部失效，
    浏览器只表现为「点了没反应、没有声音」。这里补一个断线看门狗实现。
    """
    p = os.path.join(out, "static", "cc.js")
    t = read(p)
    if "function armAutoReconnect" in t:
        return
    anchor = "  let promptDismissed = false;"
    impl = """  /* 断线看门狗：连过一次之后，若通道掉了就自动重连。
     上游 cc.js 只调用了这个函数却没定义，导致连上后所有命令都抛异常。 */
  let autoReconnectTimer = null;
  function armAutoReconnect() {
    if (autoReconnectTimer) return;
    autoReconnectTimer = setInterval(function () {
      try {
        if (!window.P2P || P2P.isReady()) return;
        const room = P2P.savedRoom ? P2P.savedRoom() : "";
        const pin = P2P.savedPin ? P2P.savedPin() : "";
        if (!room) return;
        P2P.connect(room, pin, window.__CC_MODE || "screen").catch(function () {});
      } catch (e) { /* 忽略 */ }
    }, 8000);
  }

"""
    if anchor in t:
        t = t.replace(anchor, impl + anchor, 1)
        write(p, t)
        print("  + cc.js: 补上 armAutoReconnect（断线自动重连）")


def add_restart_card(out: str) -> None:
    """在「个性化」页加一块「重启设备」：重启软件 / 重启设备（都要二次确认）。"""
    p = os.path.join(out, "partials", "settings.html")
    try:
        t = read(p)
    except Exception:
        # 远端产物可能把 partials 直接内联进 html，兜底去 settings.html 找
        p = os.path.join(out, "settings.html")
        try:
            t = read(p)
        except Exception:
            return
    if "btn-restart-device" in t:
        return
    card = """    <h2>重启</h2>
    <p class="hint">重启会中断当前的叫号和监控；点了之后还要再确认一次。</p>
    <div class="form-grid">
      <button id="btn-restart-app" class="btn">重启软件（只重启叫号器）</button>
      <button id="btn-restart-device" class="btn">重启设备（整台平板）</button>
    </div>
"""
    anchor = '    <div class="modal-foot" style="padding-left:0"><button id="btn-save-personal"'
    if anchor in t:
        t = t.replace(anchor, card + anchor, 1)
        write(p, t)
        print("  + settings.html: 加「重启」卡片")

    # 事件绑定：挂在 document 上，切页也不会丢
    js = os.path.join(out, "static", "app.js")
    try:
        a = read(js)
    except Exception:
        return
    if "btn-restart-device" in a:
        return
    block = """
/* ---- 重启（重启软件 / 重启设备）---- */
document.addEventListener("click", async (ev) => {
  const t = ev.target;
  if (!t || !t.id) return;
  if (t.id !== "btn-restart-app" && t.id !== "btn-restart-device") return;
  const isDevice = t.id === "btn-restart-device";
  const ask = isDevice
    ? "确定要重启整台设备吗？叫号会中断，重启大约需要一分钟。"
    : "确定要重启叫号软件吗？叫号会中断几秒。";
  if (!confirm(ask)) return;
  if (!confirm("再确认一次：" + ask)) return;
  const cmd = isDevice ? "system.reboot" : "system.restart_app";
  try {
    const r = await CC.api(cmd, {});
    if (r && r.ok === false) { CC.toast(r.error || "重启失败"); return; }
    CC.toast(isDevice ? "设备正在重启…" : "软件正在重启…");
  } catch (e) { CC.toast("重启失败：" + e.message); }
});
"""
    a = a + block
    write(js, a)
    print("  + app.js: 加重启按钮事件")


def fix_monitor_listen_audio(out: str) -> None:
    """修「听教室声音」没声音。

    两个原因叠加：
    1. `srcObject` 只在有**视频轨**时才创建；只点「听声音」时它是 null，音轨无处可挂。
    2. 音轨是**异步到达**的（先 media.set → 手机加轨 → 重新协商 → 远端轨才出现），
       原来只在点击的那一刻挂一次，那时还拿不到轨。
    实测：远端 inbound-rtp audio 确实有数据（bytesReceived 一直在涨），但页面静音。
    """
    p = os.path.join(out, "static", "monitor.js")
    try:
        t = read(p)
    except Exception:
        return
    if "cc-listen-fix-v2" in t:
        return
    i = t.find("  async function listen() {")
    j = t.find("  async function startTalk() {", i if i >= 0 else 0)
    if i < 0 or j < 0:
        return
    new_fn = """  /* cc-listen-fix-v2：只开声音时也要能播出来（音轨异步到达，需要轮询挂载） */
  async function listen() {
    if (!state.remote) { toast("「听声音」要在手机/校外浏览器上用"); return; }
    if (!(await requestMic(true))) return;
    const v = $("cam");
    if (!v.srcObject) attachRemote();
    if (!v.srcObject) v.srcObject = new MediaStream();
    const attach = () => {
      const a = window.P2P ? P2P.audioStream() : null;
      if (!a) return false;
      const tr = a.getAudioTracks();
      if (!tr.length) return false;
      tr.forEach((t) => {
        if (!v.srcObject.getAudioTracks().includes(t)) v.srcObject.addTrack(t);
      });
      v.muted = false;
      v.volume = 1;
      v.play().catch(() => {});
      return true;
    };
    let ok = attach();
    if (!ok) {
      const st = $("talk-status");
      if (st) st.textContent = "正在打开设备麦克风…";
      for (let i = 0; i < 20 && !ok; i++) {
        await new Promise((r) => setTimeout(r, 500));
        ok = attach();
      }
    }
    const st2 = $("talk-status");
    if (st2) {
      st2.textContent = ok
        ? "正在听设备那里的声音"
        : "没拿到声音：检查设备的麦克风权限，或麦克风是否被别的应用占用";
    }
  }

"""
    t = t[:i] + new_fn + t[j:]
    write(p, t)
    print("  + monitor.js: 修「听教室声音」（异步挂载音轨）")



def add_update_card(out: str) -> None:
    """在「个性化」页加「软件更新」卡片 + 网页端更新提示条。"""
    p = os.path.join(out, "partials", "settings.html")
    if not os.path.isfile(p):
        p = os.path.join(out, "settings.html")
    if not os.path.isfile(p):
        return
    t = read(p)
    if "btn-update-check" in t:
        return
    card = """    <h2>软件更新</h2>
    <p class="hint" id="update-state">当前版本：—</p>
    <div class="form-grid">
      <label>更新策略
        <select id="set-update-policy">
          <option value="none">不提示</option>
          <option value="notify">有更新时在网页端提示（推荐）</option>
          <option value="auto">自动下载并安装（需设备所有者权限）</option>
        </select>
      </label>
      <label class="checkbox"><input id="set-beta-channel" type="checkbox" /> 内测开关（允许安装内测版）</label>
    </div>
    <div id="update-bar-wrap" class="hidden" style="margin:8px 0">
      <div style="height:8px;background:#e5e7eb;border-radius:4px;overflow:hidden">
        <div id="update-bar" style="height:100%;width:0%;background:#1f6feb;transition:width .2s"></div>
      </div>
    </div>
    <div class="form-grid">
      <button id="btn-update-check" class="btn">检查更新</button>
      <button id="btn-update-beta" class="btn hidden">检查最新内测版</button>
      <button id="btn-update-install" class="btn hidden">安装已下载的更新包</button>
    </div>
    <div class="form-grid">
      <label>用本地 APK 更新
        <input id="update-apk" type="file" accept=".apk" class="inline" />
      </label>
      <button id="btn-update-upload" class="btn">上传并安装</button>
    </div>
    <p class="hint">没有设备所有者权限时会自动打开系统安装界面，需要你手动点「安装」。</p>
"""
    anchor = '    <div class="modal-foot" style="padding-left:0"><button id="btn-save-personal"'
    if anchor in t:
        t = t.replace(anchor, card + anchor, 1)
        write(p, t)
        print("  + settings.html: 加「软件更新」卡片")

    js = os.path.join(out, "static", "app.js")
    if not os.path.isfile(js):
        return
    a = read(js)
    if "btn-update-check" in a:
        return
    block = """
/* ---- 软件更新 ---- */
(() => {
  const api = (cmd, p) => CC.api(cmd, p || {});
  const state = (m) => { const el = document.getElementById("update-state"); if (el) el.textContent = m; };
  let pendingUrl = "";

  async function loadInfo() {
    try {
      const r = await api("update.info");
      state("当前版本：" + (r.version || "?")
        + (r.beta ? " · 内测通道已开启" : "")
        + (r.downloaded ? " · 已下载好更新包" : ""));
      const sel = document.getElementById("set-update-policy");
      if (sel && r.policy) sel.value = r.policy;
      const beta = document.getElementById("set-beta-channel");
      if (beta) beta.checked = !!r.beta;
      const bb = document.getElementById("btn-update-beta");
      if (bb) bb.classList.toggle("hidden", !r.beta);
      const bi = document.getElementById("btn-update-install");
      if (bi) bi.classList.toggle("hidden", !r.downloaded);
    } catch (e) { /* 忽略 */ }
  }

  async function doCheck(beta) {
    state(beta ? "正在检查最新内测版…" : "正在检查更新…");
    try {
      const r = await api("update.check", { beta: !!beta, force: true });
      if (!r.ok) { state("检查失败：" + (r.error || "")); return; }
      if (!r.has_update) { state("已是最新版本（" + r.current + "）"); return; }
      state("发现新版本 " + r.latest + "，正在下载…");
      const stop = pollProgress();
      const d = await api("update.download", { url: r.url, sha256: r.sha256 || "" });
      stop();
      if (!d.ok) { state("下载失败：" + (d.error || "")); return; }
      // 下载完就停住：装不装由你点
      state("已下载 " + Math.round((d.size || 0) / 1024) + " KB，点「安装已下载的更新包」才会安装");
      const bi = document.getElementById("btn-update-install");
      if (bi) bi.classList.remove("hidden");
      pendingUrl = r.url;
    } catch (e) { state("检查失败：" + e.message); }
  }

  /** 轮询下载/安装进度，返回停止函数。 */
  function pollProgress() {
    const wrap = document.getElementById("update-bar-wrap");
    const bar = document.getElementById("update-bar");
    let alive = true;
    if (wrap) wrap.classList.remove("hidden");
    if (bar) bar.style.width = "0%";
    (async () => {
      while (alive) {
        try {
          const p = await api("update.progress");
          if (p.state === "downloading") {
            if (bar) bar.style.width = (p.percent || 0) + "%";
            state("正在下载 " + (p.percent || 0) + "%（"
              + (p.done / 1048576).toFixed(1)
              + (p.total ? " / " + (p.total / 1048576).toFixed(1) : "") + " MB）");
          } else if (p.state === "installing" || p.state === "install_submitted") {
            if (bar) bar.style.width = "100%";
            state("正在安装…完成后设备会自动重启");
          }
        } catch (e) { /* 忽略 */ }
        await new Promise((r2) => setTimeout(r2, 400));
      }
      if (wrap) wrap.classList.add("hidden");
    })();
    return () => { alive = false; };
  }

  async function doInstall() {
    state("正在安装…");
    try {
      const r = await api("update.install");
      if (r.ok && r.silent) state("已提交静默安装，设备会自动重启");
      else if (r.ok && r.manual) state(r.detail || "已打开系统安装界面，请手动点安装");
      else state("安装失败：" + (r.error || ""));
    } catch (e) { state("安装失败：" + e.message); }
  }

  async function uploadApk() {
    const inp = document.getElementById("update-apk");
    if (!inp || !inp.files || !inp.files.length) { state("请先选择 APK 文件"); return; }
    state("正在上传…");
    const fd = new FormData();
    fd.append("file", inp.files[0]);
    try {
      const r = await fetch("/api/update/upload", { method: "POST", body: fd, credentials: "include" });
      const j = await r.json();
      if (!j.ok) { state("上传失败：" + (j.error || "")); return; }
      state("上传完成（" + Math.round((j.size || 0) / 1024) + " KB），正在安装…");
      await doInstall();
    } catch (e) { state("上传失败：" + e.message); }
  }

  document.addEventListener("click", (ev) => {
    const t = ev.target;
    if (!t || !t.id) return;
    if (t.id === "btn-update-check") doCheck(false);
    else if (t.id === "btn-update-beta") doCheck(true);
    else if (t.id === "btn-update-install") doInstall();
    else if (t.id === "btn-update-upload") uploadApk();
  });

  // 网页端提示：策略不是「不提示」时，进页面就检查一次，有更新就挂个提示条
  document.addEventListener("DOMContentLoaded", async () => {
    loadInfo();
    try {
      const info = await api("update.info");
      if (info.policy === "none") return;
      const r = await api("update.check", { beta: !!info.beta });
      if (!r.has_update) return;
      const bar = document.createElement("div");
      bar.id = "cc-update-bar";
      bar.style.cssText = "position:fixed;left:0;right:0;bottom:0;z-index:9999;background:#1f6feb;"
        + "color:#fff;padding:10px 16px;font-size:13px;display:flex;gap:12px;align-items:center;"
        + "justify-content:center;box-shadow:0 -2px 8px rgba(0,0,0,.2)";
      bar.innerHTML = '<span>发现新版本 ' + (r.latest || "") + '（当前 ' + (r.current || "")
        + '）</span><button class="btn primary" style="padding:4px 12px">立即更新</button>'
        + '<button class="btn" style="padding:4px 12px">忽略</button>';
      const btns = bar.querySelectorAll("button");
      btns[0].onclick = async () => {
        bar.remove();
        state("正在下载新版本…");
        const stop = pollProgress();
        const d = await api("update.download", { url: r.url, sha256: r.sha256 || "" });
        stop();
        if (!d.ok) { state("下载失败：" + (d.error || "")); return; }
        // 不自动安装：给一个明确的按钮让人点
        const bi = document.getElementById("btn-update-install");
        if (bi) bi.classList.remove("hidden");
        state("下载完成，点「安装已下载的更新包」才会安装");
      };
      btns[1].onclick = () => bar.remove();
      document.body.appendChild(bar);
    } catch (e) { /* 忽略 */ }
  });
})();
"""
    write(js, a + block)
    print("  + app.js: 加软件更新逻辑与提示条")


def apply_all(out: str) -> None:
    add_org_field(out)
    hide_pages(out)
    patch_router(out)
    fix_wording(out)
    patch_p2p_reauth(out)
    fix_cc_autoreconnect(out)
    add_restart_card(out)
    fix_monitor_listen_audio(out)
    add_update_card(out)
    print("post-patch:", os.path.basename(out), "（组织名称 / 删除内网服务页）")


if __name__ == "__main__":
    import sys

    target = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
        "app", "src", "main", "assets", "web")
    apply_all(target)
