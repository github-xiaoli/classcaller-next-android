/* 班级监控：看摄像头 + 听声音 + 对讲
 * 本机/局域网（HTTP）→ 轮询 JPEG 快照；
 * 校外（P2P）→ 摄像头/麦克风在「连接时声明」成媒体轨道，对讲走老师这边的浏览器上行音频轨。
 */
(() => {
  const { $, api, toast, state } = CC;
  let timer = null;
  let running = false;
  let attachTimer = null;

  window.__CC_MODE = "camera";   // 告诉连接对话框：这次要摄像头 + 麦克风

  /* 记住「摄像头 / 清晰度 / 帧率」：本机存在 localStorage，远端按设备分开存 */
  function prefKey() {
    const host = (window.P2P && P2P.status().hostname) || "local";
    return "cc_cam_" + host;
  }
  function loadPrefs() {
    try { return JSON.parse(localStorage.getItem(prefKey()) || "{}"); } catch (e) { return {}; }
  }
  function savePrefs(p) {
    try { localStorage.setItem(prefKey(), JSON.stringify(p)); } catch (e) { /* 忽略 */ }
  }

  async function loadCameras(refresh) {
    try {
      const d = await api("cameras.list", { refresh: !!refresh });
      const sel = $("cam-select");
      sel.innerHTML = "";
      (d.cameras || []).forEach((c) => {
        const o = document.createElement("option");
        o.value = String(c.index);
        o.textContent = c.name + "（#" + c.index + "）";
        sel.appendChild(o);
      });
      const pref = loadPrefs();
      sel.value = String(pref.index != null ? pref.index : (d.index || 0));
      $("cam-quality").value = pref.quality || d.quality || "standard";
      $("cam-fps").value = String(pref.fps || d.fps || 15);
      if (!sel.value) sel.value = String(d.index || 0);
      if (state.remote) {
        $("talk-status").textContent = "对讲：老师这边的浏览器说话 → 设备音箱出声，叫号器会出现红色提示条。";
      }
    } catch (e) { toast("读不到摄像头列表：" + e.message); }
  }

  async function saveOptions() {
    const pref = {
      index: parseInt($("cam-select").value, 10) || 0,
      quality: $("cam-quality").value,
      fps: parseInt($("cam-fps").value, 10) || 15,
    };
    savePrefs(pref);                      // 先记住，下次进页面直接还原
    try {
      await api("camera.set", {
        index: parseInt($("cam-select").value, 10) || 0,
        quality: $("cam-quality").value,
        fps: parseInt($("cam-fps").value, 10) || 15,
      });
    } catch (e) { /* 远端不允许改本机配置时忽略 */ }
  }

  /* ---------------------------------------------------------------- 本机看 */
  function startHttp() {
    const canvas = $("cam-canvas");
    const ctx = canvas.getContext("2d");
    const img = new Image();
    const loop = async () => {
      if (!running) return;
      try {
        const d = await api("camera.snapshot");
        img.onload = () => {
          if (canvas.width !== img.width || canvas.height !== img.height) {
            canvas.width = img.width;
            canvas.height = img.height;
          }
          ctx.drawImage(img, 0, 0);
          canvas.classList.remove("hidden");
          $("cam-hint").classList.add("hidden");
        };
        img.src = "data:image/jpeg;base64," + d.data;
        $("cam-status").textContent = "画面 " + d.w + " × " + d.h;
      } catch (e) {
        $("cam-status").textContent = "读取失败：" + e.message;
      }
      const fps = parseInt($("cam-fps").value, 10) || 15;
      timer = setTimeout(loop, Math.max(80, Math.round(1000 / fps)));
    };
    loop();
  }

  /* -------------------------------------------------------------- 远端看 */
  function attachRemote() {
    const video = $("cam");
    const stream = window.P2P && P2P.cameraStream ? P2P.cameraStream() : null;
    if (!stream) return false;
    if (video.srcObject !== stream) {
      video.srcObject = stream;
      video.muted = true;            // 先静音，保证自动播放不被浏览器拦
      video.volume = 1;
    }
    const p = video.play();
    if (p && p.catch) p.catch(() => {});
    video.classList.remove("hidden");
    $("cam-hint").classList.add("hidden");
    return video.videoWidth > 0;
  }

  async function start() {
    if (running) return;
    running = true;
    $("btn-start").classList.add("hidden");
    $("btn-stop").classList.remove("hidden");
    await saveOptions();
    if (state.remote) {
      // 远端：先确保 P2P 连上，声音/对讲用音频轨
      try {
        if (window.P2P && !P2P.isReady()) {
          await P2P.connect(P2P.savedRoom(), P2P.savedPin(), "camera");
        }
      } catch (e) { toast("连不上设备，只能看本机画面：" + e.message); }
    }
    // 画面两种模式都靠「快照轮询」：
    //   本机 → 走 /api/rpc（还是这台老师这边的浏览器的摄像头）
    //   远端 → 走 P2P 数据通道
    // 之前本机模式这里直接 return 了，导致「开始查看」点了没反应。
    startHttp();
  }

  async function stop() {
    running = false;
    clearTimeout(timer);
    clearInterval(attachTimer);
    const video = $("cam");
    if (video) {
      video.srcObject = null;
      video.classList.add("hidden");
    }
    $("cam-canvas").classList.add("hidden");
    $("cam-hint").classList.remove("hidden");
    $("cam-hint").textContent = "已停止";
    $("cam-status").textContent = "";
    $("btn-start").classList.remove("hidden");
    $("btn-stop").classList.add("hidden");
  }

  /* ------------------------------------------------------------------ 声音 */
  /* 让老师这边的浏览器开麦。老师这边的浏览器端的麦克风**默认是关的**（不然会自己回环），
   * 所以只有用户点了「听声音 / 开始对讲」才请求打开。 */
  async function requestMic(on) {
    try {
      await api("media.set", { mic: !!on });
      return true;
    } catch (e) {
      toast("切换麦克风失败：" + e.message);
      return false;
    }
  }

  /* ---------- 画面比例 / 旋转 ---------- */
  let rot = 0;

  function applyRotation() {
    const v = $("cam"), c = $("cam-canvas"), b = $("btn-rotate");
    const t = "rotate(" + rot + "deg)";
    [v, c].forEach((el) => {
      if (!el) return;
      el.style.transform = t;
      // 90/270 度时画面会超出容器，用缩放让整幅画面都看得见（不裁切）
      const needSwap = rot === 90 || rot === 270;
      el.style.maxWidth = needSwap ? "70vh" : "100%";
      el.style.maxHeight = needSwap ? "70vw" : "70vh";
    });
    if (b) b.textContent = "↻ " + rot + "°";
    try { localStorage.setItem("cc_cam_rot", String(rot)); } catch (e) { /* ignore */ }
  }

  function cycleRotation() {
    rot = (rot + 90) % 360;
    applyRotation();
  }

  /* ---------- 听 / 讲（两个按钮，单击切换） ---------- */
  let listening = false;
  let talking = false;

  function paintListen() {
    const b = $("btn-listen");
    if (!b) return;
    b.setAttribute("aria-pressed", listening ? "true" : "false");
    const sp = b.querySelector("span");
    if (sp) sp.textContent = "听";
  }

  function paintTalk() {
    const b = $("btn-talk");
    if (!b) return;
    b.setAttribute("aria-pressed", talking ? "true" : "false");
    const sp = b.querySelector("span");
    if (sp) sp.textContent = "讲";
  }

  /** 把设备那路的音频挂到 <video> 上并播放。needMic=false 时不申请本机麦克风。 */
  async function attachListenAudio(needMic) {
    if (needMic) {
      if (!(await requestMic(true))) return false;
    }
    const v = $("cam");
    if (!v) return false;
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
      for (let i = 0; i < 20 && !ok; i++) {
        await new Promise((r) => setTimeout(r, 500));
        ok = attach();
      }
    }
    return ok;
  }

  async function toggleListen() {
    if (!state.remote) { toast("「听」要在老师这边的浏览器/校外浏览器上用"); return; }
    if (listening) {
      listening = false;
      paintListen();
      const v = $("cam");
      if (v) { v.muted = true; }
      // 停止听 → 让设备关掉麦克风（对讲中就别关）
      if (!talking) {
        try { await P2P.rpc("media.set", { mic: false }); } catch (e) { /* ignore */ }
      }
      $("talk-status").textContent = "已停止听教室声音。";
      return;
    }
    // 「听」只需要播放设备那一路声音，**不需要本机麦克风**。
    // 以前这里请求了麦克风，浏览器弹授权框，用户不点就一直卡住 → 看起来像「听不了」。
    $("talk-status").textContent = "正在连接设备声音…";
    // 关键：让**设备**开始采集并发送麦克风，否则网页这边永远拿不到音轨
    try { await P2P.rpc("media.set", { mic: true }); } catch (e) { /* ignore */ }
    const ok = await attachListenAudio(false);
    listening = ok;
    paintListen();
    $("talk-status").textContent = ok
      ? "正在听教室那里的声音"
      : "没拿到声音：检查设备的麦克风权限，或麦克风是否被别的应用占用";
  }

  async function toggleTalk() {
    if (!state.remote) { toast("「讲」要在老师这边的浏览器/校外浏览器上用"); return; }
    if (talking) { await stopTalk(); return; }
    try {
      await requestMic(true);
      await P2P.startTalk();
      talking = true;
      paintTalk();
      $("talk-status").textContent = "对讲中：设备音箱会出声，说完再点一次「讲」结束。";
    } catch (e) {
      toast("打不开麦克风：" + e.message);
    }
  }

  async function stopTalk() {
    try { P2P.stopTalk(); } catch (e) { /* ignore */ }
    talking = false;
    paintTalk();
    // 关键：结束对讲后把「听教室声音」恢复回来（如果之前是听着的）
    if (listening) {
      $("talk-status").textContent = "已结束对讲，正在恢复听教室声音…";
      await attachListenAudio(false);
      $("talk-status").textContent = "已结束对讲，继续听教室声音。";
    } else {
      await requestMic(false);
      $("talk-status").textContent = "已结束对讲。";
    }
  }


  /* 事件委托：监控页会重绘，直接 addEventListener 会绑到已销毁的节点上 */
  document.addEventListener("click", (ev) => {
    const t = ev.target;
    if (!t || !t.closest) return;
    if (t.closest("#btn-rotate")) { cycleRotation(); return; }
    if (t.closest("#btn-listen")) { toggleListen(); return; }
    if (t.closest("#btn-talk")) { toggleTalk(); return; }
  });

  registerPage("monitor", {
  async init() {
    await CC.session();
    CC.mountSwitchButton();
    await loadCameras(false);
    $("btn-start").addEventListener("click", start);
    $("btn-stop").addEventListener("click", stop);
    try {
      const saved = parseInt(localStorage.getItem("cc_cam_rot") || "0", 10);
      if (!isNaN(saved) && saved % 90 === 0) rot = (saved + 360) % 360;
    } catch (e) { /* ignore */ }
    applyRotation();
    paintListen();
    paintTalk();
    $("cam-select").addEventListener("change", saveOptions);
    $("cam-quality").addEventListener("change", saveOptions);
    $("cam-fps").addEventListener("change", saveOptions);
    window.addEventListener("beforeunload", () => {
      running = false;
      clearTimeout(timer);
      clearInterval(attachTimer);
      if (window.P2P) { try { P2P.stopTalk(); } catch (e) { /* ignore */ } }
    });
    CC.fillDrawer();
  },
  destroy() {
    running = false;
    clearTimeout(timer);
    clearInterval(attachTimer);
    if (window.P2P) { try { P2P.stopTalk(); } catch (e) { /* ignore */ } }
  },
});
})();