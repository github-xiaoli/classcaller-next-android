package com.xiaoli.xhzx.classcaller.net;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import com.xiaoli.xhzx.classcaller.core.Api;
import com.xiaoli.xhzx.classcaller.core.ApiError;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Identity;
import com.xiaoli.xhzx.classcaller.core.Json;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.core.SignalApi;
import com.xiaoli.xhzx.classcaller.core.Speaker;
import com.xiaoli.xhzx.classcaller.core.Store;
import com.xiaoli.xhzx.classcaller.core.Tls;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.audio.JavaAudioDeviceModule;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * P2P 直连**主机**：安卓手机 = WebRTC 主机，浏览器 = 观看/遥控端。
 *
 * <p>完全复用原项目的信令协议（Cloudflare Worker + Durable Object）：
 * <pre>
 *   主机 → wss://signal/ws?role=host&amp;id=…&amp;room=&lt;主机名&gt;&amp;code=&lt;设备识别码&gt;
 *   收到 viewer-join(id) → 建 RTCPeerConnection、加麦克风轨道、建 "cc" 数据通道、发 offer
 *   收到 offer / answer / ice → 常规设置
 *   数据通道内：{"t":"rpc","id":1,"cmd":"call","payload":{…}} → {"t":"rpc-res","id":1,"ok":true,"data":{…}}
 * </pre>
 *
 * <p>红线与桌面版一致：只用 STUN、不做 TURN 中继、信令只转发 SDP/ICE。
 */
public final class RtcHost {

    private static final String TAG = "RtcHost";

    /** 未登录时也允许的命令。 */
    private static final java.util.Set<String> ALLOWED_BEFORE_AUTH = new java.util.HashSet<String>();

    static {
        ALLOWED_BEFORE_AUTH.add("auth.login");
        ALLOWED_BEFORE_AUTH.add("status");
        ALLOWED_BEFORE_AUTH.add("screen.size");
        ALLOWED_BEFORE_AUTH.add("settings.get");
    }

    private static RtcHost instance;
    private final Context ctx;

    public static synchronized RtcHost get(Context ctx) {
        if (instance == null) {
            instance = new RtcHost(ctx.getApplicationContext());
        }
        return instance;
    }

    public static RtcHost get() {
        return instance;
    }

    // ------------------------------------------------------------------ 状态
    private volatile boolean running;
    private volatile String error = "";
    private final String hostId = "cc-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    private final Map<String, Peer> peers = Collections.synchronizedMap(new HashMap<String, Peer>());

    private PeerConnectionFactory factory;
    private JavaAudioDeviceModule adm;
    private AudioSource audioSource;
    private AudioTrack micTrack;

    private WebSocket ws;
    private OkHttpClient client;
    private HandlerThread ctrlThread;
    private Handler ctrl;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<PeerConnection.IceServer> iceServers = new ArrayList<PeerConnection.IceServer>();
    private long pingTimer = 0;
    /** 最近一次收到 pong 的时间：用来发现「连接看着还在、其实已经死了」。 */
    private volatile long lastPong = 0;
    /**
     * 记住「哪台电脑已经输过 PIN」，按 viewer id 存过期时间。
     *
     * <p>为什么要这个：网络抖一下重连，主机会把 peer 重建，`authorized` 归零；
     * 但网页那边以为自己还登着，于是除白名单命令外全被 `need_login` 挡掉，
     * 表现就是「监控点了没反应」。这里给 30 分钟的宽限，重连即视为仍授权。
     */
    private final java.util.Map<String, Long> authCache = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final long AUTH_TTL_MS = 30 * 60 * 1000L;

    private RtcHost(Context ctx) {
        this.ctx = ctx;
    }

    // ================================================================== 控制
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        error = "";
        try {
            // 建 PeerConnection 需要 factory，所以这里要建。
            // 真正会不会打开麦克风，取决于**有没有加麦克风轨**：
            // 以前 doCreatePeer 无条件 addTrack(麦克风) → 麦克风常驻采集 → 音频通路自激 → 回环。
            // 现在 mic_auto_on 默认关、不加轨，麦克风轨本身也 setEnabled(false)，
            // 所以不建 peer 麦克风就不会被打开。
            initFactory();
        } catch (Throwable e) {
            running = false;
            error = "WebRTC 初始化失败：" + e.getMessage();
            Log.w(TAG, error, e);
            return;
        }
        ctrlThread = new HandlerThread("rtc-ctrl");
        ctrlThread.start();
        ctrl = new Handler(ctrlThread.getLooper());
        client = Tls.wsClient(ctx);
        // 本机播报时把麦克风上行静音：叫号语是从自家扬声器放出来的，
        // 还在采集就会被收回去 —— 远端听到的就是「自己的声音」，即回声/回环。
        if (!sSpeakListenerAdded) {
            sSpeakListenerAdded = true;
            Speaker.addStartListener(new Speaker.Started() {
                @Override
                public void onStart(String tag) {
                    onLocalSpeaking(true);
                }
            });
            Speaker.addDoneListener(new Speaker.Done() {
                @Override
                public void onDone(String tag) {
                    onLocalSpeaking(false);
                }
            });
        }
        startPing();
        connect();
        registerWakeTriggers();
        Store.get(ctx).log("p2p.start", "P2P 主机启动");
    }

    public synchronized void stop() {
        running = false;
        unregisterWakeTriggers();
        stopPing();
        closeWs();
        closeAllPeers();
        if (ctrlThread != null) {
            try {
                ctrlThread.quitSafely();
            } catch (Exception ignored) {
            }
            ctrlThread = null;
            ctrl = null;
        }
        disposeFactory();
        Store.get(ctx).log("p2p.stop", "P2P 主机停止");
    }

    public JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            // 注意：这里**不做网络请求**（界面会定时调它），申领主机名由显式操作触发
            o.put("enabled", running);
            o.put("connected", anyChannelOpen());
            o.put("peers", peers.size());
            JSONArray list = new JSONArray();
            synchronized (peers) {
                for (Peer p : peers.values()) {
                    list.put(p.info());
                }
            }
            o.put("peer_list", list);
            o.put("hostname", Identity.hostname(ctx));
            o.put("error", error);
            o.put("host_id", hostId);
            o.put("device_code", Identity.machineCode(ctx));
            o.put("registered", Cfg.get(ctx).bool("device_registered"));
        } catch (Exception ignored) {
        }
        return o;
    }

    public boolean isRunning() {
        return running;
    }

    public String lastError() {
        return error;
    }

    private boolean anyChannelOpen() {
        synchronized (peers) {
            for (Peer p : peers.values()) {
                if (p.channelOpen()) {
                    return true;
                }
            }
        }
        return false;
    }

    // ============================================================== 工厂/轨道
    private void initFactory() {
        if (factory != null) {
            return;
        }
        PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(ctx)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions());
        adm = JavaAudioDeviceModule.builder(ctx)
                // 关掉**硬件** AEC / 降噪：实测这台设备（MTK）开硬件音频处理时，
                // 麦克风信号会被串到扬声器输出，形成自激回环（软件一启动就啸叫）。
                // 改用 WebRTC 的软件 AEC（见 ensureMicTrack 里的 googEchoCancellation）。
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                // 远端音频（对讲）走**媒体流**从扬声器放出来。
                // WebRTC 默认按「语音通话」处理，会走 STREAM_VOICE_CALL（听筒那套），
                // 教室平板上就变成「对讲了但没声音」。改成 USAGE_MEDIA 才走 STREAM_MUSIC。
                .setAudioAttributes(new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioTrackStateCallback(new JavaAudioDeviceModule.AudioTrackStateCallback() {
                    @Override
                    public void onWebRtcAudioTrackStart() {
                        Store.get(ctx).log("p2p.talk", "扬声器开始放音（对讲音频已在播放）");
                    }

                    @Override
                    public void onWebRtcAudioTrackStop() {
                    }
                })
                // 麦克风电平自检：把采到的 PCM 峰值定期写进日志。
                // 排查「浏览器没声音」时，这一条能直接区分是
                // 「麦克风采到静音（系统把录音静音了/硬件没开）」还是「采到声音但没传出去」。
                .setSamplesReadyCallback(new JavaAudioDeviceModule.SamplesReadyCallback() {
                    private long lastLogMs = 0;
                    private int peakMax = 0;
                    private int peakMin = 0;

                    @Override
                    public void onWebRtcAudioRecordSamplesReady(
                            JavaAudioDeviceModule.AudioSamples samples) {
                        try {
                            byte[] data = samples.getData();
                            if (data == null || data.length < 2) {
                                return;
                            }
                            int peak = 0;
                            // 16bit 小端：取绝对值最大的样本
                            for (int i = 0; i + 1 < data.length; i += 2) {
                                int v = (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
                                int a = Math.abs(v);
                                if (a > peak) {
                                    peak = a;
                                }
                            }
                            if (peak > peakMax) {
                                peakMax = peak;
                            }
                            if (peak < peakMin || peakMin == 0) {
                                peakMin = peak;
                            }
                            long now = System.currentTimeMillis();
                            if (lastLogMs == 0) {
                                lastLogMs = now;
                                return;
                            }
                            if (now - lastLogMs >= 2000) {
                                Store.get(ctx).log("p2p.miclevel",
                                        "麦克风电平 峰值=" + peakMax + " 最低=" + peakMin
                                                + (peakMax == 0 ? "（全零！系统可能把录音静音了）" : ""));
                                lastLogMs = now;
                                peakMax = 0;
                                peakMin = 0;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                })
                .createAudioDeviceModule();
        factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
                .createPeerConnectionFactory();
    }

    private void disposeFactory() {
        if (micTrack != null) {
            try {
                micTrack.dispose();
            } catch (Exception ignored) {
            }
            micTrack = null;
        }
        if (audioSource != null) {
            try {
                audioSource.dispose();
            } catch (Exception ignored) {
            }
            audioSource = null;
        }
        if (factory != null) {
            try {
                factory.dispose();
            } catch (Exception ignored) {
            }
            factory = null;
        }
        if (adm != null) {
            try {
                adm.release();
            } catch (Exception ignored) {
            }
            adm = null;
        }
    }

    /**
     * 教室麦克风轨道：远端页面点「听声音」时听到的就是它；对讲（手机→教室）走反方向的音频轨，
     * libwebrtc 的音频设备模块会自动把收到的远端音频从扬声器放出来，不用我们手动写 AudioTrack。
     */
    private AudioTrack ensureMicTrack() {
        if (micTrack != null) {
            return micTrack;
        }
        // 注意：这里**不能**再用 Cfg 的 mic_enabled 当门禁。
        // 那个开关只是「网页想不想听」的状态记录，而真正决定要不要建轨的是调用方
        // （网页点了「听教室声音 / 开始对讲」）。以前这里加了门禁，
        // 结果 mic_enabled 一旦被置成 false，之后所有开麦请求都会静默失败 →
        // 「对讲了但没声音、听教室声音也没声音」。
        try {
            MediaConstraints constraints = new MediaConstraints();
            constraints.mandatory.add(new MediaConstraints.KeyValuePair("googEchoCancellation", "true"));
            constraints.mandatory.add(new MediaConstraints.KeyValuePair("googAutoGainControl", "true"));
            constraints.mandatory.add(new MediaConstraints.KeyValuePair("googNoiseSuppression", "true"));
            audioSource = factory.createAudioSource(constraints);
            micTrack = factory.createAudioTrack("ccmic0", audioSource);
            // 关键：**默认静音**。麦克风常驻就会一直把「自己扬声器放的声音」收回去，
            // 形成回环（啸叫）。只有真正对讲时才打开。
            try {
                micTrack.setEnabled(false);
            } catch (Throwable ignored) {
            }
            return micTrack;
        } catch (Throwable e) {
            Log.w(TAG, "麦克风轨道创建失败（可能没给权限）", e);
            return null;
        }
    }

    /**
     * 真正停掉麦克风采集。
     *
     * <p>为什么不能只用 {@code setEnabled(false)}：那只是「不再发包」，
     * 底层录音硬件照样开着 —— 于是出现两个毛病：
     * <ul>
     *   <li>麦克风指示灯一直亮、「一旦打开就关不掉」；</li>
     *   <li>这台设备的音频通路一开就自激 → 回环/啸叫。</li>
     * </ul>
     * 所以这里把轨道从所有 PeerConnection 上摘掉，并释放 AudioSource / AudioTrack，
     * 让录音硬件真正关闭。下次要开麦时再重新创建。
     */
    private void stopMicCapture() {
        micMutedByUser = true;
        try {
            List<Peer> all;
            synchronized (peers) {
                all = new ArrayList<Peer>(peers.values());
            }
            for (Peer p : all) {
                if (p == null || p.pc == null || !p.micAdded) {
                    continue;
                }
                try {
                    for (RtpSender s : p.pc.getSenders()) {
                        if (s != null && s.track() != null && s.track() == micTrack) {
                            p.pc.removeTrack(s);
                        }
                    }
                } catch (Throwable ignored) {
                }
                p.micAdded = false;
            }
        } catch (Throwable ignored) {
        }
        // 释放音频源：录音硬件随之关闭
        try {
            if (micTrack != null) {
                micTrack.dispose();
                micTrack = null;
            }
            if (audioSource != null) {
                audioSource.dispose();
                audioSource = null;
            }
        } catch (Throwable ignored) {
        }
        Store.get(ctx).log("p2p.mic", "麦克风已关闭（停止采集，避免回环）");
        // 把麦克风还给录制；只有录制没在跑时才停前台服务（否则录制的摄像头/麦克风会被一起停掉）
        boolean recRunning = false;
        try {
            com.xiaoli.xhzx.classcaller.core.Rec r2 = com.xiaoli.xhzx.classcaller.core.Rec.get(ctx);
            r2.resumeAudioForP2p();
            recRunning = r2.isRunning();
        } catch (Throwable ignored) {
        }
        try {
            if (!recRunning) {
                com.xiaoli.xhzx.classcaller.core.AudioKeepAlive.stop(ctx);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把本机麦克风轨加到某个 peer 上（已在就跳过），并重新协商。
     *
     * <p>「听教室声音」靠的就是这条上行轨 —— 不重新协商的话浏览器那边收不到任何音频。
     */
    private void addMicToPeer(final Peer peer) {
        if (peer == null || peer.pc == null || peer.micAdded) {
            return;
        }
        // 先让录制那边把麦克风放出来，再建 WebRTC 的音频源（两路录音并发在 EMUI 上会崩）
        try {
            com.xiaoli.xhzx.classcaller.core.Rec.get(ctx).pauseAudioForP2p();
        } catch (Throwable ignored) {
        }
        final AudioTrack mic = ensureMicTrack();
        if (mic == null) {
            Store.get(ctx).log("p2p.mic", "麦克风轨创建失败（可能没有录音权限）");
            return;
        }
        RtpSender sender = peer.pc.addTrack(mic, Collections.singletonList("ccstream"));
        if (sender == null) {
            Store.get(ctx).log("p2p.mic", "addTrack 失败");
            return;
        }
        peer.micAdded = true;
        setMicMuted(false);
        // 让录音跑在前台服务里：否则界面一旦被顶到后台，系统会把录音静音
        // （日志里表现为 rec update ... silenced），浏览器就听不到声音了。
        try {
            com.xiaoli.xhzx.classcaller.core.AudioKeepAlive.start(ctx);
        } catch (Throwable ignored) {
        }
        Store.get(ctx).log("p2p.mic", "麦克风已开启（新增音轨并重新协商）");
        peer.pc.createOffer(new CreateSdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                Peer p = peer;
                if (p.pc == null) {
                    return;
                }
                p.pc.setLocalDescription(new SimpleSdpObserver(), sdp);
                try {
                    JSONObject out = new JSONObject();
                    out.put("type", "offer");
                    out.put("to", p.id);
                    JSONObject s = new JSONObject();
                    s.put("type", "offer");
                    s.put("sdp", sdp.description);
                    out.put("sdp", s);
                    sendSignal(out);
                } catch (Exception ignored) {
                }
            }
        }, mediaConstraints());
    }

    /**
     * 本机麦克风开关（网页「班级监控」页的「听教室声音 / 开始对讲」会调它）。
     *
     * <p>开 = **没有轨就先建轨、加到所有已连接的设备上并重新协商**（只 setEnabled 是不够的，
     * 那样浏览器根本收不到音轨 → 「点了没声音」）。
     * 关 = **真正停止采集**（摘轨 + 释放 AudioSource）。
     */
    public void setLocalMic(boolean on) {
        try {
            if (on) {
                micMutedByUser = false;
                // 无论有没有 peer 连上，都先让录制的音频采集把麦克风放出来
                try {
                    com.xiaoli.xhzx.classcaller.core.Rec.get(ctx).pauseAudioForP2p();
                } catch (Throwable ignored) {
                }
                try {
                    com.xiaoli.xhzx.classcaller.core.AudioKeepAlive.start(ctx);
                } catch (Throwable ignored) {
                }
                List<Peer> all;
                synchronized (peers) {
                    all = new ArrayList<Peer>(peers.values());
                }
                boolean any = false;
                for (Peer p : all) {
                    if (p != null && p.pc != null) {
                        addMicToPeer(p);
                        any = true;
                    }
                }
                if (!any) {
                    // 还没有设备连上：先把轨准备好，等有设备来时按需加
                    ensureMicTrack();
                    setMicMuted(false);
                    Store.get(ctx).log("p2p.mic", "麦克风已准备好（暂无设备连接）");
                }
            } else {
                stopMicCapture();
            }
        } catch (Throwable e) {
            Log.w(TAG, "切换本机麦克风失败", e);
        }
    }

    /**
     * 对讲开始前，确保「放得出来声音」。
     *
     * <p>实测这台设备 `dumpsys audio` 里 `STREAM_MUSIC: Muted: true`（媒体流被静音），
     * 音量也可能是 0 —— 这时对讲通了也听不见。所以这里显式解除静音、把音量拉上来。
     */
    private void preparePlayout() {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            try {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE, 0);
            } catch (Throwable ignored) {
            }
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int want = Math.max(cur, (int) (max * 0.8f));
            if (want > cur) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, want, 0);
            }
            Store.get(ctx).log("p2p.talk", "放音准备：STREAM_MUSIC 音量 " + cur + "→"
                    + am.getStreamVolume(AudioManager.STREAM_MUSIC) + " / 最大 " + max);
        } catch (Throwable e) {
            Log.w(TAG, "准备放音失败", e);
        }
    }

    /** 开关麦克风上行。 */
    private void setMicMuted(boolean muted) {
        micMutedByUser = muted;
        try {
            AudioTrack tr = micTrack;
            if (tr != null) {
                // **只听用户意图**：不再掺「本机是否在播报」这个条件。
                // 以前这里是 setEnabled(!muted && !sSpeaking)，一旦 sSpeaking 卡在 true
                // （播报中途异常就不会再发「播完了」），麦克风轨就永远 disabled ——
                // 系统显示「正在使用麦克风」，浏览器却一点声音收不到。
                tr.setEnabled(!muted);
                Store.get(ctx).log("p2p.mic", "麦克风轨 enabled=" + tr.enabled());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 本机播报状态变化。
     *
     * <p>叫号语是从本机扬声器放出来的，播报期间让远端听到会像回声；
     * 但这只是「锦上添花」，**绝不能**因为标志卡住就把麦克风永久关死。
     * 所以这里只记录状态，不再去动麦克风轨。
     */
    private static volatile boolean sSpeaking = false;

    private void onLocalSpeaking(boolean speaking) {
        sSpeaking = speaking;
    }

    /** 用户层面要求静音（网页没开麦）时置 true。 */
    private static volatile boolean micMutedByUser = true;
    /** 播报联动监听只注册一次。 */
    private static boolean sSpeakListenerAdded = false;

    // ================================================================== 信令
    private String signalQuery() {
        Cfg cfg = Cfg.get(ctx);
        String room = Identity.hostname(ctx);
        String code = Identity.machineCode(ctx);
        return "role=host&id=" + encode(hostId) + "&name=classroom&room=" + encode(room)
                + "&code=" + encode(code);
    }

    private static String encode(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void connect() {
        if (!running) {
            return;
        }
        String url = SignalApi.wsUrl(Cfg.get(ctx).str("signal_url"), signalQuery());
        // 关键：开新连接前先把旧 socket 真正取消掉。
        // 否则会出现「两条主机连接同时在房间里」，云端每来一条就踢掉旧的，
        // 两边互踢 → 表现为「连不上 / 不停重连」。
        WebSocket prev = ws;
        ws = null;
        if (prev != null) {
            try {
                prev.cancel();
            } catch (Throwable ignored) {
            }
        }
        try {
            ws = client.newWebSocket(new Request.Builder().url(url)
                    .addHeader("User-Agent", "ClassCallerAndroid/" + com.xiaoli.xhzx.classcaller.Core.VERSION_NAME)
                    .build(), new WebSocketListener() {
                @Override
                public void onOpen(WebSocket webSocket, Response response) {
                    if (webSocket != ws) {
                        return;           // 旧连接的回调，忽略
                    }
                    error = "";
                    lastPong = System.currentTimeMillis();
                    retryAttempt = 0;          // 连上了就把退避重置
                    lastWsOpenAt = System.currentTimeMillis();
                    startPing();               // 关键：每次重连都要重启心跳（以前只在 start() 里启一次）
                    Store.get(ctx).log("p2p.signal", "已连接信令，房间 " + Identity.hostname(ctx));
                }

                @Override
                public void onMessage(WebSocket webSocket, String text) {
                    try {
                        onSignal(Json.parse(text));
                    } catch (Throwable e) {
                        Log.w(TAG, "处理信令消息失败", e);
                    }
                }

                @Override
                public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                    if (webSocket != ws) {
                        return;           // 旧连接的回调，忽略
                    }
                    error = "信令连接失败：" + t.getMessage();
                    Log.w(TAG, error, t);
                    ws = null;
                    scheduleReconnect();
                }

                @Override
                public void onClosed(WebSocket webSocket, int code, String reason) {
                    if (webSocket != ws) {
                        return;           // 旧连接的回调，忽略
                    }
                    ws = null;
                    if (running) {
                        scheduleReconnect();
                    }
                }
            });
        } catch (Throwable e) {
            error = "信令连接异常：" + e.getMessage();
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (!running || ctrl == null) {
            return;
        }
        // 指数退避：1s, 2s, 4s, 8s, 16s, 30s 封顶；永不放弃（以前固定 3 秒、也没有次数兜底）
        retryAttempt = Math.min(retryAttempt + 1, 6);
        long delay = Math.min(30000L, 1000L << Math.min(retryAttempt - 1, 5));
        ctrl.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && ws == null) {
                    connect();
                }
            }
        }, delay);
    }

    /**
     * 立刻重建信令连接（网络恢复 / 屏幕点亮 / 用户解锁时调用）。
     * 这是最快的一条恢复路径：不用等心跳超时。
     */
    public void forceReconnect() {
        if (!running || ctrl == null) {
            return;
        }
        long now0 = System.currentTimeMillis();
        // 防抖：只要还有 peer 在（哪怕通道还没开），就说明正在协商，
        // 这时候重连会把承载 ICE 候选的信令连接掐掉 → 永远建不起通道。
        try {
            if (!peers.isEmpty()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        // 信令刚连上不到 15 秒、或 10 秒内已经强制重连过一次 → 跳过
        if (lastWsOpenAt > 0 && now0 - lastWsOpenAt < 15000) {
            return;
        }
        if (now0 - lastForceReconnectAt < 10000) {
            return;
        }
        lastForceReconnectAt = now0;
        try {
            Store.get(ctx).log("p2p.retry", "网络/亮屏事件触发重连");
        } catch (Throwable ignored) {
        }
        retryAttempt = 0;
        closeWs();
        if (pingTimer == 0) {
            startPing();
        }
        ctrl.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && ws == null) {
                    connect();
                }
            }
        }, 800);
    }

    // ---------------------------------------------------------------- 唤醒触发
    /** 连续重连失败的次数，用来做指数退避。 */
    private volatile int retryAttempt = 0;
    /** 信令上一条连接建立的时间（用于 forceReconnect 防抖）。 */
    private volatile long lastWsOpenAt = 0;
    /** 上次强制重连的时间（10 秒内只允许一次）。 */
    private volatile long lastForceReconnectAt = 0;
    private BroadcastReceiver wakeReceiver;
    private ConnectivityManager.NetworkCallback netCallback;

    /**
     * 注册「亮屏 / 解锁 / 网络恢复」三个触发点，一有风吹草动就立刻重连。
     * 长连接在 Doze 里本来就保不住，所以重点不是保活，而是**恢复要快**。
     */
    private void registerWakeTriggers() {
        if (wakeReceiver == null) {
            try {
                wakeReceiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        forceReconnect();
                    }
                };
                IntentFilter f = new IntentFilter();
                f.addAction(Intent.ACTION_SCREEN_ON);
                f.addAction(Intent.ACTION_USER_PRESENT);
                ctx.registerReceiver(wakeReceiver, f);
            } catch (Throwable e) {
                Log.w(TAG, "注册亮屏监听失败", e);
                wakeReceiver = null;
            }
        }
        if (netCallback == null) {
            try {
                ConnectivityManager cm = (ConnectivityManager)
                        ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    netCallback = new ConnectivityManager.NetworkCallback() {
                        @Override
                        public void onAvailable(Network network) {
                            forceReconnect();
                        }
                    };
                    cm.registerDefaultNetworkCallback(netCallback);
                }
            } catch (Throwable e) {
                Log.w(TAG, "注册网络监听失败（可忽略）", e);
                netCallback = null;
            }
        }
    }

    private void unregisterWakeTriggers() {
        if (wakeReceiver != null) {
            try {
                ctx.unregisterReceiver(wakeReceiver);
            } catch (Throwable ignored) {
            }
            wakeReceiver = null;
        }
        if (netCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager)
                        ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    cm.unregisterNetworkCallback(netCallback);
                }
            } catch (Throwable ignored) {
            }
            netCallback = null;
        }
    }

    private void closeWs() {
        WebSocket w = ws;
        ws = null;
        if (w != null) {
            try {
                w.close(1000, "bye");
            } catch (Exception ignored) {
            }
        }
    }

    private void startPing() {
        stopPing();
        if (ctrl == null) {
            return;
        }
        final Runnable[] r = new Runnable[1];
        r[0] = new Runnable() {
            @Override
            public void run() {
                // 150 秒没收到 pong 才当长连已死：主动重连
                long now = System.currentTimeMillis();
                // 心跳容忍拉长到 150 秒：Worker 偶发慢一点就重连的话，
            // 观众会被带着一起重连，多浏览器同时用就会不停掉线。
            if (lastPong > 0 && now - lastPong > 150000) {
                    Store.get(ctx).log("p2p.retry", "信令心跳超时（"
                            + ((now - lastPong) / 1000) + " 秒无 pong），重连");
                    closeWs();
                    startPing();               // 关键：自己续命，否则这个循环跑完就永久停摆
                    scheduleReconnect();
                    return;
                }
                sendSignal("{\"type\":\"ping\",\"t\":" + (System.currentTimeMillis() / 1000) + "}");
                pingTimer = now;
                if (running && ctrl != null) {
                    ctrl.postDelayed(r[0], 20000);
                }
            }
        };
        ctrl.postDelayed(r[0], 20000);
    }

    private void stopPing() {
        pingTimer = 0;
    }

    private void sendSignal(String raw) {
        WebSocket w = ws;
        if (w == null) {
            return;
        }
        try {
            w.send(raw);
        } catch (Exception ignored) {
        }
    }

    private void sendSignal(JSONObject o) {
        sendSignal(o.toString());
    }

    // ------------------------------------------------------------ 信令事件
    private void onSignal(JSONObject msg) throws Exception {
        String type = msg.optString("type");
        if ("welcome".equals(type)) {
            JSONArray viewers = msg.optJSONArray("viewers");
            if (viewers != null) {
                for (int i = 0; i < viewers.length(); i++) {
                    JSONObject v = viewers.optJSONObject(i);
                    if (v != null && v.optString("id").length() > 0) {
                        createPeer(v.optString("id"), v.optString("name"));
                    }
                }
            }
            return;
        }
        if ("pong".equals(type) || "host-join".equals(type)) {
            lastPong = System.currentTimeMillis();
            return;
        }
        if ("viewer-join".equals(type)) {
            createPeer(msg.optString("id"), msg.optString("name"));
            return;
        }
        if ("viewer-leave".equals(type)) {
            dropPeer(msg.optString("id"));
            return;
        }
        if ("offer".equals(type)) {
            onRemoteOffer(msg);
            return;
        }
        if ("answer".equals(type)) {
            Peer p = peers.get(msg.optString("from"));
            if (p != null && p.pc != null) {
                JSONObject sdp = msg.optJSONObject("sdp");
                if (sdp != null) {
                    p.pc.setRemoteDescription(new SimpleSdpObserver(),
                            new SessionDescription(SessionDescription.Type.ANSWER,
                                    sdp.optString("sdp")));
                }
            }
            return;
        }
        if ("ice".equals(type)) {
            Peer p = peers.get(msg.optString("from"));
            JSONObject c = msg.optJSONObject("candidate");
            if (p != null && p.pc != null && c != null) {
                try {
                    p.pc.addIceCandidate(new IceCandidate(
                            c.optString("sdpMid"),
                            c.optInt("sdpMLineIndex", 0),
                            c.optString("candidate")));
                } catch (Exception ignored) {
                }
            }
            return;
        }
        if ("error".equals(type)) {
            error = msg.optString("message", "信令拒绝");
            Store.get(ctx).log("p2p.reject", error);
            if (error.contains("未在云端登记") || error.contains("缺少设备识别码")) {
                // 重新申领一次主机名，成功后重连
                worker.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Cfg.get(ctx).update(single("device_registered", false));
                            Identity.invalidateCache();
                            JSONObject info = Identity.reclaim(ctx, true);
                            Store.get(ctx).log("p2p.reclaim",
                                    "重新申领：" + (info.optBoolean("claimed") ? "成功" : info.optString("error")));
                        } catch (Exception e) {
                            Store.get(ctx).log("p2p.reclaim", "重新申领失败：" + e.getMessage());
                        }
                        closeWs();
                        scheduleReconnect();
                    }
                });
            }
        }
    }

    private static Map<String, Object> single(String k, Object v) {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put(k, v);
        return m;
    }

    private void onRemoteOffer(JSONObject msg) {
        final String from = msg.optString("from");
        Peer p = peers.get(from);
        if (p != null) {
            // 重协商里如果对方撤掉了麦克风轨，说明对讲结束
            JSONObject sdp0 = msg.optJSONObject("sdp");
            String sd = sdp0 == null ? "" : sdp0.optString("sdp", "");
            if (sd.indexOf("a=sendrecv") < 0 && sd.indexOf("a=sendonly") < 0
                    && sd.indexOf("a=recvonly") < 0) {
                p.talkActive = false;
                setMicMuted(true);           // 对讲结束 → 立刻关麦
                try {
                    Speaker.get(ctx).resumeAfterTalk();
                } catch (Throwable ignored) {
                }
            }
        }
        if (p == null || p.pc == null) {
            return;
        }
        JSONObject sdp = msg.optJSONObject("sdp");
        if (sdp == null) {
            return;
        }
        p.pc.setRemoteDescription(new SimpleSdpObserver() {
            @Override
            public void onSetSuccess() {
                Peer peer = peers.get(from);
                if (peer == null || peer.pc == null) {
                    return;
                }
                peer.pc.createAnswer(new CreateSdpObserver() {
                    @Override
                    public void onCreateSuccess(SessionDescription sdp1) {
                        Peer peer2 = peers.get(from);
                        if (peer2 == null || peer2.pc == null) {
                            return;
                        }
                        peer2.pc.setLocalDescription(new SimpleSdpObserver(), sdp1);
                        try {
                            JSONObject out = new JSONObject();
                            out.put("type", "answer");
                            out.put("to", from);
                            JSONObject s = new JSONObject();
                            s.put("type", "answer");
                            s.put("sdp", sdp1.description);
                            out.put("sdp", s);
                            sendSignal(out);
                        } catch (Exception ignored) {
                        }
                    }
                }, mediaConstraints());
            }
        }, new SessionDescription(SessionDescription.Type.OFFER, sdp.optString("sdp")));
        // 对讲开始
        Store.get(ctx).log("p2p.talk", "收到 " + from + " 的重协商（可能是对讲）");
    }

    private static MediaConstraints mediaConstraints() {
        MediaConstraints c = new MediaConstraints();
        c.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"));
        c.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"));
        return c;
    }

    // ================================================================== peers
    private final class Peer {
        final String id;
        final String name;
        PeerConnection pc;
        DataChannel dc;
        boolean authorized;
        /** 对方正在对我们说话（对讲中）。 */
        boolean talkActive;
        final boolean wantsCamera;      // id 后缀 _c 表示「班级监控」
        boolean micAdded;
        int retries;                 // 通道没开时重建次数（最多 1 次，防止死循环）
        final long created = System.currentTimeMillis();

        Peer(String id, String name) {
            this.id = id;
            this.name = name;
            this.wantsCamera = id != null && id.endsWith("_c");
        }

        boolean channelOpen() {
            return dc != null && dc.state() == DataChannel.State.OPEN;
        }

        JSONObject info() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("authorized", authorized);
                o.put("channel", channelOpen());
                JSONObject media = new JSONObject();
                media.put("screen", !wantsCamera);
                media.put("camera", wantsCamera);
                media.put("mic", micAdded);
                media.put("talk", talkActive);
                o.put("media", media);
            } catch (Exception ignored) {
            }
            return o;
        }
    }

    private void createPeer(final String viewerId, final String name) {
        createPeer(viewerId, name, 0);
    }

    private void createPeer(final String viewerId, final String name, final int retries) {
        if (viewerId == null || viewerId.length() == 0) {
            return;
        }
        if (Pin.get(ctx).blocked()) {
            Store.get(ctx).log("p2p.reject", "外部访问已关闭，拒绝新设备：" + name);
            return;
        }
        // 关键：同一个 viewer 在协商期间可能重复发 offer（浏览器自己会重试）。
        // 以前这里无条件 dropPeer 再重建，等于把自己正在协商的那条连接掐掉 →
        // 建了又拆、拆了又建，永远差一口气（表现为「连不上，刷新一下又好」）。
        Peer existing = peers.get(viewerId);
        if (existing != null && existing.pc != null
                && !existing.channelOpen()
                && (System.currentTimeMillis() - existing.created) < 15000L) {
            Store.get(ctx).log("p2p.retry", "协商中，忽略重复 offer：" + viewerId);
            return;
        }
        dropPeer(viewerId);
        ensureIce(new Runnable() {
            @Override
            public void run() {
                doCreatePeer(viewerId, name, retries);
            }
        });
    }

    private void doCreatePeer(String viewerId, String name, int retries) {
        if (factory == null) {
            return;
        }
        try {
            PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(iceServers);
            cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            cfg.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
            final Peer peer = new Peer(viewerId, name);
            peer.retries = retries;
            peer.pc = factory.createPeerConnection(cfg, new PeerObserver(peer));
            if (peer.pc == null) {
                error = "PeerConnection 创建失败";
                return;
            }
            // 麦克风**不自动开**。
            // 以前建 peer 就 addTrack(麦克风)，于是手机一有连接就持续采集；
            // 这台设备（MTK 平台）的音频通路一旦打开，麦克风信号会被串到扬声器上，
            // 表现就是「软件一启动就自己回环/啸叫」。
            // 现在改成按需开启：网页点「听教室声音」「开始对讲」时通过 media.set 请求。
            if (Cfg.get(ctx).bool("mic_auto_on")) {
                AudioTrack mic = ensureMicTrack();
                if (mic != null) {
                    RtpSender sender = peer.pc.addTrack(mic, Collections.singletonList("ccstream"));
                    if (sender != null) {
                        peer.micAdded = true;
                    }
                }
            }
            DataChannel.Init init = new DataChannel.Init();
            init.ordered = true;
            peer.dc = peer.pc.createDataChannel("cc", init);
            attachChannel(peer);

            peer.pc.createOffer(new CreateSdpObserver() {
                @Override
                public void onCreateSuccess(SessionDescription sdp) {
                    Peer p = peer;
                    if (p.pc == null) {
                        return;
                    }
                    p.pc.setLocalDescription(new SimpleSdpObserver(), sdp);
                    try {
                        JSONObject out = new JSONObject();
                        out.put("type", "offer");
                        out.put("to", p.id);
                        JSONObject s = new JSONObject();
                        s.put("type", "offer");
                        s.put("sdp", sdp.description);
                        out.put("sdp", s);
                        sendSignal(out);
                    } catch (Exception ignored) {
                    }
                }
            }, mediaConstraints());

            Long exp = authCache.get(viewerId);
            if (exp != null && exp > System.currentTimeMillis()) {
                peer.authorized = true;      // 30 分钟内重连：沿用上次的授权
            }
            peers.put(viewerId, peer);
            Store.get(ctx).log("p2p.peer", "新设备接入：" + (name == null || name.length() == 0
                    ? viewerId : name));
            watchPeer(peer);
        } catch (Throwable e) {
            error = "建连失败：" + e.getMessage();
            Log.w(TAG, error, e);
        }
    }

    /**
     * 看门狗：offer 发出去 6 秒还没建起数据通道，就重建一次。
     *
     * <p>实测（见 docs/协议验证.md）：观众刚接入的一瞬间就发 offer，
     * 信令服务器偶尔会把这一帧丢掉（101 响应还没完全落地）。
     * 重建一次比干等 20 秒超时好得多，只重试一次，不会打转。
     */
    private void watchPeer(final Peer peer) {
        if (ctrl == null) {
            return;
        }
        ctrl.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running) {
                    return;
                }
                Peer cur = peers.get(peer.id);
                if (cur != peer) {
                    return;                     // 已经换过连接了
                }
                if (peer.channelOpen() || peer.authorized) {
                    return;                     // 正常连上
                }
                if (peer.retries >= 8) {
                    Store.get(ctx).log("p2p.retry", "通道重建 8 次仍未建立，放弃：" + peer.id);
                    return;
                }
                Store.get(ctx).log("p2p.retry", "通道 6 秒未建立，重发 offer：" + peer.id);
                dropPeer(peer.id);
                createPeer(peer.id, peer.name, peer.retries + 1);
            }
        }, 6000);
    }

    private void attachChannel(final Peer peer) {
        if (peer.dc == null) {
            return;
        }
        peer.dc.registerObserver(new DataChannel.Observer() {
            @Override
            public void onBufferedAmountChange(long l) {
            }

            @Override
            public void onStateChange() {
                DataChannel dc = peer.dc;
                if (dc != null && dc.state() == DataChannel.State.OPEN) {
                    Store.get(ctx).log("p2p.channel", "数据通道已建立：" + peer.id);
                }
            }

            @Override
            public void onMessage(DataChannel.Buffer buffer) {
                if (buffer == null || buffer.binary) {
                    return;
                }
                try {
                    byte[] data = new byte[buffer.data.remaining()];
                    buffer.data.get(data);
                    final JSONObject req = Json.parse(new String(data, "UTF-8"));
                    worker.execute(new Runnable() {
                        @Override
                        public void run() {
                            onRpc(peer, req);
                        }
                    });
                } catch (Throwable e) {
                    Log.w(TAG, "数据通道消息解析失败", e);
                }
            }
        });
    }

    private final class PeerObserver implements PeerConnection.Observer {
        private final Peer peer;

        PeerObserver(Peer peer) {
            this.peer = peer;
        }

        @Override
        public void onSignalingChange(PeerConnection.SignalingState signalingState) {
        }

        @Override
        public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            if (state == PeerConnection.IceConnectionState.FAILED
                    || state == PeerConnection.IceConnectionState.CLOSED) {
                Store.get(ctx).log("p2p.peer", peer.id + " ICE " + state);
                if (state == PeerConnection.IceConnectionState.CLOSED) {
                    dropPeer(peer.id);
                    return;
                }
                // FAILED：别干等超时，2 秒后立刻重建一次
                if (ctrl != null && running && peer.retries < 8) {
                    ctrl.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (running && peers.get(peer.id) == peer) {
                                dropPeer(peer.id);
                                createPeer(peer.id, peer.name, peer.retries + 1);
                            }
                        }
                    }, 2000);
                }
            }
        }

        @Override
        public void onIceConnectionReceivingChange(boolean b) {
        }

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState iceGatheringState) {
        }

        @Override
        public void onIceCandidate(IceCandidate candidate) {
                    try {
                        String c = candidate == null ? "" : candidate.sdp;
                        Store.get(ctx).log("p2p.ice", "本机候选：" + (c == null ? "" : c.substring(0, Math.min(80, c.length()))));
                    } catch (Throwable ignored) {
                    }
            if (candidate == null) {
                return;
            }
            try {
                JSONObject out = new JSONObject();
                out.put("type", "ice");
                out.put("to", peer.id);
                JSONObject c = new JSONObject();
                c.put("candidate", candidate.sdp);
                c.put("sdpMid", candidate.sdpMid);
                c.put("sdpMLineIndex", candidate.sdpMLineIndex);
                out.put("candidate", c);
                sendSignal(out);
            } catch (Exception ignored) {
            }
        }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] iceCandidates) {
        }

        @Override
        public void onAddStream(MediaStream mediaStream) {
        }

        @Override
        public void onRemoveStream(MediaStream mediaStream) {
        }

        @Override
        public void onDataChannel(DataChannel dataChannel) {
            // 观众主动开通道的情况：也接上
            if (dataChannel != null && peer.dc == null) {
                peer.dc = dataChannel;
                attachChannel(peer);
            }
        }

        @Override
        public void onRenegotiationNeeded() {
        }

        @Override
        public void onAddTrack(RtpReceiver receiver, MediaStream[] mediaStreams) {
            // 对讲：远端（浏览器）把它的麦克风推过来，手机从扬声器放出来。
            // 关键：这里**绝不能**打开手机自己的麦克风 ——
            // 手机把浏览器的声音放出来、麦克风又收回去上传给浏览器，就是死循环（回环）。
            if (receiver != null && receiver.track() != null
                    && "audio".equals(receiver.track().kind())) {
                peer.talkActive = true;
                Store.get(ctx).log("p2p.talk", "对讲开始：" + peer.id);
                setMicMuted(true);           // 对讲时手机只听不说
                preparePlayout();            // 解除媒体流静音 + 把音量拉起来，否则「对讲了没声音」
                try {
                    // 同时把本机播报停下：不然两个声音混在一起
                    Speaker.get(ctx).pauseForTalk();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void dropPeer(String viewerId) {
        Peer p = peers.remove(viewerId);
        if (p == null) {
            return;
        }
        try {
            if (p.dc != null) {
                p.dc.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (p.pc != null) {
                p.pc.close();
                p.pc.dispose();
            }
        } catch (Exception ignored) {
        }
        setMicMuted(true);                   // 设备离开 → 关麦
        try {
            Speaker.get(ctx).resumeAfterTalk();
        } catch (Throwable ignored) {
        }
        Store.get(ctx).log("p2p.peer", "设备离开：" + viewerId);
    }

    private void closeAllPeers() {
        List<String> ids;
        synchronized (peers) {
            ids = new ArrayList<String>(peers.keySet());
        }
        for (String id : ids) {
            dropPeer(id);
        }
    }

    // ============================================================== ICE 列表
    private void ensureIce(final Runnable then) {
        if (!iceServers.isEmpty()) {
            then.run();
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    SignalApi api = new SignalApi(Cfg.get(ctx).str("signal_url"));
                    JSONObject r = api.iceServers();
                    JSONArray arr = r.optJSONArray("iceServers");
                    if (arr == null || arr.length() == 0) {
                        arr = new JSONArray();
                        JSONObject s = new JSONObject();
                        s.put("urls", new JSONArray(Collections.singletonList("stun:stun.cloudflare.com:3478")));
                        arr.put(s);
                    }
                    List<PeerConnection.IceServer> list = new ArrayList<PeerConnection.IceServer>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject s = arr.optJSONObject(i);
                        if (s == null) {
                            continue;
                        }
                        Object urls = s.opt("urls");
                        List<String> us = new ArrayList<String>();
                        if (urls instanceof JSONArray) {
                            JSONArray ua = (JSONArray) urls;
                            for (int j = 0; j < ua.length(); j++) {
                                us.add(ua.optString(j));
                            }
                        } else if (urls != null) {
                            us.add(String.valueOf(urls));
                        }
                        if (us.isEmpty()) {
                            continue;
                        }
                        PeerConnection.IceServer.Builder b =
                                PeerConnection.IceServer.builder(us);
                        if (s.optString("username").length() > 0) {
                            b.setUsername(s.optString("username"));
                            b.setPassword(s.optString("credential"));
                        }
                        list.add(b.createIceServer());
                    }
                    if (list.isEmpty()) {
                        list.add(PeerConnection.IceServer
                                .builder("stun:stun.cloudflare.com:3478").createIceServer());
                    }
                    iceServers = list;
                } catch (Throwable e) {
                    Log.w(TAG, "取 ICE 配置失败，用默认 STUN", e);
                    iceServers = Collections.singletonList(PeerConnection.IceServer
                            .builder("stun:stun.cloudflare.com:3478").createIceServer());
                }
                then.run();
            }
        });
    }

    // ================================================================== RPC
    private void onRpc(Peer peer, JSONObject req) {
        String kind = req.optString("t", "rpc");
        Object reqId = req.opt("id");

        if ("ping".equals(kind)) {
            JSONObject pong = new JSONObject();
            try {
                pong.put("t", "pong");
                pong.put("ts", req.opt("ts"));
            } catch (Exception ignored) {
            }
            sendJson(peer, pong);
            return;
        }

        String cmd = req.optString("cmd", "");
        JSONObject payload = req.optJSONObject("payload");
        if (payload == null) {
            payload = new JSONObject();
        }
        if ("auth".equals(kind)) {
            cmd = "auth.login";
            payload = Json.parse("{\"pin\":\"" + req.optString("pin", "") + "\"}");
        }

        if (Pin.get(ctx).blocked()) {
            sendErr(peer, reqId, "external_blocked", "外部访问已关闭，请到设备本机重新开启");
            return;
        }
        if (!ALLOWED_BEFORE_AUTH.contains(cmd) && !peer.authorized) {
            sendErr(peer, reqId, "need_login", "需要先输入 PIN 码");
            return;
        }

        // 媒体开关要带 peer 状态，单独处理
        if ("media.state".equals(cmd)) {
            JSONObject o = new JSONObject();
            try {
                JSONObject media = new JSONObject();
                media.put("screen", !peer.wantsCamera);
                media.put("camera", peer.wantsCamera);
                media.put("mic", peer.micAdded);
                media.put("talk", peer.talkActive);
                o.put("media", media);
            } catch (Exception ignored) {
            }
            sendOk(peer, reqId, o);
            return;
        }
        if ("media.set".equals(cmd)) {
            // 麦克风**必须显式要求**才开。
            // 以前这里默认 true，于是网页一连上（监控模式也会带 camera=true），
            // 手机麦克风就一直采集上行；而手机又把收到的远端音频从扬声器放出来，
            // 浏览器再放、麦克风再收 —— 形成**声音回环**（一开软件就啸叫）。
            boolean wantMic = payload.optBoolean("mic", false);
            try {
                // 记住这次的意图（网页「麦克风开/关」状态要一致）
                try {
                    java.util.Map<String, Object> patch = new java.util.HashMap<String, Object>();
                    patch.put("mic_enabled", wantMic);
                    Cfg.get(ctx).update(patch);
                } catch (Throwable ignored) {
                }
                if (wantMic) {
                    addMicToPeer(peer);
                }
                // 要开麦：打开轨；不要开麦：**真正停掉采集**。
                // 注意：AudioTrack.setEnabled(false) 只是「不发包」，底层录音硬件还在跑
                // （ADM 看到有 AudioSource 就会开麦）—— 那正是「麦克风一旦打开就关不掉」
                // 以及设备音频通路自激（回环）的原因。所以关麦要把轨道摘掉、释放音频源。
                if (wantMic) {
                    setMicMuted(false);
                } else {
                    stopMicCapture();
                }
                JSONObject o = new JSONObject();
                JSONObject media = new JSONObject();
                media.put("screen", !peer.wantsCamera);
                media.put("camera", peer.wantsCamera);
                media.put("mic", wantMic);
                media.put("talk", peer.talkActive);
                o.put("media", media);
                sendOk(peer, reqId, o);
            } catch (Exception e) {
                sendErr(peer, reqId, "internal", "切换麦克风失败：" + e.getMessage());
            }
            return;
        }

        try {
            JSONObject data = com.xiaoli.xhzx.classcaller.Core.api(ctx).dispatch(cmd, payload, false);
            if ("auth.login".equals(cmd)) {
                peer.authorized = true;
                authCache.put(peer.id, System.currentTimeMillis() + AUTH_TTL_MS);
                Store.get(ctx).log("p2p.auth", "设备已通过 PIN："
                        + (peer.name == null || peer.name.length() == 0 ? peer.id : peer.name));
            }
            sendOk(peer, reqId, data);
        } catch (ApiError e) {
            sendErr(peer, reqId, e.code, e.getMessage());
        } catch (Throwable e) {
            sendErr(peer, reqId, "internal", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void sendOk(Peer peer, Object reqId, JSONObject data) {
        JSONObject o = new JSONObject();
        try {
            o.put("t", "rpc-res");
            o.put("id", reqId == null ? JSONObject.NULL : reqId);
            o.put("ok", true);
            o.put("data", data == null ? new JSONObject() : data);
        } catch (Exception ignored) {
        }
        sendJson(peer, o);
    }

    private void sendErr(Peer peer, Object reqId, String code, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("t", "rpc-res");
            o.put("id", reqId == null ? JSONObject.NULL : reqId);
            o.put("ok", false);
            o.put("code", code);
            o.put("error", message);
        } catch (Exception ignored) {
        }
        sendJson(peer, o);
    }

    private void sendJson(Peer peer, JSONObject obj) {
        DataChannel dc = peer == null ? null : peer.dc;
        if (dc == null || dc.state() != DataChannel.State.OPEN) {
            return;
        }
        try {
            dc.send(new DataChannel.Buffer(
                    ByteBuffer.wrap(obj.toString().getBytes("UTF-8")), false));
        } catch (Exception ignored) {
        }
    }

    // =============================================================== SDP 回调
    private static class SimpleSdpObserver implements SdpObserver {
        @Override
        public void onCreateSuccess(SessionDescription sessionDescription) {
        }

        @Override
        public void onSetSuccess() {
            Log.d(TAG, "sdp set ok");
        }

        @Override
        public void onCreateFailure(String s) {
            Log.w(TAG, "sdp create failure: " + s);
        }

        @Override
        public void onSetFailure(String s) {
            Log.w(TAG, "sdp set failure: " + s);
        }
    }

    private abstract static class CreateSdpObserver implements SdpObserver {
        @Override
        public void onSetSuccess() {
            Log.d(TAG, "sdp set ok");
        }

        @Override
        public void onCreateFailure(String s) {
            Log.w(TAG, "sdp create failure: " + s);
        }

        @Override
        public void onSetFailure(String s) {
            Log.w(TAG, "sdp set failure: " + s);
        }
    }
}
