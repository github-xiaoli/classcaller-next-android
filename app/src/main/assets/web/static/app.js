/* 叫号主界面 */
(() => {
  const { $, api, toast, esc } = CC;
  let ccStatusTimer = null;
  const state = { roster: [], calls: [], selected: { number: "", name: "" }, teacher: "", digits: "" };
  let docKeysBound = false;   // document 上的键盘监听只挂一次

  /* ---------------------------------------------------------------- 状态条 */
  /** 元素可能已被界面移除，安全赋值，避免整页报错 */
  function setText(id, v) {
    const el = $(id);
    if (el) el.textContent = v;
  }

  async function loadStatus() {
    try {
      const s = await api("status");
      setText("call-count", s.call_count);
      setText("today-count", s.today_count);
      setText("roster-count", s.roster_count);
      const dot = $("status-dot");
      if (dot) dot.className = "dot " + (s.lan_ips && s.lan_ips.length ? "ok" : "err");
      // 老师名称只认「本浏览器保存的」：绝不从叫号器读。
      // 否则别的老师打开网页会带上上一位老师设的名字，语音就会叫错人。
      const savedTeacher = localStorage.getItem("cc_teacher");
      state.teacher = savedTeacher === null ? "" : savedTeacher;
      const teacherInput = $("teacher-name");
      if (teacherInput && document.activeElement !== teacherInput) {
        teacherInput.value = state.teacher || "";
      }
      const chip = $("chip-name");
      // 和原版界面保持一致：本机就写「PIN」，校外写着「已连接」
      if (chip) chip.textContent = CC.state.remote ? "已连接" : "PIN";
      if (chip) chip.title = s.hostname ? "主机名 " + s.hostname : "内网服务与 PIN";
    } catch (e) {
      $("status-dot").className = "dot err";
    }
  }

  /* ------------------------------------------------------------------ 名条 */
  async function loadRoster() {
    try {
      const d = await api("roster.list");
      state.roster = d.roster || [];
    } catch (e) { state.roster = []; }
    $("roster-count").textContent = state.roster.length;
    renderRoster();
  }

  function renderRoster() {
    const kw = ($("search").value || "").trim().toLowerCase();
    const ul = $("student-list");
    ul.innerHTML = "";
    const hit = state.roster.filter((s) => !kw
      || String(s.number).toLowerCase().includes(kw)
      || String(s.name).toLowerCase().includes(kw));
    $("list-empty").classList.toggle("hidden", hit.length > 0);
    $("list-empty").textContent = state.roster.length
      ? "没有匹配的学生" : "暂无学生，请到「名条管理」导入 CSV 或手动添加";
    const frag = document.createDocumentFragment();
    hit.forEach((s) => {
      const li = document.createElement("li");
      li.className = "student-row";
      li.innerHTML = '<span class="num">' + esc(s.number) + '</span><span class="nm">' + esc(s.name) + '</span>';
      li.addEventListener("click", () => select(s.number, s.name));
      frag.appendChild(li);
    });
    ul.appendChild(frag);
  }

  /** 清空「这次输入」：大输入框、当前叫号、已选姓名一起归零 */
  function resetDraft() {
    state.digits = "";
    state.selected = { number: "", name: "" };
    const disp = $("num-display");
    if (disp) disp.textContent = "";
    const selN = $("sel-number");
    if (selN) selN.textContent = "—";
    const selM = $("sel-name");
    if (selM) selM.textContent = "—";
  }

  function select(number, name) {
    state.selected = { number: number, name: name };
    state.digits = String(number);
    $("num-display").textContent = state.digits;
    $("sel-number").textContent = number || "—";
    $("sel-name").textContent = name || "—";
  }

  function updateSelectedDisplay() {
    $("num-display").textContent = state.digits;
    const hit = state.roster.find((s) => String(s.number) === String(state.digits));
    state.selected = { number: state.digits, name: hit ? hit.name : "" };
    $("sel-number").textContent = state.digits || "—";
    $("sel-name").textContent = (hit && hit.name) || (state.digits ? "（名条里没有这个学号）" : "—");
  }

  function pressKey(k) {
    if (k === "clear") state.digits = "";
    else if (k === "back") state.digits = state.digits.slice(0, -1);
    else if (state.digits.length < 12) state.digits += k;
    updateSelectedDisplay();
  }

  /* ------------------------------------------------------------------ 叫号 */
  async function doCall(force) {
    const number = state.digits.trim();
    if (!number) { toast("请输入或选择学号"); return; }
    const btn = $("btn-call");
    btn.disabled = true;
    try {
      const d = await api("call", {
        number: number,
        name: state.selected.name || "",
        note: $("note").value.trim(),
        teacher: state.teacher,
        force: !!force,
      });
      const banner = $("call-banner");
      banner.textContent = d.phrase;
      banner.classList.remove("flash");
      void banner.offsetWidth;
      banner.classList.add("flash");
      // 这两个计数已从界面移除，元素可能不存在，安全赋值
      setText("call-count", d.call_count);
      setText("today-count", d.today_count);
      toast("已叫号：" + d.name);
      // 叫完一位就把「这次输入」整组清掉：学号 + 备注 + 当前叫号显示，
      // 否则下一位会把上一位的备注一起带出去。
      resetDraft();
      // 注意：备注（note）**不自动清空** —— 老师常常连续用同一个备注（例如「到办公室」），
      // 每次叫号都清掉反而要重打。学号清空就够了。
      loadCalls();
    } catch (e) {
      if (e.code === "duplicate" && !force) {
        if (confirm(e.message + "\n\n点“确定”继续叫号，点“取消”返回。")) {
          return doCall(true);
        }
      } else {
        toast(e.message);
      }
    } finally {
      btn.disabled = false;
    }
  }

  let lastMsgText = "";

  async function sendMessage() {
    const box = $("msg-text");
    const btn = $("btn-send-msg");
    const text = (box.value || "").trim();
    if (!text) { toast("请输入消息内容"); return; }
    // 连续两次发一样的内容，多半是误点或忘了改——给个确认，避免重复播报
    if (text === lastMsgText) {
      if (!confirm("这次的内容和上次发送的完全一样：\n\n" + text + "\n\n还要再发一次吗？")) {
        return;
      }
    }
    // 发送后**不清空**输入框：老师经常把同一条消息重复发几次（或改一两个字再发），
    // 清掉反而要重打。重复发送相同内容时会先弹确认（见上面 lastMsgText 判断）。
    if (btn) btn.disabled = true;
    try {
      await api("message.send", { text: text, teacher: state.teacher });
      lastMsgText = text;
      toast("消息已发送，叫号器将语音读出");
    } catch (e) {
      toast("发送失败：" + e.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  /* ------------------------------------------------------------------ 记录 */
  async function loadCalls() {
    try {
      const d = await api("calls.list", { limit: 200 });
      state.calls = d.calls || [];
      $("call-total").textContent = d.total || 0;
    } catch (e) { state.calls = []; }
    renderCalls();
  }

  function renderCalls() {
    const ul = $("call-list");
    ul.innerHTML = "";
    $("call-list-empty").classList.toggle("hidden", state.calls.length > 0);
    const frag = document.createDocumentFragment();
    state.calls.forEach((c) => {
      const li = document.createElement("li");
      li.className = "call-row";
      const tail = [c.name, c.note, c.teacher].filter(Boolean).map(esc).join(" · ");
      li.innerHTML =
        '<span class="ct">' + esc((c.ts || "").slice(11, 16)) + "</span>" +
        '<span class="cn">' + esc(c.number) + "</span>" +
        '<span class="cp">' + tail + "</span>";
      frag.appendChild(li);
    });
    ul.appendChild(frag);
  }

  /* ------------------------------------------------------------ 老师 / 全屏 */
  async function saveTeacher() {
    const name = ($("teacher-name").value || "").trim();
    state.teacher = name;
    // 关键：先存浏览器本地，保证「切换连接的机器也不会丢」。
    // 以前这一步写在 api() 之后，只要设备没连上就整个保存失败，名字根本没存下来。
    try { localStorage.setItem("cc_teacher", name); } catch (e) { /* 隐私模式忽略 */ }
    try {
      await api("settings.set", { teacher: name });
      toast("老师名称已保存：" + (name || "（空）"));
      loadStatus();
    } catch (e) {
      // 设备没连上也照样把名字留在本浏览器里
      toast("已保存在本机浏览器：" + (name || "（空）"));
    }
  }

  function toggleFullscreen() {
    if (document.body.classList.contains("fs")) {
      document.body.classList.remove("fs");
      if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    } else {
      document.body.classList.add("fs");
      document.documentElement.requestFullscreen().catch(() => {});
    }
  }

  /* -------------------------------------------------------------------- 绑定 */
  function bind() {
    $("numpad").addEventListener("click", (e) => {
      const btn = e.target.closest("button[data-k]");
      if (btn) pressKey(btn.dataset.k);
    });
    $("btn-call").addEventListener("click", () => doCall(false));
    $("search").addEventListener("input", renderRoster);
    $("btn-refresh-calls").addEventListener("click", loadCalls);
    $("btn-clear-calls").addEventListener("click", async () => {
      if (!confirm("确定清空全部叫号记录吗？")) return;
      try {
        await api("calls.clear");
        await loadCalls();
        loadStatus();
        toast("叫号记录已清空");
      } catch (e) { toast("清空失败：" + e.message); }
    });
    $("btn-send-msg").addEventListener("click", sendMessage);
    $("msg-text").addEventListener("keydown", (e) => {
      if (e.key === "Enter") { e.preventDefault(); sendMessage(); }
    });
    $("btn-save-teacher").addEventListener("click", saveTeacher);
    $("teacher-name").addEventListener("change", saveTeacher);
    $("btn-fullscreen").addEventListener("click", toggleFullscreen);
    // 键盘输入：0-9 直接录入学号，退格删除，Esc/Delete 清空，回车叫号。
    // 注意：bind() 每次进页面都会跑一遍，所以 document 上的监听只挂一次（docKeysBound），
    // 否则按一个数字会被追加好几次。
    if (!docKeysBound) {
      docKeysBound = true;
      document.addEventListener("keydown", (e) => {
        const el = document.activeElement;
        const tag = (el && el.tagName) || "";
        const inField = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || (el && el.isContentEditable);
        if (inField) {
          // 在输入框里打字时只接管 F11，其它交给输入框自己
          if (e.key === "F11") { e.preventDefault(); toggleFullscreen(); }
          return;
        }
        if (e.ctrlKey || e.altKey || e.metaKey) return;   // 别抢 Ctrl+C 之类的快捷键
        if (/^[0-9]$/.test(e.key)) { pressKey(e.key); e.preventDefault(); return; }
        if (e.key === "Backspace") { pressKey("back"); e.preventDefault(); return; }
        if (e.key === "Delete" || e.key === "Escape") { pressKey("clear"); e.preventDefault(); return; }
        if (e.key === "Enter" || e.key === "NumpadEnter") { doCall(false); e.preventDefault(); return; }
        if (e.key === "F11") { e.preventDefault(); toggleFullscreen(); }
      });
    }
    document.querySelectorAll(".numpad button").forEach((b) => b.setAttribute("type", "button"));
  }

  async function init() {
    bind();
    const cached = localStorage.getItem("cc_teacher");
    if (cached) { state.teacher = cached; $("teacher-name").value = cached; }
    await CC.session();
    await loadStatus();
    if (!$("teacher-name").value) $("teacher-name").value = state.teacher || "";
    await loadRoster();
    await loadCalls();
    CC.fillDrawer();
    ccStatusTimer = setInterval(loadStatus, 30000);
    $("btn-fullscreen").focus();
  }

  registerPage("index", {
  async init() {
    // 进来时也复位一次：DOM 是新渲染的，变量必须跟着归零，
    // 否则会出现「输入框空的、变量里还留着上次的学号」，一点叫号就误叫。
    resetDraft();
    await init();
  },
  destroy() {
    if (ccStatusTimer) { clearInterval(ccStatusTimer); ccStatusTimer = null; }
    resetDraft();
  },
});
})();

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







/* ---- 软件更新（cc-update-v3） ---- */
(() => {
  const api = (cmd, p) => CC.api(cmd, p || {});
  const state = (m) => { const el = document.getElementById("update-state"); if (el) el.textContent = m; };
  const show = (id, on) => { const el = document.getElementById(id); if (el) el.style.display = on ? "" : "none"; };
  const mb = (n) => (n / 1048576).toFixed(1);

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
      show("btn-update-beta", !!r.beta);
      show("btn-update-install", !!r.downloaded);
    } catch (e) { /* 忽略 */ }
  }

  // ---- 策略 / 内测开关：改了立刻保存（之前漏了，所以"更新策略不对"）----
  document.addEventListener("change", async (ev) => {
    const t = ev.target;
    if (!t || !t.id) return;
    if (t.id === "set-update-policy") {
      try {
        await api("settings.set", { update_policy: t.value });
        state("更新策略已保存：" + t.options[t.selectedIndex].text);
      } catch (e) { state("保存失败：" + e.message); }
    } else if (t.id === "set-beta-channel") {
      try {
        await api("settings.set", { beta_channel: t.checked });
        show("btn-update-beta", t.checked);
        state(t.checked ? "内测通道已开启" : "内测通道已关闭");
      } catch (e) { state("保存失败：" + e.message); }
    }
  });

  /** 轮询下载进度，直到 done/error 或超时。 */
  function waitDownload(timeoutMs) {
    const wrap = document.getElementById("update-bar-wrap");
    const bar = document.getElementById("update-bar");
    const deadline = Date.now() + (timeoutMs || 900000);
    if (wrap) wrap.style.display = "block";
    if (bar) bar.style.width = "0%";
    return new Promise((resolve) => {
      let warned = false;
      const tick = async () => {
        let p = null;
        try {
          p = await api("update.progress");
        } catch (e) {
          if (!warned) { warned = true; state("正在下载…（此设备版本不显示百分比）"); }
        }
        if (p) {
          if (p.state === "done") { if (bar) bar.style.width = "100%"; resolve(true); return; }
          if (p.state === "error") { resolve(false); return; }
          if (p.state === "downloading") {
            if (bar) bar.style.width = (p.percent || 0) + "%";
            state("正在下载 " + (p.percent || 0) + "%（" + mb(p.done || 0)
              + (p.total ? " / " + mb(p.total) : "") + " MB）");
          }
        }
        if (Date.now() > deadline) { resolve(false); return; }
        setTimeout(tick, 500);
      };
      tick();
    });
  }

  async function doCheck(beta) {
    state(beta ? "正在检查最新内测版…" : "正在检查更新…");
    try {
      const r = await api("update.check", { beta: !!beta, force: true });
      if (!r.ok) { state("检查失败：" + (r.error || "")); return; }
      if (!r.has_update) { state("已是最新版本（" + r.current + "）"); return; }
      state("发现新版本 " + r.latest + "，正在下载…");
      await api("update.download", { url: r.url, sha256: r.sha256 || "", size: r.size || 0 });
      const ok = await waitDownload();
      const wrap = document.getElementById("update-bar-wrap");
      if (wrap) wrap.style.display = "none";
      if (!ok) { state("下载失败（镜像可能中断，点「检查更新」会重试）"); return; }
      state("已下载完成，点「安装已下载的更新包」才会安装");
      show("btn-update-install", true);
    } catch (e) { state("检查失败：" + e.message); }
  }

  async function doInstall() {
    state("正在安装…");
    try {
      const r = await api("update.install");
      if (r.ok && r.silent) state("已提交静默安装，设备会自动重启");
      else if (r.ok && r.manual) state(r.detail || "已弹出系统安装界面，请手动点安装");
      else state("安装失败：" + (r.error || ""));
    } catch (e) { state("安装失败：" + e.message); }
  }

  /** 上传本地 APK：用 XHR 才能拿到上传进度。 */
  function uploadApk() {
    const inp = document.getElementById("update-apk");
    if (!inp || !inp.files || !inp.files.length) { state("请先选择 APK 文件"); return; }
    const file = inp.files[0];
    const wrap = document.getElementById("update-bar-wrap");
    const bar = document.getElementById("update-bar");
    if (wrap) wrap.style.display = "block";
    if (bar) bar.style.width = "0%";
    const fd = new FormData();
    fd.append("file", file);
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/api/update/upload", true);
    xhr.withCredentials = true;
    xhr.upload.onprogress = (e) => {
      if (!e.lengthComputable) return;
      const pct = Math.round(e.loaded * 100 / e.total);
      if (bar) bar.style.width = pct + "%";
      state("正在上传 " + pct + "%（" + mb(e.loaded) + " / " + mb(e.total) + " MB）");
    };
    xhr.onload = () => {
      let j = {};
      try { j = JSON.parse(xhr.responseText || "{}"); } catch (e) { /* 忽略 */ }
      if (xhr.status !== 200 || !j.ok) {
        if (wrap) wrap.style.display = "none";
        state("上传失败：" + (j.error || ("HTTP " + xhr.status)));
        return;
      }
      state("上传完成（" + mb(j.size || 0) + " MB），点「安装已下载的更新包」才会安装");
      show("btn-update-install", true);
    };
    xhr.onerror = () => { if (wrap) wrap.style.display = "none"; state("上传失败：网络中断"); };
    xhr.send(fd);
  }

  document.addEventListener("click", (ev) => {
    const t = ev.target;
    if (!t || !t.id) return;
    if (t.id === "btn-update-check") doCheck(false);
    else if (t.id === "btn-update-beta") doCheck(true);
    else if (t.id === "btn-update-install") doInstall();
    else if (t.id === "btn-update-upload") uploadApk();
  });

  // 网页端提示条：策略不是「不提示」时进页面查一次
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
        await api("update.download", { url: r.url, sha256: r.sha256 || "", size: r.size || 0 });
        const ok = await waitDownload();
        const wrap = document.getElementById("update-bar-wrap");
        if (wrap) wrap.style.display = "none";
        if (!ok) { state("下载失败（点「检查更新」重试）"); return; }
        show("btn-update-install", true);
        state("下载完成，点「安装已下载的更新包」才会安装");
      };
      btns[1].onclick = () => bar.remove();
      document.body.appendChild(bar);
    } catch (e) { /* 忽略 */ }
  });
})();

/* ---- cc-ui-extras：空闲显示时间 / 消息滚动播报 / 老师名存 cookie ---- */
(() => {
  const DISP = document.getElementById("num-display");
  if (!DISP) return;

  /* 绿色滚动样式只注入一次 */
  if (!document.getElementById("cc-extra-style")) {
    const st = document.createElement("style");
    st.id = "cc-extra-style";
    st.textContent = `
      #num-display.cc-msg {
        color: #12b34a !important;
        font-family: inherit;
        font-size: 34px !important;
        line-height: 1.2 !important;
        white-space: nowrap;
        overflow: hidden;
        display: block !important;
        letter-spacing: 2px;
        animation: cc-marquee 14s linear infinite;
      }
      @keyframes cc-marquee {
        0%   { transform: translateX(100%); }
        100% { transform: translateX(-100%); }
      }
    `;
    document.head.appendChild(st);
  }

  // ===================== 1) 10 分钟没叫号 → 显示当前时间 MM:SS =====================
  const IDLE_MS = 10 * 60 * 1000;
  let lastNumberAt = Date.now();
  let msgUntil = 0;
  let clockOn = false;

  /* 监听原有渲染：任何一次「学号」变化都刷新空闲计时 */
  const obs = new MutationObserver(() => {
    if (clockOn) return;              // 时间是我们自己写的，忽略
    if (DISP.classList.contains("cc-msg")) return;  // 消息滚动中
    const txt = (DISP.textContent || "").trim();
    if (/^\d+$/.test(txt)) {          // 只在真正的学号上重置
      lastNumberAt = Date.now();
      msgUntil = 0;
    }
  });
  obs.observe(DISP, { childList: true, characterData: true, subtree: true });

  function pad2(n) { return n < 10 ? "0" + n : "" + n; }

  function renderClock(showColon) {
    const d = new Date();
    const mm = pad2(d.getMinutes());
    const ss = pad2(d.getSeconds());
    clockOn = true;
    DISP.textContent = showColon ? mm + ":" + ss : mm + " " + ss;
  }

  // 冒号 0.5 秒亮 / 灭
  let colonVisible = true;
  setInterval(() => { colonVisible = !colonVisible; }, 500);

  // 每秒刷新：空闲够久就上时间，否则恢复原有学号（由原逻辑重绘）
  setInterval(() => {
    const now = Date.now();
    if (msgUntil && now < msgUntil) return;        // 消息滚动中，别抢
    if (msgUntil && now >= msgUntil) {             // 滚动结束 → 交还学号区
      msgUntil = 0;
      DISP.classList.remove("cc-msg");
      clockOn = false;
      lastNumberAt = now;
      if (window.CC && CC.refresh) { try { CC.refresh(); } catch (e) {} }
      return;
    }
    if (now - lastNumberAt >= IDLE_MS) {
      renderClock(colonVisible);
    } else if (clockOn) {
      clockOn = false;                             // 有新叫号了，交还原逻辑
    }
  }, 500);

  // ===================== 2) 文本消息：学号区滚动 1 分钟（绿色），语音只播一次 =====================
  document.addEventListener("click", (ev) => {
    const t = ev.target;
    if (!t || t.id !== "btn-send-msg") return;
    const inp = document.getElementById("msg-text");
    const text = inp ? (inp.value || "").trim() : "";
    if (!text) return;
    // 立刻接管学号区（语音由设备端播报一次，这里不重复）
    clockOn = false;
    DISP.classList.add("cc-msg");
    DISP.textContent = text;
    msgUntil = Date.now() + 60 * 1000;
  }, true);

  // ===================== 3) 老师名称存浏览器 cookie（换机器不会变） =====================
  function getCookie(k) {
    const m = document.cookie.match(new RegExp("(?:^|; )" + k + "=([^;]*)"));
    return m ? decodeURIComponent(m[1]) : "";
  }
  function setCookie(k, v) {
    // 400 天，全站可见
    document.cookie = k + "=" + encodeURIComponent(v) + "; path=/; max-age=" + (400 * 24 * 3600) + "; SameSite=Lax";
  }

  function teacherInputs() {
    return Array.from(document.querySelectorAll('input[placeholder="老师姓名"], input[placeholder*="老师"]'));
  }

  function fillTeacher() {
    const v = getCookie("cc_teacher");
    if (!v) return;
    teacherInputs().forEach((el) => { if (!el.value) el.value = v; });
  }

  // 输入即存（防丢失），点「保存」也存
  document.addEventListener("input", (ev) => {
    const t = ev.target;
    if (t && t.tagName === "INPUT" && /老师/.test(t.placeholder || "")) {
      setCookie("cc_teacher", t.value || "");
    }
  }, true);
  document.addEventListener("click", (ev) => {
    const t = ev.target;
    if (!t || t.tagName !== "BUTTON") return;
    if ((t.textContent || "").trim() !== "保存") return;
    teacherInputs().forEach((el) => setCookie("cc_teacher", el.value || ""));
  }, true);

  setInterval(fillTeacher, 1500);
  document.addEventListener("DOMContentLoaded", fillTeacher);
  fillTeacher();
})();
