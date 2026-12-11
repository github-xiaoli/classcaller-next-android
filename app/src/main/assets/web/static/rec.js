/* 录制与回放：状态 / 设置 / 事故片段 / 录播课 / 分段回放
 *
 * 交互约定（按老师反馈）：
 *   - 点「播放」弹出播放器（弹窗），不把页面滚到底部；
 *   - 没有「导出」按钮，下载收进播放器右上角「⋯」菜单；
 *   - 每条都能单独删，也能勾选后批量删。
 */
(() => {
  const { $, api, toast, esc } = CC;
  const REMOTE = !!(CC.state && CC.state.remote);
  let status = null;
  let timer = null;

  /* ------------------------------------------------------------------ 工具 */
  function fmtBytes(n) {
    n = Number(n || 0);
    if (n < 1024) return n + " B";
    if (n < 1024 * 1024) return (n / 1024).toFixed(0) + " KB";
    if (n < 1024 * 1024 * 1024) return (n / 1048576).toFixed(1) + " MB";
    return (n / 1073741824).toFixed(2) + " GB";
  }

  function fmtTime(ms) {
    if (!ms) return "—";
    const d = new Date(Number(ms));
    if (isNaN(d.getTime())) return "—";
    const p = (x) => String(x).padStart(2, "0");
    return d.getFullYear() + "-" + p(d.getMonth() + 1) + "-" + p(d.getDate())
      + " " + p(d.getHours()) + ":" + p(d.getMinutes());
  }

  const localUrl = (kind, name) => "/rec/" + kind + "/" + encodeURIComponent(name);

  /** 远端没有 /rec/ 静态路径：按块拉回来拼成 Blob。 */
  async function remoteBlob(kind, name, onProgress) {
    const CH = 32 * 1024;
    let offset = 0, total = 0;
    const parts = [];
    for (;;) {
      const d = await api("rec.chunk", { kind, name, offset, len: CH });
      total = d.size || total;
      if (d.data) {
        const bin = atob(d.data);
        const u8 = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
        parts.push(u8);
        offset += u8.length;
      }
      if (onProgress && total) onProgress(offset / total);
      if (d.eof || !d.data) break;
      if (offset > 512 * 1024 * 1024) break;
    }
    return new Blob(parts, { type: "video/mp4" });
  }

  async function getUrl(kind, name, onProgress) {
    if (!REMOTE) return localUrl(kind, name);
    return URL.createObjectURL(await remoteBlob(kind, name, onProgress));
  }

  /* ------------------------------------------------------- 播放器弹窗（⋯） */
  let modal = null;

  function ensureModal() {
    if (modal) return modal;
    modal = document.createElement("div");
    modal.className = "rec-modal";
    modal.innerHTML = `
      <div class="rec-modal-box">
        <div class="rec-modal-head">
          <span id="rec-modal-title">播放</span>
          <div class="rec-modal-tools">
            <button id="rec-modal-more" class="btn ghost" title="更多">⋯</button>
            <button id="rec-modal-close" class="btn ghost" title="关闭">✕</button>
          </div>
        </div>
        <div class="rec-modal-menu hidden" id="rec-modal-menu">
          <button id="rec-modal-download" class="btn ghost">下载到本机</button>
          <button id="rec-modal-delete" class="btn danger">删除这个片段</button>
        </div>
        <video id="rec-modal-video" controls playsinline preload="metadata"></video>
        <div class="rec-modal-tip" id="rec-modal-tip"></div>
      </div>`;
    document.body.appendChild(modal);
    modal.addEventListener("click", (e) => { if (e.target === modal) closeModal(); });
    $("rec-modal-close").onclick = closeModal;
    $("rec-modal-more").onclick = () => $("rec-modal-menu").classList.toggle("hidden");
    return modal;
  }

  function closeModal() {
    if (!modal) return;
    const v = $("rec-modal-video");
    if (v) { v.pause(); v.removeAttribute("src"); v.load(); }
    modal.remove();
    modal = null;
  }

  async function openPlayer(kind, item) {
    ensureModal();
    const video = $("rec-modal-video");
    const tip = $("rec-modal-tip");
    $("rec-modal-title").textContent = item.name;
    $("rec-modal-menu").classList.add("hidden");
    video.removeAttribute("src");
    video.load();
    tip.textContent = REMOTE ? "正在从设备拉取…" : "";
    if (REMOTE) {
      let blobUrl = null;
      try {
        blobUrl = await getUrl(kind, item.name, (p) => {
          tip.textContent = "正在从设备拉取… " + Math.round(p * 100) + "%";
        });
        video.src = blobUrl;
        tip.textContent = "";
      } catch (e) {
        tip.textContent = "拉取失败：" + e.message;
      }
    } else {
      video.src = localUrl(kind, item.name);
    }
    video.play().catch(() => {});
    $("rec-modal-download").onclick = () => download(kind, item.name);
    $("rec-modal-delete").onclick = async () => {
      if (!confirm("确定删除 " + item.name + " ？")) return;
      await deleteOne(kind, item.name);
      closeModal();
    };
  }

  async function download(kind, name) {
    toast("开始下载…");
    try {
      if (REMOTE) {
        const b = await remoteBlob(kind, name);
        const a = document.createElement("a");
        a.href = URL.createObjectURL(b);
        a.download = name;
        document.body.appendChild(a);
        a.click();
        a.remove();
      } else {
        const a = document.createElement("a");
        a.href = localUrl(kind, name);
        a.download = name;
        document.body.appendChild(a);
        a.click();
        a.remove();
      }
      toast("已开始下载：" + name);
    } catch (e) {
      toast("下载失败：" + e.message);
    }
  }

  async function deleteOne(kind, name) {
    await api("rec.delete", { kind, name });
    toast("已删除：" + name);
    await loadFiles();
  }

  /* ------------------------------------------------------------------ 列表 */
  function row(kind, f, listKind) {
    const tr = document.createElement("tr");
    const ck = document.createElement("td");
    ck.innerHTML = '<input type="checkbox" class="rec-pick" data-kind="' + kind
      + '" data-name="' + esc(f.name) + '">';
    const nm = document.createElement("td");
    nm.textContent = f.name;
    const sz = document.createElement("td");
    sz.textContent = fmtBytes(f.size);
    const tm = document.createElement("td");
    tm.textContent = fmtTime(f.at);
    const op = document.createElement("td");
    const play = document.createElement("button");
    play.className = "mini";
    play.textContent = "播放";
    play.onclick = () => openPlayer(kind, f);
    const del = document.createElement("button");
    del.className = "mini danger";
    del.textContent = "删除";
    del.onclick = async () => {
      if (!confirm("确定删除 " + f.name + " ？")) return;
      await deleteOne(kind, f.name);
    };
    op.append(play, del);
    tr.append(ck, nm, sz, tm, op);
    return tr;
  }

  async function loadFiles() {
    const d = await api("rec.events", {});
    const ev = d.events || [], ls = d.lessons || [];
    const evBody = $("rec-ev-body"), lsBody = $("rec-ls-body");
    evBody.innerHTML = "";
    lsBody.innerHTML = "";
    ev.forEach((f) => evBody.appendChild(row("event", f)));
    ls.forEach((f) => lsBody.appendChild(row("lesson", f)));
    $("rec-ev-empty").classList.toggle("hidden", ev.length > 0);
    $("rec-ls-empty").classList.toggle("hidden", ls.length > 0);
    $("rec-ev-count").textContent = "共 " + ev.length + " 个";
  }

  async function loadSegments() {
    const d = await api("rec.segments", { limit: 40 });
    const list = d.segments || [];
    const body = $("rec-seg-body");
    body.innerHTML = "";
    list.slice().reverse().forEach((f) => {
      const tr = document.createElement("tr");
      const nm = document.createElement("td");
      nm.textContent = f.name;
      const sz = document.createElement("td");
      sz.textContent = fmtBytes(f.size);
      const op = document.createElement("td");
      const play = document.createElement("button");
      play.className = "mini";
      play.textContent = "播放";
      play.onclick = () => openPlayer("ring", f);
      op.appendChild(play);
      tr.append(nm, sz, op);
      body.appendChild(tr);
    });
    $("rec-seg-empty").classList.toggle("hidden", list.length > 0);
  }

  /* ------------------------------------------------------------ 批量删除 */
  async function batchDelete(listId) {
    const picks = [...document.querySelectorAll("#" + listId + " .rec-pick:checked")];
    if (!picks.length) { toast("先勾选要删除的片段"); return; }
    if (!confirm("确定删除选中的 " + picks.length + " 个片段？删了找不回来。")) return;
    let ok = 0;
    for (const p of picks) {
      try {
        await api("rec.delete", { kind: p.dataset.kind, name: p.dataset.name });
        ok++;
      } catch (e) { /* 继续删其它的 */ }
    }
    toast("已删除 " + ok + " 个");
    await loadFiles();
  }

  /* ------------------------------------------------------------------ 状态 */
  function renderStatus(s) {
    status = s;
    const on = !!s.on;
    $("rec-btn-toggle").textContent = on ? "停止录制" : "开启录制";
    $("rec-btn-toggle").className = "btn " + (on ? "danger" : "primary");
    const parts = [];
    parts.push(on ? "● 录制中" : "○ 未录制");
    if (s.width && s.height) parts.push(s.width + "×" + s.height);
    parts.push((s.fps || 0) + " fps");
    parts.push((s.bps ? (s.bps / 1000000).toFixed(1) : "?") + " Mbps");
    parts.push("分段 " + (s.segs || 0) + " 个");
    if (s.cam_error) parts.push("摄像头：" + s.cam_error);
    $("rec-status-line").textContent = parts.join("　·　");

    $("rec-bps").value = s.bps || 1200000;
    $("rec-bps-label").textContent = ((s.bps || 1200000) / 1000000).toFixed(1) + " Mbps";
    $("rec-fps").value = s.fps || 10;
    $("rec-seg").value = s.seg_sec || 5;
    $("rec-cont").value = s.rec_cont_days || 0;

    $("rec-cb-sound").checked = !!s.rec_sound_on;
    $("rec-cb-motion").checked = !!s.rec_motion_on;
    $("rec-cb-power").checked = !!s.rec_power_alarm;
    $("rec-cb-audio").checked = !!s.rec_audio;
    $("rec-sens").value = s.rec_motion_sensitivity || 0;
    $("rec-sens-label").textContent = ["保守", "中等", "灵敏"][s.rec_motion_sensitivity || 0] || "中等";
    $("rec-keep").value = s.rec_event_keep_days || 30;
    $("rec-pwd-hint").textContent = s.unlock_pwd_set
      ? "当前：已设管理密码（进设置要输；输对才解除限制且不录像）"
      : "当前：无密码（进入设置不校验；解除限制时会静默录一段）";

    const est = s.est || {};
    if (est.bytes_per_hour) {
      $("rec-est").textContent = "存储估算：每小时约 " + fmtBytes(est.bytes_per_hour)
        + "，24 小时约 " + fmtBytes(est.bytes_per_day)
        + "；剩余空间 " + fmtBytes(s.free_bytes)
        + "，当前设置可录约 " + (est.days_24h || 0) + " 天";
    } else {
      $("rec-est").textContent = "存储估算：—";
    }
  }

  async function refresh() {
    try {
      const s = await api("rec.status", {});
      renderStatus(s);
      await loadFiles();
      await loadSegments();
    } catch (e) {
      const el = $("rec-msg");
      if (el) el.innerHTML = '<p class="hint">读取失败：' + esc(e.message) + "</p>";
    }
  }

  /* -------------------------------------------------------------------- 初始化 */
  registerPage("rec", {
    init() {
      $("rec-btn-toggle").onclick = async () => {
        const on = status && status.on;
        await api("rec.set", { rec_on: !on });
        toast(on ? "已停止录制" : "已开启录制");
        refresh();
      };
      $("rec-btn-snap").onclick = async () => {
        await api("rec.trigger", { type: "manual" });
        toast("已触发一次事故录像（前后各 3 分钟）");
        setTimeout(refresh, 1200);
      };
      $("rec-bps").oninput = () => {
        $("rec-bps-label").textContent = ($("rec-bps").value / 1000000).toFixed(1) + " Mbps";
      };
      $("rec-sens").oninput = () => {
        $("rec-sens-label").textContent = ["保守", "中等", "灵敏"][Number($("rec-sens").value)] || "中等";
      };
      $("rec-btn-save").onclick = async () => {
        await api("rec.set", {
          rec_bps: Number($("rec-bps").value),
          rec_fps: Number($("rec-fps").value),
          rec_seg_sec: Number($("rec-seg").value),
          rec_cont_days: Number($("rec-cont").value),
        });
        toast("录制设置已保存");
        refresh();
      };
      $("rec-btn-inc-save").onclick = async () => {
        await api("rec.set", {
          rec_sound_on: $("rec-cb-sound").checked,
          rec_motion_on: $("rec-cb-motion").checked,
          rec_power_alarm: $("rec-cb-power").checked,
          rec_audio: $("rec-cb-audio").checked,
          rec_motion_sensitivity: Number($("rec-sens").value),
          rec_event_keep_days: Number($("rec-keep").value || 30),
        });
        toast("事故录像设置已保存");
        refresh();
      };
      $("rec-btn-pwd").onclick = async () => {
        await api("rec.unlock.pwd.set", { pwd: ($("rec-pwd").value || "").trim() });
        $("rec-pwd").value = "";
        toast("密码已保存");
        refresh();
      };
      $("rec-btn-pwd-reset").onclick = async () => {
        if (!confirm("重置会清空密码，并静默录一段。继续？")) return;
        await api("rec.unlock.pwd.reset", {});
        toast("密码已重置");
        refresh();
      };
      $("rec-btn-lesson").onclick = async () => {
        if (status && status.lesson) {
          await api("rec.lesson.stop", {});
          toast("录播课已结束");
        } else {
          const r = await api("rec.lesson.start", { name: $("rec-lesson-name").value || "" });
          if (r && r.ok === false) toast(r.reason || "空间不足，无法开始");
          else toast("已开始录课");
        }
        refresh();
      };
      $("rec-ev-refresh").onclick = () => refresh();
      $("rec-ev-del").onclick = () => batchDelete("rec-ev-body");
      $("rec-ls-del").onclick = () => batchDelete("rec-ls-body");
      $("rec-ev-all").onchange = () => {
        document.querySelectorAll("#rec-ev-body .rec-pick").forEach((c) => { c.checked = $("rec-ev-all").checked; });
      };
      $("rec-ls-all").onchange = () => {
        document.querySelectorAll("#rec-ls-body .rec-pick").forEach((c) => { c.checked = $("rec-ls-all").checked; });
      };
      refresh();
      timer = setInterval(refresh, 5000);
    },
    destroy() {
      if (timer) { clearInterval(timer); timer = null; }
      closeModal();
    },
  });
})();
