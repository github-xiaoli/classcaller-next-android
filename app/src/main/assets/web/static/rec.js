/* 录制与回放：三个子页（常规录制 / 事故录制 / 录课）
 *
 * 约定：
 *   - 录像都在本页弹窗里播放（不跳转、不滚到底部）；
 *   - 没有「导出」，下载在弹窗右上角「⋯」里；
 *   - 列表支持单条删除 + 勾选批量删除。
 */
(() => {
  const { $, api, toast, esc } = CC;
  const REMOTE = !!(CC.state && CC.state.remote);
  let status = null;
  let timer = null;

  /* ---------------------------------------------------------------- 小工具 */
  /** 在指定卡片里留一行提示（成功/失败都能看见）。 */
  function note(id, text, ok) {
    const el = $(id);
    if (!el) return;
    el.innerHTML = '<p class="hint" style="color:' + (ok === false ? "#b91c1c" : "#15803d")
      + '">' + esc(text) + "</p>";
  }

  function fmtBytes(n) {
    n = Number(n || 0);
    if (n < 1024) return n + " B";
    if (n < 1048576) return (n / 1024).toFixed(0) + " KB";
    if (n < 1073741824) return (n / 1048576).toFixed(1) + " MB";
    return (n / 1073741824).toFixed(2) + " GB";
  }

  function fmtClock(ms) {
    const d = new Date(Number(ms));
    if (isNaN(d.getTime())) return "—";
    const p = (x) => String(x).padStart(2, "0");
    return p(d.getHours()) + ":" + p(d.getMinutes()) + ":" + p(d.getSeconds());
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

  async function remoteBlob(kind, name, onProgress) {
    // 大块 + 并行：以前 32KB 串行，16MB 要 500 次往返（所以"要等加载完才能看"）。
    const CH = 256 * 1024;
    const PAR = 4;
    const first = await api("rec.chunk", { kind, name, offset: 0, len: CH });
    const total = first.size || 0;
    if (!total) return new Blob([]);
    const got = new Array(Math.ceil(total / CH)).fill(null);
    const put = (idx, d) => {
      const bin = atob(d || "");
      const u8 = new Uint8Array(bin.length);
      for (let i2 = 0; i2 < bin.length; i2++) u8[i2] = bin.charCodeAt(i2);
      got[idx] = u8;
    };
    put(0, first.data);
    let doneBytes = (first.data ? atob(first.data).length : 0);
    if (onProgress) onProgress(doneBytes / total);

    let next = 1;
    const n = got.length;
    async function worker() {
      for (;;) {
        const idx = next++;
        if (idx >= n) return;
        const off = idx * CH;
        const d = await api("rec.chunk", { kind, name, offset: off, len: CH });
        if (!d.data) return;
        put(idx, d.data);
        doneBytes += Math.ceil((d.data ? atob(d.data).length : 0));
        if (onProgress) onProgress(Math.min(1, doneBytes / total));
      }
    }
    await Promise.all(Array.from({ length: PAR }, () => worker()));
    return new Blob(got.filter(Boolean), { type: "video/mp4" });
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
          <button id="rec-modal-delete" class="btn danger">删除这个</button>
        </div>
        <video id="rec-modal-video" controls playsinline preload="metadata"></video>
        <div class="rec-modal-tip" id="rec-modal-tip"></div>
        <div class="rec-modal-nav">
          <button id="rec-modal-prev" class="btn ghost">◀ 上一个</button>
          <button id="rec-modal-next" class="btn ghost">下一个 ▶</button>
          <button id="rec-modal-full" class="btn ghost">全屏</button>
        </div>
      </div>`;
    document.body.appendChild(modal);
    modal.addEventListener("click", (e) => { if (e.target === modal) closeModal(); });
    $("rec-modal-close").onclick = closeModal;
    $("rec-modal-more").onclick = () => $("rec-modal-menu").classList.toggle("hidden");
    $("rec-modal-prev").onclick = () => stepFile(-1);
    $("rec-modal-next").onclick = () => stepFile(1);
    $("rec-modal-full").onclick = () => {
      const v = $("rec-modal-video");
      if (document.fullscreenElement || document.webkitFullscreenElement) {
        (document.exitFullscreen || document.webkitExitFullscreen || (() => {})).call(document);
      } else if (v.requestFullscreen) {
        v.requestFullscreen();
      } else if (v.webkitRequestFullscreen) {
        v.webkitRequestFullscreen();
      } else {
        toast("这个浏览器不支持全屏");
      }
    };
    return modal;
  }

  function closeModal() {
    if (!modal) return;
    const v = $("rec-modal-video");
    if (v) { v.pause(); v.removeAttribute("src"); v.load(); }
    modal.remove();
    modal = null;
  }

  const LISTS = { ring: [], event: [], lesson: [] };
  let curKind = "ring", curList = [], curIdx = -1;

  function stepFile(d) {
    if (!curList || curIdx < 0) { toast("没有相邻的录像"); return; }
    const ni = curIdx + d;
    if (ni < 0 || ni >= curList.length) { toast(d < 0 ? "已经是第一个" : "已经是最后一个"); return; }
    openPlayer(curKind, curList[ni]);
  }

  async function openPlayer(kind, item) {
    ensureModal();
    curKind = kind;
    curList = LISTS[kind] || [];
    curIdx = curList.findIndex((x) => x && x.name === item.name);
    const video = $("rec-modal-video");
    const tip = $("rec-modal-tip");
    $("rec-modal-title").textContent = item.name;
    $("rec-modal-menu").classList.add("hidden");
    video.removeAttribute("src");
    video.load();
    tip.textContent = REMOTE ? "正在从设备拉取…" : "";
    try {
      if (REMOTE) {
        const b = await remoteBlob(kind, item.name, (p) => {
          tip.textContent = "正在从设备拉取… " + Math.round(p * 100) + "%";
        });
        video.src = URL.createObjectURL(b);
        tip.textContent = "";
      } else {
        // 先用设备直链（可边下边播）；万一取不到（跨域/远端壳页）就退回分块拉取
        const probe = await fetch(localUrl(kind, item.name), { method: "HEAD" })
          .then((r) => r.ok).catch(() => false);
        if (probe) {
          video.src = localUrl(kind, item.name);
        } else {
          const b = await remoteBlob(kind, item.name, (p2) => {
            tip.textContent = "正在从设备拉取… " + Math.round(p2 * 100) + "%";
          });
          video.src = URL.createObjectURL(b);
        }
        tip.textContent = "";
      }
      video.play().catch(() => {});
    } catch (e) {
      tip.textContent = "打不开：" + e.message;
    }
    // 常规录像：进度条上显示录制时的真实时钟时间
    if (window.__recClockTimer) { clearInterval(window.__recClockTimer); window.__recClockTimer = null; }
    // 常规录像：显示录制真实时钟；事故录像：再显示"距事故发生还有 N 秒"
    const clipStart = kind === "ring" ? Number(item.at || 0) : Number(item.clip_start || 0);
    const incidentAt = kind === "event" ? Number(item.incident_at || 0) : 0;
    if (clipStart > 0) {
      const update = () => {
        const posMs = (video.currentTime || 0) * 1000;
        const nowMs = clipStart + posMs;
        let s2 = "录像时间 " + fmtClock(nowMs);
        if (incidentAt > 0) {
          const diff = Math.round((incidentAt - nowMs) / 1000);
          s2 += diff > 0 ? ("  ·  距事故发生还有 " + diff + " 秒")
                         : ("  ·  事故已过 " + (-diff) + " 秒");
        }
        tip.textContent = s2;
      };
      video.ontimeupdate = update;
      window.__recClockTimer = setInterval(update, 500);
      update();
    } else {
      video.ontimeupdate = null;
    }
    $("rec-modal-download").onclick = () => download(kind, item.name);
    $("rec-modal-delete").onclick = async () => {
      if (!confirm("确定删除 " + item.name + " ？")) return;
      await deleteOne(kind, item.name);
      closeModal();
    };
  }

  async function download(kind, name) {
    try {
      let href = localUrl(kind, name);
      if (REMOTE) href = URL.createObjectURL(await remoteBlob(kind, name));
      const a = document.createElement("a");
      a.href = href;
      a.download = name;
      document.body.appendChild(a);
      a.click();
      a.remove();
      toast("已开始下载：" + name);
    } catch (e) {
      toast("下载失败：" + e.message);
    }
  }

  function deleteOne(kind, name) {
    return api("rec.delete", { kind, name }).then(() => {
      toast("已删除：" + name);
      return loadAll();
    });
  }

  function batchDelete(tbodyId, allCheckboxId) {
    const picks = [...document.querySelectorAll("#" + tbodyId + " .rec-pick:checked")];
    if (!picks.length) { toast("先勾选要删除的"); return; }
    if (!confirm("确定删除选中的 " + picks.length + " 个？删了找不回来。")) return;
    let ok = 0;
    const jobs = picks.map((p) => api("rec.delete", { kind: p.dataset.kind, name: p.dataset.name })
      .then(() => { ok++; })
      .catch(() => {}));
    Promise.all(jobs).then(() => {
      toast("已删除 " + ok + " 个");
      loadAll();
    });
  }

  /* ------------------------------------------------------------------ 列表 */
  function row(kind, f, labelText) {
    const tr = document.createElement("tr");
    const ck = document.createElement("td");
    ck.innerHTML = '<input type="checkbox" class="rec-pick" data-kind="' + kind
      + '" data-name="' + esc(f.name) + '">';
    const nm = document.createElement("td");
    nm.textContent = labelText || f.name;
    const sz = document.createElement("td");
    sz.textContent = fmtBytes(f.size);
    const tm = document.createElement("td");
    tm.textContent = (kind === "ring" && f.at) ? fmtClock(f.at) : fmtTime(f.at || f.start);
    const op = document.createElement("td");
    const play = document.createElement("button");
    play.className = "mini";
    play.textContent = "播放";
    play.onclick = () => openPlayer(kind, f);
    const del = document.createElement("button");
    del.className = "mini danger";
    del.textContent = "删除";
    del.onclick = () => {
      if (!confirm("确定删除 " + f.name + " ？")) return;
      deleteOne(kind, f.name);
    };
    op.append(play, del);
    tr.dataset.name = f.name || "";
    tr.append(ck, nm, sz, tm, op);
    return tr;
  }

  /** 按文件名过滤三个列表。 */
  function applySearch() {
    const pairs = [
      ["rec-ev-search", "rec-ev-body"],
      ["rec-ls-search", "rec-ls-body"],
      ["rec-seg-search", "rec-seg-body"],
    ];
    pairs.forEach(([inputId, bodyId]) => {
      const box = $(inputId);
      const body = $(bodyId);
      if (!box || !body) return;
      const kw = String(box.value || "").trim().toLowerCase();
      let shown = 0;
      Array.from(body.children).forEach((tr) => {
        const name = String(tr.dataset.name || "").toLowerCase();
        const hit = !kw || name.indexOf(kw) >= 0;
        tr.classList.toggle("hidden", !hit);
        if (hit) shown++;
      });
      const cnt = $(bodyId.replace("-body", "-count"));
      if (cnt) cnt.textContent = kw ? "匹配 " + shown + " 个" : cnt.dataset.all || cnt.textContent;
    });
  }

  async function loadAll() {
    const [ev, seg] = await Promise.all([
      api("rec.events", {}),
      api("rec.segments", { limit: 60 }),
    ]);
    // 新的排前面（文件名里带时间戳，按名倒序即可）
    const byNewest = (a, b) => String(b.name || "").localeCompare(String(a.name || ""));
    const events = (ev.events || []).slice().sort(byNewest);
    const lessons = (ev.lessons || []).slice().sort(byNewest);
    const segs = (seg.segments || []).slice().sort(byNewest);

    LISTS.event = events;
    LISTS.lesson = lessons;
    LISTS.ring = segs;

    const evBody = $("rec-ev-body");
    evBody.innerHTML = "";
    events.forEach((f) => evBody.appendChild(row("event", f,
      (f.label ? "【" + f.label + "】" : "") + f.name)));
    $("rec-ev-empty").classList.toggle("hidden", events.length > 0);
    $("rec-ev-count").textContent = "共 " + events.length + " 个";

    const lsBody = $("rec-ls-body");
    lsBody.innerHTML = "";
    lessons.forEach((f) => {
      const label = (f.title || f.name) + (f.teacher ? "（" + f.teacher + "）" : "");
      lsBody.appendChild(row("lesson", f, label));
    });
    $("rec-ls-empty").classList.toggle("hidden", lessons.length > 0);
    $("rec-ls-count").textContent = "共 " + lessons.length + " 个";

    const segBody = $("rec-seg-body");
    segBody.innerHTML = "";
    // 按整点分组：每小时一个组标题，下面挂这一小时里的分钟文件
    const pad2 = (x) => String(x).padStart(2, "0");
    const groups = new Map();
    segs.forEach((f) => {
      const d = new Date(Number(f.at));
      const key = d.getFullYear() + "-" + pad2(d.getMonth() + 1) + "-" + pad2(d.getDate())
        + " " + pad2(d.getHours());
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(f);
    });
    Array.from(groups.keys()).sort().reverse().forEach((key) => {
      const arr = groups.get(key);
      const bytes = arr.reduce((s2, x) => s2 + Number(x.size || 0), 0);
      const head = document.createElement("tr");
      head.className = "rec-hour";
      const td = document.createElement("td");
      td.colSpan = 5;
      td.textContent = key + ":00 – " + pad2((Number(key.slice(-2)) + 1) % 24)
        + ":00    " + arr.length + " 段 · " + fmtBytes(bytes);
      head.appendChild(td);
      segBody.appendChild(head);
      arr.forEach((f) => segBody.appendChild(row("ring", f)));
    });
    $("rec-seg-empty").classList.toggle("hidden", segs.length > 0);
    $("rec-seg-count").textContent = "共 " + segs.length + " 段";
  }

  /* ------------------------------------------------------------ 存储估算 */
  let estTimer = null;

  function scheduleEstimate() {
    if (estTimer) clearTimeout(estTimer);
    estTimer = setTimeout(runEstimate, 250);
  }

  async function runEstimate() {
    try {
      const d = await api("rec.estimate", {
        profile: $("rec-profile").value,
        hours: Number($("rec-keep-hours").value || 1),
      });
      $("rec-est-need").textContent = fmtBytes(d.need_bytes);
      $("rec-est-free").textContent = fmtBytes(d.free_bytes);
      $("rec-est-after").textContent = fmtBytes(d.free_after);
      $("rec-est-after").style.color = d.free_after < 0 ? "#dc2626" : "";
      $("rec-est-warn").classList.toggle("hidden", !!d.enough);
    } catch (e) {
      $("rec-est-need").textContent = "—";
    }
  }

  /* ------------------------------------------------------------------ 状态 */
  function renderStatus(s) {
    status = s;
    const on = !!s.on;
    $("rec-btn-toggle").textContent = on ? "停止常规录制" : "开启常规录制";
    $("rec-btn-toggle").className = "btn " + (on ? "danger" : "primary");
    const parts = [on ? "● 正在保存" : (s.capturing ? "◐ 仅缓存（未保存）" : "○ 未录制")];
    if (s.width && s.height) parts.push(s.width + "×" + s.height);
    parts.push((s.fps || 0) + " fps");
    parts.push("保留 " + (s.keep_hours || 0) + " 小时");
    parts.push("已有分段 " + (s.segs || 0) + " 个");
    if (s.cam_error) parts.push("摄像头：" + s.cam_error);
    $("rec-status-line").textContent = parts.join("　·　");

    if (document.activeElement !== $("rec-profile")) $("rec-profile").value = s.profile || "720p";
    if (document.activeElement !== $("rec-fps")) $("rec-fps").value = s.fps || 10;
    if (s.rec_camera !== undefined && document.activeElement !== $("rec-camera")) {
      $("rec-camera").value = String(s.rec_camera);
    }
    if (document.activeElement !== $("rec-keep-hours")) $("rec-keep-hours").value = s.keep_hours || 24;

    $("rec-inc-reset").checked = !!s.inc_reset_pwd;
    $("rec-inc-power").checked = !!s.inc_power;
    $("rec-inc-bg").checked = !!s.inc_background;
    $("rec-inc-motion").checked = !!s.inc_motion;
    if (document.activeElement !== $("rec-pre-min")) $("rec-pre-min").value = s.pre_min || 3;
    if (document.activeElement !== $("rec-post-min")) $("rec-post-min").value = s.post_min || 3;
    if (document.activeElement !== $("rec-event-days")) $("rec-event-days").value = s.rec_event_keep_days || 30;

    if (document.activeElement !== $("rec-lesson-profile")) {
      $("rec-lesson-profile").value = s.lesson_profile || "720p";
    }
    if (document.activeElement !== $("rec-lesson-fps")) {
      $("rec-lesson-fps").value = s.lesson_fps || 10;
    }
    const running = !!s.lesson_running;
    $("rec-btn-lesson").textContent = running ? "结束录课" : "开始录课";
    $("rec-btn-lesson").className = "btn " + (running ? "danger" : "primary");
    $("rec-lesson-status").textContent = running ? "● 正在录课" : "";
  }

  async function refresh() {
    try {
      renderStatus(await api("rec.status", {}));
      await loadAll();
    } catch (e) {
      const el = $("rec-msg");
      if (el) el.innerHTML = '<p class="hint">读取失败：' + esc(e.message) + "</p>";
    }
  }

  /* ------------------------------------------------------------------ 初始化 */
  registerPage("rec", {
    init() {
      // 搜索框：按文件名过滤
      ["rec-ev-search", "rec-ls-search", "rec-seg-search"].forEach((id) => {
        const box = $(id);
        if (box) box.oninput = applySearch;
      });
      // 子页切换
      document.querySelectorAll(".rec-tab").forEach((b) => {
        b.onclick = () => {
          document.querySelectorAll(".rec-tab").forEach((x) => x.classList.remove("active"));
          b.classList.add("active");
          ["normal", "incident", "lesson"].forEach((t) => {
            $("tab-" + t).classList.toggle("hidden", t !== b.dataset.tab);
          });
        };
      });

      $("rec-btn-toggle").onclick = async () => {
        const on = status && status.on;
        await api("rec.set", { rec_on: !on });
        toast(on ? "已停止常规录制" : "已开启常规录制");
        refresh();
      };
      $("rec-btn-snap").onclick = async () => {
        await api("rec.trigger", { type: "manual" });
        toast("已手动存一段（事故前/后按设置）");
        setTimeout(refresh, 1500);
      };
      const jumpBtn = $("rec-jump-btn");
      if (jumpBtn) {
        jumpBtn.onclick = async () => {
          const v = ($("rec-jump-time") || {}).value || "";
          if (!v) { toast("先选一个时间，例如 18:30"); return; }
          const segs2 = (await api("rec.segments", { limit: 2000 })).segments || [];
          const wantMs = new Date(v).getTime();          // "2026-12-14T18:30"
          if (!wantMs) { toast("先选好日期和时间"); return; }
          // 取"开始时间不晚于所选时刻"的最近一段
          let hit = null, best = -1;
          segs2.forEach((f) => {
            const at = Number(f.at || 0);
            if (at <= wantMs && at > best) { best = at; hit = f; }
          });
          if (!hit) { toast("这个时间之前没有录像（可能没录到）"); return; }
          openPlayer("ring", hit);
        };
      }
      $("rec-profile").onchange = scheduleEstimate;
      $("rec-keep-hours").oninput = scheduleEstimate;
      $("rec-fps").oninput = scheduleEstimate;

      $("rec-btn-save").onclick = async () => {
        const fps = Number($("rec-fps").value);
        const hours = Number($("rec-keep-hours").value);
        if (!(fps >= 1 && fps <= 30)) { toast("帧数请填 1~30"); return; }
        if (!(hours >= 1 && hours <= 2400)) { toast("保存小时数请填 1~2400"); return; }
        await api("rec.set", {
          rec_profile: $("rec-profile").value,
          rec_camera: Number($("rec-camera").value || 0),
          rec_fps: fps,
          rec_keep_hours: hours,
        });
        note("rec-set-msg", "已保存并应用：" + $("rec-profile").value + " / " + fps + "fps / 保留 " + hours + " 小时");
        refresh();
      };

      $("rec-btn-inc-save").onclick = async () => {
        await api("rec.set", {
          rec_inc_reset_pwd: $("rec-inc-reset").checked,
          rec_inc_power: $("rec-inc-power").checked,
          rec_inc_background: $("rec-inc-bg").checked,
          rec_inc_motion: $("rec-inc-motion").checked,
          rec_pre_min: Number($("rec-pre-min").value || 3),
          rec_post_min: Number($("rec-post-min").value || 3),
          rec_event_keep_days: Number($("rec-event-days").value || 30),
        });
        note("rec-inc-msg", "事故录制设置已保存");
        refresh();
      };

      $("rec-btn-lesson").onclick = async () => {
        if (status && status.lesson_running) {
          await api("rec.lesson.stop", {});
          note("rec-lesson-msg", "录课已结束，正在归档…");
          setTimeout(refresh, 2000);
        } else {
          const name = ($("rec-lesson-name").value || "").trim();
          if (!name) { toast("课程名称必填"); $("rec-lesson-name").focus(); return; }
          const r = await api("rec.lesson.start", {
            name,
            teacher: ($("rec-lesson-teacher").value || "").trim(),
            profile: $("rec-lesson-profile").value,
            fps: Number($("rec-lesson-fps").value || 10),
          });
          if (r && r.ok === false) note("rec-lesson-msg", "开始失败（可能空间不足）", false);
          else note("rec-lesson-msg", "已开始录课：" + name);
          refresh();
        }
      };

      $("rec-ev-refresh").onclick = () => refresh();
      $("rec-seg-refresh").onclick = () => refresh();
      $("rec-ls-refresh").onclick = () => refresh();
      $("rec-ev-del").onclick = () => batchDelete("rec-ev-body");
      $("rec-seg-del").onclick = () => batchDelete("rec-seg-body");
      $("rec-ls-del").onclick = () => batchDelete("rec-ls-body");
      $("rec-ev-all").onchange = () => {
        document.querySelectorAll("#rec-ev-body .rec-pick").forEach((c) => { c.checked = $("rec-ev-all").checked; });
      };
      $("rec-seg-all").onchange = () => {
        document.querySelectorAll("#rec-seg-body .rec-pick").forEach((c) => { c.checked = $("rec-seg-all").checked; });
      };
      $("rec-ls-all").onchange = () => {
        document.querySelectorAll("#rec-ls-body .rec-pick").forEach((c) => { c.checked = $("rec-ls-all").checked; });
      };

      refresh();
      scheduleEstimate();
      timer = setInterval(refresh, 5000);
    },
    destroy() {
      if (timer) { clearInterval(timer); timer = null; }
      if (estTimer) { clearTimeout(estTimer); estTimer = null; }
      closeModal();
    },
  });
})();
