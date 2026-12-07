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
      state.teacher = s.teacher || state.teacher;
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
      const noteEl = $("note");
      if (noteEl) noteEl.value = "";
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

  async function sendMessage() {
    const box = $("msg-text");
    const btn = $("btn-send-msg");
    const text = (box.value || "").trim();
    if (!text) { toast("请输入消息内容"); return; }
    // 先清空再发：手机上 RPC 偶尔回得慢，等回复再清会有「发了但框里还留着」的错觉，
    // 用户再点一次就报错。失败了再把内容放回去。
    box.value = "";
    if (btn) btn.disabled = true;
    try {
      await api("message.send", { text: text, teacher: state.teacher });
      toast("消息已发送，电脑端将语音读出");
    } catch (e) {
      box.value = text;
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
    try {
      await api("settings.set", { teacher: name });
      localStorage.setItem("cc_teacher", name);
      toast("老师名称已保存：" + (name || "（空）"));
      loadStatus();
    } catch (e) { toast("保存失败：" + e.message); }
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


/* ---- 软件更新（cc-update-v2） ---- */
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

  /** 检查更新：只负责查到并下载完，装不装由用户点。 */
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
      state("已下载 " + Math.round((d.size || 0) / 1024) + " KB，点「安装已下载的更新包」才会安装");
      const bi = document.getElementById("btn-update-install");
      if (bi) bi.classList.remove("hidden");
      pendingUrl = r.url;
    } catch (e) { state("检查失败：" + e.message); }
  }

  async function doInstall() {
    state("正在安装…");
    const stop = pollProgress();
    try {
      const r = await api("update.install");
      if (r.ok && r.silent) state("已提交静默安装，设备会自动重启");
      else if (r.ok && r.manual) state(r.detail || "已打开系统安装界面，请手动点安装");
      else state("安装失败：" + (r.error || ""));
    } catch (e) { state("安装失败：" + e.message); }
    stop();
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
      state("上传完成（" + Math.round((j.size || 0) / 1024) + " KB），点「安装」才会安装");
      const bi = document.getElementById("btn-update-install");
      if (bi) bi.classList.remove("hidden");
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

  // 网页端提示：策略不是「不提示」时进页面查一次，有更新就挂提示条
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
        const bi = document.getElementById("btn-update-install");
        if (bi) bi.classList.remove("hidden");
        state("下载完成，点「安装已下载的更新包」才会安装");
      };
      btns[1].onclick = () => bar.remove();
      document.body.appendChild(bar);
    } catch (e) { /* 忽略 */ }
  });
})();
