package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.graphics.ImageFormat;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaRecorder;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 录制引擎：常开环形缓冲 + 事件定格。
 *
 * <h3>为什么这么设计</h3>
 * <ul>
 *   <li><b>数据源</b>：直接从 {@link Cameras.Live} 的 NV21 预览帧取，不碰 WebRTC。
 *       监控页本来就是"常驻抓帧"，录制复用它，不额外开摄像头（很多机器开不了第二路）。</li>
 *   <li><b>分段</b>：每 {@code segSec} 秒切一个独立 MP4（只在关键帧处切）。
 *       进程被杀时最多丢当前那一段，已封口的段完好——这比"一个大文件"安全得多。</li>
 *   <li><b>环形</b>：只保留最近 {@code preSec} 秒的段，超出的按时间删最老。
 *       写入走内核 page cache（内存映射等价效果），所以"内存里 3 分钟"和"磁盘上 3 分钟"是一回事，
 *       但进程被杀后数据还在。</li>
 *   <li><b>事件</b>：触发时把 [t-pre, t+post] 覆盖到的段标记为"锁定"，po停后合并成一个成品 MP4。</li>
 * </ul>
 *
 * <p>所有方法都可以从任意线程调用，内部串行化到自己的 HandlerThread。
 */
public final class Rec {

    private static final String TAG = "CcRec";

    /** 环形缓冲默认保留秒数（事件前窗口）。 */
    public static final int DEFAULT_PRE_SEC = 180;
    /** 事件后继续录的秒数。 */
    public static final int DEFAULT_POST_SEC = 180;

    private static Rec instance;

    private final Context ctx;
    private final HandlerThread thread;
    private final Handler handler;

    private volatile boolean running = false;
    private volatile boolean enabled = false;

    private MediaCodec encoder;
    private MediaMuxer muxer;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private File curSeg;
    private long curSegStart = 0;
    private MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    // ---- 音频（AAC）：录音与"异常声响"检测共用同一路 AudioRecord，避免抢麦 ----
    private AudioRecord aRec;
    /** 网页「听教室声音 / 对讲」占用麦克风期间，录制这边暂停读音频（避免两路录音互抢→native 崩） */
    private volatile boolean aPaused = false;
    private MediaCodec aEnc;
    private MediaFormat aFmt;
    private Thread aThread;
    private volatile boolean aRunning = false;
    private int aTrack = -1;
    private long aLastPtsUs = 0;
    private final MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
    private double aBaseline = 0;
    private long aLastSoundFire = 0;
    private long aRebaseAt = 0;
    private long aStartAt = 0;
    private int soundThreshold = 70;

    private int width = 0;
    private int height = 0;
    private int fps;
    private int bitrate;
    private int segSec;
    private String profile = "720p";
    private int keepHours = 24;
    private int preSec = DEFAULT_PRE_SEC;
    private int postSec = DEFAULT_POST_SEC;

    /** 当前段与环形窗口内的段（按 startMs 升序）。 */
    private final List<Seg> segs = Collections.synchronizedList(new ArrayList<Seg>());

    /** 正在等待"事后窗口"结束的事件。 */
    private final List<Event> pending = Collections.synchronizedList(new ArrayList<Event>());

    private byte[] nv12;          // 复用的转换缓冲
    private long frameCount = 0;
    /** 诊断：排队进编码器 / 拿不到输入缓冲 / 编码器出帧 的计数 */
    private volatile long encQueued = 0, encNoBuf = 0, encOut = 0, encWritten = 0;
    private long encFrameIndex = 0;
    private volatile long tapCount = 0;
    private volatile String camError = "";
    private long lastVideoPtsUs = 0;
    /** 本段允许写入的最小 pts：切段时把更早的缓冲丢掉，否则时间戳倒退会让 MediaMuxer 报错。 */
    private long segMinPtsUs = 0;
    /** 视频 PTS 的统一基准（跨分段不重置，否则新段会丢弃所有帧） */
    private long ptsEpoch = 0;
    /** 本段第一个样本的 PTS（写入时减掉，让每段都从 0 开始） */
    private long segPtsBase = -1;
    /** 本段第一个音频包的 PTS（音频同样按段归零） */
    private long segABase = -1;
    /** 是否已经为本分钟的切点要过关键帧 */
    private boolean syncRequested = false;
    /** MediaMuxer 不是线程安全的：音频线程和视频线程都要经这把锁写。 */
    private final Object muxLock = new Object();
    private long segSamples = 0;
    private int vErrLog = 0;
    private int aErrLog = 0;

    // 帧缓冲池：最多 3 帧在途，超过就丢帧（宁可掉帧也不要无限堆积内存）
    private final List<byte[]> framePool = new java.util.ArrayList<byte[]>();
    private volatile int framesInFlight = 0;
    private static final int MAX_IN_FLIGHT = 3;
    private long lastFrameAt = 0;
    private String lastError = "";

    private final SoundLevel sound = new SoundLevel();

    private File ringDir;
    private File eventDir;
    private File lessonDir;

    private Rec(Context c) {
        this.ctx = c.getApplicationContext();
        applyRecParams();     // 清晰度档位 → 分辨率/码率/帧率/事故窗口
        this.thread = new HandlerThread("cc-rec");
        this.thread.start();
        this.handler = new Handler(this.thread.getLooper());
        this.ringDir = dir("ring");
        this.eventDir = dir("events");
        this.lessonDir = dir("lessons");
        restoreRing();
    }

    /**
     * 进程重启后把磁盘上已有的分段接回 segs。
     *
     * <p>以前 segs 只在内存里：一重启就变空，接着 pruneRing 会把 ringDir 里的文件当
     * "孤儿"全删掉 —— 表现就是"重启后录像全没了"。
     */
    private void restoreRing() {
        try {
            File[] all = ringDir.listFiles();
            if (all == null) {
                return;
            }
            java.text.SimpleDateFormat fmt =
                    new java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US);
            List<Seg> found = new ArrayList<Seg>();
            for (File f : all) {
                String nm = f.getName();
                if (!nm.startsWith("ring_") || !nm.endsWith(".mp4")) {
                    continue;
                }
                String stamp = nm.substring(5, nm.length() - 4);
                try {
                    long t0 = fmt.parse(stamp).getTime();
                    Seg s = new Seg(f, t0);
                    s.endMs = Math.max(f.lastModified(), t0);
                    found.add(s);
                } catch (Throwable ignored) {
                }
            }
            Collections.sort(found, new Comparator<Seg>() {
                @Override
                public int compare(Seg a, Seg b) {
                    return Long.compare(a.startMs, b.startMs);
                }
            });
            synchronized (segs) {
                segs.clear();
                segs.addAll(found);
            }
            if (!found.isEmpty()) {
                Store.get().log("rec", "启动恢复环形成片 " + found.size() + " 段");
            }
        } catch (Throwable e) {
            Store.get().log("rec", "恢复环形成片失败：" + e.getMessage());
        }
    }

    public static synchronized Rec get(Context c) {
        if (instance == null) {
            instance = new Rec(c);
        }
        return instance;
    }

    public static synchronized Rec get() {
        return instance;
    }

    /** 允许 0 的整数读取（比如"事故后 0 分钟"）。 */
    private int cfgIntZ(String key, int def) {
        try {
            return Cfg.get(ctx).num(key);
        } catch (Throwable e) {
            return def;
        }
    }

    private int cfgInt(String key, int def) {
        try {
            int v = Cfg.get(ctx).num(key);
            return v > 0 ? v : def;
        } catch (Throwable e) {
            return def;
        }
    }

    private boolean cfgBool(String key, boolean def) {
        try {
            return Cfg.get(ctx).bool(key);
        } catch (Throwable e) {
            return def;
        }
    }

    private File dir(String name) {
        File base = new File(ctx.getFilesDir(), "rec/" + name);
        if (!base.exists()) {
            base.mkdirs();
        }
        return base;
    }

    // ------------------------------------------------------------------ 生命周期

    /** 启动录制引擎（幂等）。是否真正开始编码取决于配置项 rec_on。 */
    /** 采集期间需要前台服务（带 camera 类型），否则 App 一到后台系统就把摄像头掐了。 */
    private void ensureForeground() {
        try {
            AudioKeepAlive.start(ctx);
        } catch (Throwable e) {
            Store.get().log("rec", "启动前台服务失败：" + e.getMessage());
        }
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        enabled = cfgBool("rec_on", false);
        // 先做一次开机对账：上次是不是异常退出
        handler.post(new Runnable() {
            @Override
            public void run() {
                reconcileOnBoot();
                pruneRing();
                applySensitivity();
                if (enabled) {
                    startSensors();
                }
                scheduleHeartbeat();
            }
        });
        Log.i(TAG, "rec engine started, enabled=" + enabled);
    }

    public void stop() {
        running = false;
        handler.post(new Runnable() {
            @Override
            public void run() {
                closeEncoder();
                stopAudio();
            }
        });
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String lastError() {
        return lastError;
    }

    /** 开关录制（写到配置里，供设置页调用）。 */
    /** 是否开了任意一种事故触发（开了就需要维持缓存）。 */
    public boolean anyIncidentOn() {
        return cfgBool("rec_inc_reset_pwd", true)
                || cfgBool("rec_inc_power", true)
                || cfgBool("rec_inc_background", true)
                || cfgBool("rec_inc_motion", true);
    }

    /** 常规录制是否在"滚动保存"。 */
    public boolean savingContinuous() {
        return cfgBool("rec_on", false);
    }

    /** 按当前配置重新决定"要不要采集"，网页/面板改完开关后调用。 */
    public void applySwitches() {
        boolean want = cfgBool("rec_on", false) || anyIncidentOn();
        setEnabled(want);
    }

    public void setEnabled(final boolean on) {
        if (on) {
            // 空间不足就别开：至少留 2GB 给系统和缓冲
            long free = freeBytes();
            if (free > 0 && free < 2L * 1024 * 1024 * 1024) {
                lastError = "剩余空间不足 2GB，已拒绝开启录制（当前 "
                        + (free / 1024 / 1024) + "MB）";
                Store.get().log("rec", lastError);
                this.enabled = false;
                return;
            }
        }
        this.enabled = on;
        try {
            Cfg.get(ctx).update(new java.util.HashMap<String, Object>() {{
                put("rec_on", on);
            }});
        } catch (Throwable ignored) {
        }
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!on) {
                    closeEncoder();
                    sound.stop();
                    stopAudio();
                } else {
                    applySensitivity();
                    startSensors();
                }
            }
        });
    }

    /** 把设置里的灵敏度应用到检测器。 */
    private void applySensitivity() {
        try {
            Motion.setSensitivity(cfgInt("rec_motion_sensitivity", 1));
            sound.setThreshold(cfgInt("rec_sound_threshold", 70));
        } catch (Throwable ignored) {
        }
    }

    /** 启动各类传感器（声响检测）。 */
    /** 清晰度/帧数改了立即生效（重开预览会话，编码器会按新尺寸重建）。 */
    public void reloadParams() {
        try {
            applyRecParams();
            Cfg c = Cfg.get(ctx);
            Cameras.live().ensure(cfgIntZ("rec_camera", 0), profile, fps);
            Store.get().log("rec", "录制参数已更新：" + profile + " / " + fps + "fps / "
                    + (bitrate / 1000000.0) + "Mbps");
        } catch (Throwable e) {
            Store.get().log("rec", "更新录制参数失败：" + e.getMessage());
        }
    }

    /** 按当前配置开启/关闭声音录制（网页或面板改「录声音」后立即生效）。 */
    public void reloadAudio() {
        if (cfgBool("rec_audio", true)) {
            if (!aRunning) {
                startAudio();
            }
        } else {
            if (aRunning) {
                stopAudio();
                Store.get().log("rec.audio", "已按配置关闭声音录制");
            }
        }
    }

    private void startSensors() {
        // 【关键】摄像头会话平时是"有监控页才开"，录制必须自己把它拉起来，
        // 否则 setPreviewCallback 一次都不回调 → 录出来 0 帧。
        try {
            Cfg c = Cfg.get(ctx);
            Cameras.live().ensure(cfgIntZ("rec_camera", 0), c.str("camera_quality"), fps);
            ensureForeground();
            Store.get().log("rec", "已为录制打开摄像头会话");
        } catch (Throwable e) {
            Store.get().log("rec", "打开摄像头失败：" + e.getMessage());
        }
        // 音频通路同时负责"录声音"和"异常声响检测"，只开一路麦克风
        soundThreshold = cfgInt("rec_sound_threshold", 70);
        if (cfgBool("rec_audio", true)) {
            startAudio();
        } else {
            Store.get().log("rec.audio", "已按配置关闭声音录制");
        }
        if (aRunning) {
            sound.stop();   // 有了统一音频通路，旧的独立检测器让位
        }
    }

    /**
     * 按当前配置刷新录制参数：清晰度档位 → 预览尺寸 + 码率，帧率，事故前后窗口。
     *
     * <p>清晰度保持 4:3（480p=640×480、720p=960×720、1080p=1440×1080），
     * 避免为了 16:9 把画面裁掉一条。
     */
    private void applyRecParams() {
        String prof = cfgStr("rec_profile", "720p");
        this.profile = prof;
        this.fps = Math.max(1, Math.min(30, cfgInt("rec_fps", 10)));
        this.bitrate = bitrateFor(prof);
        this.segSec = Math.max(2, Math.min(30, cfgInt("rec_seg_sec", 5)));
        this.preSec = Math.max(10, cfgInt("rec_pre_min", 3) * 60);
        this.postSec = Math.max(0, cfgIntZ("rec_post_min", 3) * 60);
        this.keepHours = Math.max(1, Math.min(2400, cfgInt("rec_keep_hours", 24)));
    }

    /** 档位 → 目标码率（bps）。数值按教室里"看得清板书"的经验值取。 */
    public static int bitrateFor(String profile) {
        if ("480p".equals(profile)) {
            return 1_200_000;
        }
        if ("1080p".equals(profile)) {
            return 5_000_000;
        }
        return 2_500_000;   // 720p
    }

    /** 档位 → 预览长边（供摄像头选尺寸）。 */
    public static int longSideFor(String profile) {
        if ("480p".equals(profile)) {
            return 640;
        }
        if ("1080p".equals(profile)) {
            return 1440;
        }
        return 960;
    }

    private String cfgStr(String k, String def) {
        try {
            String v = Cfg.get(ctx).str(k);
            return v == null || v.trim().length() == 0 ? def : v.trim();
        } catch (Throwable e) {
            return def;
        }
    }

    // ------------------------------------------------------------------ 帧入口

    /**
     * 摄像头预览帧入口（由 {@link Cameras.Live} 调用）。
     *
     * <p>注意：Camera1 的 {@code data} 是复用数组，必须在我们返回前拷走或编码完，
     * 所以这里立刻转 NV12 并交给编码器（异步编码队列自己会缓冲）。
     */
    public void onFrame(final byte[] nv21, final int w, final int h, final long tsMs) {
        if (!running || !enabled || nv21 == null || w <= 0 || h <= 0) {
            return;
        }
        final long now = System.currentTimeMillis();
        lastFrameAt = now;
        // 【关键】Camera1 的 data 数组是复用的：如果不在这里拷走，
        // 等录制线程真正编码时，内容已经被下一帧覆盖 → 花屏/撕裂。
        byte[] copy = obtainFrameBuf(nv21.length);
        if (copy == null) {
            return;                      // 队列积压，丢帧保实时
        }
        System.arraycopy(nv21, 0, copy, 0, Math.min(nv21.length, copy.length));
        // 帧差检测（便宜，直接在 NV21 上抽样算）；开关关掉就完全不算
        try {
            if (cfgBool("rec_inc_motion", true) && Motion.feed(copy, w, h, tsMs)) {
                trigger("motion");
            }
        } catch (Throwable ignored) {
        }
        // 真正编码放到录制线程，避免阻塞相机回调
        handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    encodeFrame(copy, w, h, tsMs);
                } finally {
                    releaseFrameBuf(copy);
                }
            }
        });
    }

    private byte[] obtainFrameBuf(int size) {
        if (framesInFlight >= MAX_IN_FLIGHT) {
            return null;
        }
        byte[] b = null;
        synchronized (framePool) {
            for (int i = 0; i < framePool.size(); i++) {
                if (framePool.get(i).length >= size) {
                    b = framePool.remove(i);
                    break;
                }
            }
        }
        if (b == null) {
            b = new byte[size];
        }
        framesInFlight++;
        return b;
    }

    private void releaseFrameBuf(byte[] b) {
        framesInFlight--;
        if (b == null) {
            return;
        }
        synchronized (framePool) {
            if (framePool.size() < MAX_IN_FLIGHT + 2) {
                framePool.add(b);
            }
        }
    }

    /** 供 {@link Cameras.Live} 直接调用的静态入口；引擎还没起来时静默忽略。 */
    public static void tapFrame(byte[] nv21, int w, int h, long tsMs) {
        Rec r = instance;
        if (r != null) {
            r.tapCount++;
            r.onFrame(nv21, w, h, tsMs);
        }
    }

    public boolean isRunning() {
        return running;
    }

    // ------------------------------------------------------------------ 合成帧（自测用）

    private volatile boolean synthOn = false;
    private Runnable synthTask;

    /**
     * 合成帧测试源：不依赖摄像头，生成一段会动的测试图案喂给编码器。
     *
     * <p>用途：在**没有摄像头**的模拟器上验证"编码 → 切段 → 合并 → 播放"整条链路，
     * 把最危险的两处（MediaCodec 关键帧切段、MediaExtractor 回读合并）先单独确认掉。
     */
    public void startSynthetic(final int w, final int h) {
        if (synthOn) {
            return;
        }
        if (!enabled) {
            setEnabled(true);
        }
        synthOn = true;
        Synth.reset();
        final long gap = Math.max(40, 1000L / Math.max(1, fps));
        synthTask = new Runnable() {
            @Override
            public void run() {
                if (!synthOn) {
                    return;
                }
                long now = System.currentTimeMillis();
                byte[] frame = Synth.frame(w, h, now);
                onFrame(frame, w, h, now);
                handler.postDelayed(this, gap);
            }
        };
        handler.post(synthTask);
        Store.get().log("rec.test", "合成帧源已启动 " + w + "x" + h + " @" + fps + "fps");
    }

    public void stopSynthetic() {
        synthOn = false;
        synthTask = null;
        Store.get().log("rec.test", "合成帧源已停止");
    }

    public boolean syntheticRunning() {
        return synthOn;
    }

    // ------------------------------------------------------------------ 音频

    /**
     * 启动音频通路：一路 AudioRecord 同时做两件事 ——
     * ① 算 RMS 判断"异常声响"，② 编成 AAC 写进 MP4。
     *
     * <p>以前声响检测是单独一个 AudioRecord，再开一个编码的会抢麦克风，
     * 所以这里合并成一路，谁也别和谁打架。
     */
    private void startAudio() {
        if (aRunning) {
            return;
        }
        try {
            int min = AudioRecord.getMinBufferSize(44100,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) {
                Store.get().log("rec.audio", "本机不支持 44.1k 单声道，跳过音频");
                return;
            }
            aRec = new AudioRecord(MediaRecorder.AudioSource.MIC, 44100,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4);
            if (aRec.getState() != AudioRecord.STATE_INITIALIZED) {
                releaseAudio();
                Store.get().log("rec.audio", "麦克风被占用，本次不录声音");
                return;
            }

            MediaFormat fmt = MediaFormat.createAudioFormat("audio/mp4a-latm", 44100, 1);
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, 64000);
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            aEnc = MediaCodec.createEncoderByType("audio/mp4a-latm");
            aEnc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            aEnc.start();

            aRunning = true;
            aStartAt = System.currentTimeMillis();
            aRebaseAt = 0;
            aBaseline = 0;
            aRec.startRecording();
            aThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    audioLoop();
                }
            }, "cc-rec-audio");
            aThread.setDaemon(true);
            aThread.start();
            Store.get().log("rec.audio", "音频通路已启动（44.1k 单声道 AAC 64kbps）");
        } catch (Throwable e) {
            Store.get().log("rec.audio", "音频启动失败：" + e.getMessage());
            releaseAudio();
        }
    }

    private void audioLoop() {
        byte[] buf = new byte[4410];   // 约 50ms
        short[] sh = new short[4410 / 2];
        while (aRunning) {
            if (aPaused) {
                try {
                    Thread.sleep(120);
                } catch (InterruptedException ignored) {
                }
                continue;
            }
            int n;
            try {
                n = aRec.read(buf, 0, buf.length);
            } catch (Throwable e) {
                if (aPaused) {
                    continue;          // stop() 之后 read 会抛错，这是让麦的正常现象
                }
                break;
            }
            if (n < 0 && aPaused) {
                continue;
            }
            if (n <= 0) {
                continue;
            }
            checkSound(buf, n);
            try {
                feedAudio(buf, n);
            } catch (Throwable e) {
                Log.w(TAG, "音频编码失败", e);
                break;
            }
        }
    }

    /** 用分贝比判断突发声响。 */
    private void checkSound(byte[] pcm, int n) {
        double sum = 0;
        int cnt = n / 2;
        for (int i = 0; i < cnt; i++) {
            int lo = pcm[i * 2] & 0xFF;
            int hi = pcm[i * 2 + 1];
            short v = (short) ((hi << 8) | lo);
            sum += (double) v * v;
        }
        double rms = Math.sqrt(sum / Math.max(1, cnt));
        long now = System.currentTimeMillis();

        if (aBaseline <= 0 || now - aRebaseAt > 8000L) {
            aBaseline = rms > 0 ? rms : 1;
            aRebaseAt = now;
            return;
        }
        double ratio = rms / Math.max(1, aBaseline);
        double need = 3.0 + (soundThreshold / 100.0) * 6.0;
        // 刚启动的 5 秒只用来建立基线，不判定，否则开机瞬间必误报
        boolean settling = now - aStartAt < 5000L;
        // 异常声响触发已在需求里取消（事故录制只有 4 个复选框）。
        // 这里直接关死：老设备 prefs 里 rec_sound_on 可能还是 true，不能靠默认值。
        if (false && cfgBool("rec_sound_on", true)
                && !settling && ratio >= need && now - aLastSoundFire > 60_000L) {
            aLastSoundFire = now;
            aRebaseAt = now;      // 避免自己的报警声把基线顶上去
            Store.get().log("rec.sound", "异常声响：能量为基线 "
                    + String.format(java.util.Locale.US, "%.1f", ratio) + " 倍");
            trigger("sound");
        }
        aBaseline = aBaseline * 0.985 + rms * 0.015;
    }

    private void feedAudio(byte[] pcm, int n) throws Exception {
        int inIdx = aEnc.dequeueInputBuffer(10000);
        if (inIdx >= 0) {
            ByteBuffer in = aEnc.getInputBuffer(inIdx);
            if (in != null) {
                in.clear();
                in.put(pcm, 0, n);
                aEnc.queueInputBuffer(inIdx, 0, n, System.currentTimeMillis() * 1000L, 0);
            }
        }
        drainAudio();
    }

    private void drainAudio() {
        while (true) {
            int outIdx = aEnc.dequeueOutputBuffer(aInfo, 0);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return;
            }
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                aFmt = aEnc.getOutputFormat();
                return;
            }
            if (outIdx < 0) {
                continue;
            }
            encOut++;
            ByteBuffer out = aEnc.getOutputBuffer(outIdx);
            if (out != null && aInfo.size > 0 && muxerStarted && aTrack >= 0 && curSegStart > 0) {
                // 时间戳按"本段第一个音频包"归零（以前用墙钟相减，量纲错乱，
                // 合并后音轨时长会变成几万秒、播放器直接认不出音频）
                if (segABase < 0) {
                    segABase = aInfo.presentationTimeUs;
                }
                long rel = aInfo.presentationTimeUs - segABase;
                if (rel < 0) {
                    rel = 0;
                }
                if (rel <= aLastPtsUs) {
                    rel = aLastPtsUs + 1;
                }
                aLastPtsUs = rel;
                aInfo.presentationTimeUs = rel;
                out.position(aInfo.offset);
                out.limit(aInfo.offset + aInfo.size);
                synchronized (muxLock) {
                    try {
                        if (muxer != null && muxerStarted) {
                            muxer.writeSampleData(aTrack, out, aInfo);
                            segSamples++;
                        }
                    } catch (Throwable we) {
                        if (aErrLog++ < 3) {
                            Log.w(TAG, "AUDIO write fail: track=" + aTrack
                                    + " off=" + aInfo.offset + " size=" + aInfo.size
                                    + " pts=" + aInfo.presentationTimeUs, we);
                        }
                    }
                }
            }
            aEnc.releaseOutputBuffer(outIdx, false);
        }
    }

    /**
     * 网页点「听教室声音 / 对讲」时调用：把录制这路的 AudioRecord 停掉，让 WebRTC 独占麦克风。
     *
     * <p>为什么必须让：录制是常驻的（44.1k 单声道 AAC），WebRTC 再开一路 48k 采集时，
     * EMUI 9 上两路并发会失败——libwebrtc 是 native 层直接 abort（SIGABRT），
     * Java 的 try/catch 拦不住，表现就是「一点听声音 App 就没了」。
     */
    public void pauseAudioForP2p() {
        try {
            if (!aRunning || aRec == null) {
                return;
            }
            aPaused = true;
            try {
                aRec.stop();
            } catch (Throwable ignored) {
            }
            Store.get().log("rec.audio", "网页听/讲中：录制音频暂时让出麦克风");
        } catch (Throwable ignored) {
        }
    }

    /** 网页「听 / 讲」结束：把录制的音频采集接回来。 */
    public void resumeAudioForP2p() {
        try {
            if (!aPaused) {
                return;
            }
            aPaused = false;
            if (aRunning && aRec != null) {
                try {
                    aRec.startRecording();
                } catch (Throwable ignored) {
                }
                aRebaseAt = 0;
                Store.get().log("rec.audio", "网页听/讲结束：录制音频恢复");
            }
        } catch (Throwable ignored) {
        }
    }

    private void stopAudio() {
        aRunning = false;
        Thread th = aThread;
        aThread = null;
        if (th != null) {
            try {
                th.join(600);
            } catch (Throwable ignored) {
            }
        }
        releaseAudio();
    }

    private void releaseAudio() {
        try {
            if (aRec != null) {
                if (aRec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    aRec.stop();
                }
                aRec.release();
            }
        } catch (Throwable ignored) {
        }
        aRec = null;
        try {
            if (aEnc != null) {
                aEnc.stop();
                aEnc.release();
            }
        } catch (Throwable ignored) {
        }
        aEnc = null;
        aFmt = null;
        aTrack = -1;
    }

    // ------------------------------------------------------------------ 编码

    private void ensureEncoder(int w, int h) {
        if (encoder != null && width == w && height == h) {
            return;
        }
        // 分辨率变了：先把当前分段收尾，再换编码器。
        // 否则同一个 mp4 里会混进两种分辨率的帧，合并/播放全乱（曾导致成品只有几帧）。
        if (muxer != null) {
            try {
                closeMuxer();
            } catch (Throwable ignored) {
            }
        }
        closeEncoder();
        try {
            MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", w, h);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1); // 1 秒一个关键帧，便于切段
            encoder = MediaCodec.createEncoderByType("video/avc");
            encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();
            width = w;
            height = h;
            nv12 = new byte[w * h * 3 / 2];
            lastError = "";
            Store.get().log("rec.enc", "编码器就绪 " + w + "x" + h + " @" + fps + "fps " + (bitrate / 1000) + "kbps");
        } catch (Throwable e) {
            lastError = "编码器初始化失败：" + e.getMessage();
            Store.get().log("rec.enc", lastError);
            closeEncoder();
        }
    }

    /** NV21 → NV12：Y 段不变，色度段 UV 互换（只是顺序差，代价很低）。 */
    private void nv21ToNv12(byte[] src, byte[] dst, int w, int h) {
        int ySize = w * h;
        System.arraycopy(src, 0, dst, 0, ySize);
        int n = ySize / 2;
        for (int i = 0; i < n; i += 2) {
            byte v = src[ySize + i];
            byte u = src[ySize + i + 1];
            dst[ySize + i] = u;
            dst[ySize + i + 1] = v;
        }
    }

    private void encodeFrame(byte[] nv21, int w, int h, long tsMs) {
        if (!enabled) {
            return;
        }
        ensureEncoder(w, h);
        if (encoder == null) {
            return;
        }
        try {
            nv21ToNv12(nv21, nv12, w, h);
            int inIdx = encoder.dequeueInputBuffer(10000);
            if (inIdx < 0) {
                encNoBuf++;
            }
            if (inIdx >= 0) {
                ByteBuffer buf = encoder.getInputBuffer(inIdx);
                if (buf != null) {
                    buf.clear();
                    buf.put(nv12);
                    // 时间戳用"相对本段起点"，否则每段 MP4 的起始时间会是 1.7e15 µs 这种离谱值
                    long nowMs = tsMs > 0 ? tsMs : System.currentTimeMillis();
                    // 【关键 1】PTS 用"整个录制会话"的统一时间轴，不能按段重置：
                    //   以前按段重置 + segMinPtsUs 取旧时间轴的大值 → 新段所有帧被当成"上一段"丢弃，
                    //   每段只剩 1~2 帧，播放起来就是静态图。
                    // 【关键 2】PTS 按"帧序号 × 帧间隔"推进，而不是直接用墙钟：
                    //   摄像头帧抖动会让时间戳忽大忽小，MediaMuxer 会判非法把帧丢掉。
                    if (ptsEpoch == 0) {
                        ptsEpoch = nowMs;
                    }
                    // 时间戳必须跟着"真实时钟"走：摄像头实际只有 6~7 帧/秒时，
                    // 如果按"帧序号 × 1/fps"算，视频时间轴会比真实时间短（实测 60 秒的段只有 37 秒），
                    // 合并后就和音频错开了。
                    long stepUs = 1_000_000L / Math.max(1, fps);
                    long ptsUs = Math.max(0, (nowMs - ptsEpoch) * 1000L);
                    encFrameIndex++;
                    if (ptsUs <= lastVideoPtsUs) {
                        ptsUs = lastVideoPtsUs + stepUs;
                    }
                    lastVideoPtsUs = ptsUs;
                    encoder.queueInputBuffer(inIdx, 0, nv12.length, ptsUs, 0);
                    encQueued++;
                }
            }
            drainEncoder(false);
            frameCount++;
        } catch (Throwable e) {
            // 以前这里会 closeEncoder()，结果写失败一次就把编码器拆了、
            // 下一帧重建、格式变更又新建 muxer → 分段疯狂增长。
            if (frameCount % 100 == 0) {
                Log.w(TAG, "编码异常：" + e.getMessage());
            }
            lastError = "编码异常：" + e.getMessage();
        }
    }

    private void drainEncoder(boolean endOfStream) {
        if (encoder == null) {
            return;
        }
        int retries = 0;
        while (true) {
            int outIdx = encoder.dequeueOutputBuffer(info, 0);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) {
                    return;
                }
                if (++retries > 100) {
                    return;
                }
                continue;
            }
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                startMuxer(encoder.getOutputFormat());
                continue;
            }
            if (outIdx < 0) {
                continue;
            }
            ByteBuffer out = encoder.getOutputBuffer(outIdx);
            if (out != null && info.size > 0) {
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                rotateIfNeeded(key, info.presentationTimeUs);
                if (muxer != null && muxerStarted) {
                    synchronized (muxLock) {
                        if (muxer != null && muxerStarted
                                && info.presentationTimeUs >= segMinPtsUs) {
                            out.position(info.offset);
                            out.limit(info.offset + info.size);
                            if (segPtsBase < 0) {
                                segPtsBase = info.presentationTimeUs;
                            }
                            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                            bi.set(info.offset, info.size,
                                    Math.max(0, info.presentationTimeUs - segPtsBase), info.flags);
                            try {
                                muxer.writeSampleData(trackIndex, out, bi);
                                segSamples++;
                                encWritten++;
                            } catch (Throwable we) {
                                if (vErrLog++ < 3) {
                                    Log.w(TAG, "VIDEO write fail: track=" + trackIndex
                                            + " off=" + info.offset + " size=" + info.size
                                            + " pts=" + info.presentationTimeUs, we);
                                }
                                throw we;
                            }
                        }
                    }
                }
            }
            encoder.releaseOutputBuffer(outIdx, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    /**
     * 写入 mp4 的旋转提示（播放器会照着转）。
     *
     * <p>手机横屏用时，摄像头传感器方向不一定是正的，不写提示的话录出来是躺着的。
     * rec_rotate：-1=自动，0/90/180/270=强制。
     */
    private int rotationHint() {
        try {
            int force = cfgIntZ("rec_rotate", -1);
            if (force >= 0 && force <= 270) {
                return force;
            }
            int idx = cfgIntZ("rec_camera", 0);
            android.hardware.Camera.CameraInfo info = new android.hardware.Camera.CameraInfo();
            android.hardware.Camera.getCameraInfo(idx, info);
            int deg = 0;
            android.view.WindowManager wm = (android.view.WindowManager)
                    ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                int r = wm.getDefaultDisplay().getRotation();
                deg = r == android.view.Surface.ROTATION_90 ? 90
                        : r == android.view.Surface.ROTATION_180 ? 180
                        : r == android.view.Surface.ROTATION_270 ? 270 : 0;
            }
            int hint = info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT
                    ? (info.orientation + deg) % 360
                    : (info.orientation - deg + 360) % 360;
            if (cfgBool("rec_rotate_plus180", false)) {
                hint = (hint + 180) % 360;
            }
            return hint;
        } catch (Throwable e) {
            return 0;
        }
    }

    private void startMuxer(MediaFormat outFmt) {
        Seg fresh;
        synchronized (muxLock) {
            try {
                curSeg = newSegFile(ringDir, "ring");
                curSegStart = System.currentTimeMillis();
                // 注意：lastVideoPtsUs 与 ptsEpoch 都不能在这里重置，
                // 否则新段的 PTS 会回到 0，与 segMinPtsUs 冲突（见 encodeFrame 注释）。
                aLastPtsUs = 0;
                segMinPtsUs = 0;
                segPtsBase = -1;
                segABase = -1;
                muxer = new MediaMuxer(curSeg.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                try {
                    muxer.setOrientationHint(rotationHint());
                } catch (Throwable ignored) {
                }
                trackIndex = muxer.addTrack(outFmt);
                aTrack = -1;
                if (aFmt != null && cfgBool("rec_audio", true)) {
                    try {
                        aTrack = muxer.addTrack(aFmt);
                    } catch (Throwable e) {
                        aTrack = -1;
                    }
                }
                muxer.start();
                muxerStarted = true;
                segSamples = 0;
                lastError = "";   // 建段成功就清掉历史错误，避免状态里一直挂着旧文案
                fresh = new Seg(curSeg, curSegStart);
                synchronized (segs) {
                    segs.add(fresh);
                }
            } catch (Throwable e) {
                lastError = "封装器创建失败：" + e.getMessage();
                Store.get().log("rec.mux", lastError);
                muxerStarted = false;
                muxer = null;
                return;
            }
        }
        // 关键：事后窗口（at+post）里新建的段也要锁定，否则"后 3 分钟"根本不会被保存
        long nowMs = System.currentTimeMillis();
        synchronized (pending) {
            for (Event ev : pending) {
                long from = ev.at - ev.preSec * 1000L;
                long to = ev.at + ev.postSec * 1000L;
                if (nowMs >= from && nowMs <= to) {
                    fresh.locked = true;
                    if (fresh.eventId == null) {
                        fresh.eventId = ev.id;
                    }
                    synchronized (ev.segList) {
                        if (!ev.segList.contains(fresh)) {
                            ev.segList.add(fresh);
                        }
                    }
                }
            }
        }
    }

    private void rotateIfNeeded(boolean keyFrame, long ptsUs) {
        if (muxer == null || !muxerStarted) {
            return;
        }
        long nowMs2 = System.currentTimeMillis();
        long ageMs = nowMs2 - curSegStart;
        // 按需求：常规录制"一分钟一个文件，0 秒录到 59 秒"→ 按整分钟对齐切分
        // 不管有没有开"常规录制"（事故缓存同样用这套文件），分段一律按整分钟切
        boolean minuteAligned = true;
        boolean crossedMinute = (nowMs2 / 60_000L) != (curSegStart / 60_000L);
        int target = minuteAligned ? 60 : segSec;
        // 跨过整分钟但当前帧不是关键帧：马上向编码器要一个，切点就不会慢到 1 秒以后
        if (!keyFrame) {
            if (crossedMinute && !syncRequested) {
                syncRequested = true;
                try {
                    android.os.Bundle b = new android.os.Bundle();
                    b.putInt(android.media.MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                    encoder.setParameters(b);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        syncRequested = false;
        if (!crossedMinute && ageMs < target * 1000L) {
            return;
        }
        closeMuxer();
        startMuxer(encoder.getOutputFormat());
        segMinPtsUs = ptsUs;   // 比这一帧更早的缓冲属于上一段，丢弃
    }

    private void closeMuxer() {
        synchronized (muxLock) {
        // 记录本段真实结束时间（Seg.endMs 用它算窗口重叠）
        try {
            synchronized (segs) {
                for (Seg s : segs) {
                    if (s.file == curSeg) {
                        s.endMs = System.currentTimeMillis();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (muxer != null) {
                // 一个样本都没写过时 stop() 会报 -1007，直接 release 就行
                if (muxerStarted && segSamples > 0) {
                    muxer.stop();
                }
                muxer.release();
            }
        } catch (Throwable ignored) {
        }
        segSamples = 0;
        muxer = null;
        muxerStarted = false;
        trackIndex = -1;
        aTrack = -1;
        }
        pruneRing();
    }

    private void closeEncoder() {
        ptsEpoch = 0;          // 编码器换了，时间轴跟着重来
        lastVideoPtsUs = 0;
        segMinPtsUs = 0;
        encFrameIndex = 0;
        try {
            if (encoder != null) {
                try {
                    drainEncoder(true);
                } catch (Throwable ignored) {
                }
                encoder.stop();
                encoder.release();
            }
        } catch (Throwable ignored) {
        }
        encoder = null;
        closeMuxer();
        width = 0;
        height = 0;
    }

    private File newSegFile(File dir, String prefix) {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        return new File(dir, prefix + "_" + stamp + ".mp4");
    }

    // ------------------------------------------------------------------ 环形维护

    private void pruneRing() {
        long keepFrom;
        long nowTs = System.currentTimeMillis();
        if (savingContinuous()) {
            // 常规录制开着：滚动保留最近 keepHours 小时（空间不够时按实际剩余收紧）
            long need = (long) (bitrate / 8.0) * keepHours * 3600L;
            long free = freeBytes();
            long hours = keepHours;
            if (free + dirSize(ringDir) < need) {
                hours = Math.max(1, (long) ((free + dirSize(ringDir)) / ((bitrate / 8.0) * 3600L)));
            }
            keepFrom = nowTs - hours * 3600_000L;
        } else {
            // 只做事故前缓冲：至少留 preSec（事故前 m 分钟）
            keepFrom = nowTs - Math.max(preSec, 180) * 1000L;
        }
        List<Seg> drop = new ArrayList<Seg>();
        synchronized (segs) {
            for (Seg s : segs) {
                if (s.startMs < keepFrom && !s.locked && s.file != curSeg) {
                    drop.add(s);
                }
            }
        }
        for (Seg s : drop) {
            //noinspection ResultOfMethodCallIgnored
            s.file.delete();
            segs.remove(s);
        }
        // 进程重启后，磁盘上还留着上一轮的孤儿文件（不在 segs 里），这里一并清掉
        File[] all = ringDir.listFiles();
        if (all != null) {
            long cut = System.currentTimeMillis() - Math.max(preSec * 1000L, 60_000L) * 2;
            for (File f : all) {
                if ((curSeg != null && f.getName().equals(curSeg.getName()))
                        || !f.getName().endsWith(".mp4")) {
                    continue;
                }
                boolean tracked = false;
                synchronized (segs) {
                    for (Seg s : segs) {
                        // 必须按"文件名"比：ringDir.listFiles() 每次都新建 File 对象，
                        // 用 == 永远不相等 → 所有段都被当成孤儿，超过 6 分钟就删掉，
                        // 于是"常规录制只能存 7-9 个"。
                        if (s.file != null && s.file.getName().equals(f.getName())) {
                            tracked = true;
                            break;
                        }
                    }
                }
                if (!tracked && f.lastModified() < cut) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    // ------------------------------------------------------------------ 事件

    /**
     * 触发一次事故录像。
     *
     * @param type 事件类型，如 {@code power} / {@code sound} / {@code motion} / {@code unlock} / {@code exit}
     * @return 事件 id
     */
    public String trigger(String type) {
        final Event ev = new Event();
        ev.id = "ev_" + System.currentTimeMillis();
        ev.type = type == null ? "unknown" : type;
        ev.at = System.currentTimeMillis();
        // 用最新配置，而不是构造时的快照 —— 否则面板上改了"事后秒数"不生效
        ev.preSec = Math.max(10, cfgInt("rec_pre_min", 3) * 60);
        ev.postSec = Math.max(0, cfgIntZ("rec_post_min", 3) * 60);
        preSec = ev.preSec;
        postSec = ev.postSec;
        pending.add(ev);
        handler.post(new Runnable() {
            @Override
            public void run() {
                markSegments(ev);
            }
        });
        Store.get().log("rec.event", "触发事故录像：" + ev.type);
        return ev.id;
    }

    /** 把 [at-pre, at+post] 覆盖到的段全部锁定。 */
    private void markSegments(Event ev) {
        long from = ev.at - ev.preSec * 1000L;
        long to = ev.at + ev.postSec * 1000L;
        synchronized (segs) {
            for (Seg s : segs) {
                if (s.endMs() >= from && s.startMs <= to) {
                    s.locked = true;
                    s.eventId = ev.id;
                    synchronized (ev.segList) {
                        if (!ev.segList.contains(s)) {
                            ev.segList.add(s);
                        }
                    }
                }
            }
        }
        int marked;
        synchronized (ev.segList) {
            marked = ev.segList.size();
        }
        Store.get().log("rec.event", "已锁定 " + marked + " 段，"
                + ev.postSec + " 秒后合并（" + ev.type + "）");
        // 合并要等"当前正在写的那一段"收尾（没写完的 mp4 没有 moov，会被整段丢掉），
        // 所以要推迟到下一个整分钟边界之后。
        long now0 = System.currentTimeMillis();
        long toMs = ev.at + ev.postSec * 1000L;
        // 要等到"覆盖 to 的那一段"写完之后再合并：取 to 之后的第一个整分钟边界 + 3 秒
        long fireAt = ((toMs + 59_999L) / 60_000L) * 60_000L + 3000L;
        if (fireAt < now0 + 1000L) {
            fireAt = ((now0 / 60_000L) + 1) * 60_000L + 3000L;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                finishEvent(ev);
            }
        }, Math.max(1000L, fireAt - now0));
    }

    /** 事后窗口结束：合并成品，写入事件清单。 */
    private void finishEvent(Event ev) {
        // 不再在这里切段（切段会打乱"整分钟一个文件"），改成合并后按时间精确裁剪：
        // cutRange 会跳过没写完的当前段（它没有 moov，MediaExtractor 会直接报错跳过）。
        // 收尾后再扫一遍，把刚好落在窗口里的那几段补进来（包括刚关掉的那段）
        long from = ev.at - ev.preSec * 1000L;
        long to = ev.at + ev.postSec * 1000L;
        synchronized (segs) {
            for (Seg s : segs) {
                if (s.file == null || !s.file.exists()) {
                    continue;
                }
                if (s.endMs() >= from && s.startMs <= to) {
                    synchronized (ev.segList) {
                        if (!ev.segList.contains(s)) {
                            ev.segList.add(s);
                        }
                    }
                }
            }
        }
        List<Seg> mine = new ArrayList<Seg>();
        // 只认本事件自己记下的分段（不再按 eventId 反查，避免被后来的事件抢走）
        synchronized (ev.segList) {
            for (Seg s : ev.segList) {
                if (s.file != null && s.file.exists()) {
                    mine.add(s);
                }
            }
        }
        Store.get().log("rec.event", "事件收尾：" + ev.type + "，锁定分段 " + mine.size() + " 个");
        if (mine.isEmpty()) {
            pending.remove(ev);
            return;
        }
        Collections.sort(mine, new Comparator<Seg>() {
            @Override
            public int compare(Seg a, Seg b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        String name = "event_" + ev.type + "_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(ev.at)) + ".mp4";
        File out = new File(eventDir, name);
        try {
            Mux.cutRange(mine, out, ev.at - ev.preSec * 1000L, ev.at + ev.postSec * 1000L);
            ev.file = out.getName();
            ev.size = out.length();
            ev.segments = mine.size();
            Store.get().log("rec.event", "事故片段已生成：" + name + "（" + (out.length() / 1024 / 1024)
                    + "MB，" + mine.size() + " 段，应约 " + (ev.preSec + ev.postSec) + " 秒）");
            appendIndex(ev);
        } catch (Throwable e) {
            Store.get().log("rec.event", "合并失败：" + e.getMessage());
        }
        // 解锁并让环形继续回收
        synchronized (segs) {
            for (Seg s : mine) {
                s.locked = false;
                if (ev.id.equals(s.eventId)) {
                    s.eventId = null;
                }
            }
        }
        pending.remove(ev);
    }

    private void appendIndex(Event ev) {
        try {
            File idx = new File(eventDir, "index.jsonl");
            RandomAccessFile f = new RandomAccessFile(idx, "rw");
            f.seek(f.length());
            f.write((ev.toJson().toString() + "\n").getBytes("UTF-8"));
            f.close();
        } catch (Throwable ignored) {
        }
    }

    /** 从事件/录播课索引里删掉一条（删文件后调用，避免列表里留死条目）。 */
    /** 从内存分段表里摘掉一个已删除的分段。 */
    public void forgetSegment(String name) {
        synchronized (segs) {
            for (int i = segs.size() - 1; i >= 0; i--) {
                Seg s = segs.get(i);
                if (s.file != null && s.file.getName().equals(name)) {
                    segs.remove(i);
                }
            }
        }
    }

    /** 清空录制文件（kind: all / event / lesson / ring）。返回删除的文件数。 */
    public int clearFiles(String kind) {
        int n = 0;
        boolean doEvent = "all".equals(kind) || "event".equals(kind);
        boolean doLesson = "all".equals(kind) || "lesson".equals(kind);
        boolean doRing = "all".equals(kind) || "ring".equals(kind);
        if (doEvent) {
            n += wipeDir(eventDir, false);
        }
        if (doLesson) {
            n += wipeDir(lessonDir, false);
        }
        if (doRing) {
            synchronized (segs) {
                for (Seg s : segs) {
                    if (s.file != curSeg) {
                        //noinspection ResultOfMethodCallIgnored
                        s.file.delete();
                    }
                }
                segs.clear();
            }
            n += wipeDir(ringDir, true);
        }
        return n;
    }

    private int wipeDir(File dir, boolean keepCurrent) {
        int n = 0;
        File[] fs = dir.listFiles();
        if (fs == null) {
            return 0;
        }
        for (File f : fs) {
            if (keepCurrent && f == curSeg) {
                continue;
            }
            if (f.isFile() && f.delete()) {
                n++;
            }
        }
        return n;
    }

    public void removeFromIndex(String kind, String name) {
        try {
            File dir = "lesson".equals(kind) ? lessonDir : eventDir;
            File idx = new File(dir, "index.jsonl");
            if (!idx.exists()) {
                return;
            }
            java.util.List<String> keep = new java.util.ArrayList<String>();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(idx), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.trim().length() == 0) {
                    continue;
                }
                if (line.contains("\"" + name + "\"")) {
                    continue;
                }
                keep.add(line);
            }
            br.close();
            java.io.FileWriter fw = new java.io.FileWriter(idx, false);
            for (String k : keep) {
                fw.write(k);
                fw.write("\n");
            }
            fw.close();
        } catch (Throwable e) {
            Store.get().log("rec.del", "更新索引失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 录播课

    private volatile long lessonStartAt = 0;
    private volatile String lessonName = "";

    /** 开始录播课（复用同一条编码管线，只是不参与环形删除）。 */
    /** 录课元信息（结束时写入 lessonDir/index.jsonl）。 */
    private String lessonTeacher = "";
    private String lessonProfile = "";
    private int lessonFps = 10;

    public boolean lessonStart(String name, String teacher, String profile, int fps) {
        lessonTeacher = teacher == null ? "" : teacher.trim();
        lessonProfile = (profile == null || profile.trim().length() == 0)
                ? cfgStr("rec_lesson_profile", "720p") : profile.trim();
        lessonFps = Math.max(1, Math.min(30, fps <= 0 ? cfgInt("rec_lesson_fps", 10) : fps));
        return lessonStart(name);
    }

    public boolean lessonStart(String name) {
        if (lessonStartAt > 0) {
            return false;
        }
        // 空间不足就别开始，免得录到一半写失败
        long need = (long) (bitrate / 8.0) * 3600L;   // 先预留 1 小时
        if (freeBytes() < need) {
            Store.get().log("rec.lesson", "空间不足，拒绝开始录课（需要 " + (need >> 20) + "MB）");
            return false;
        }
        if (!enabled) {
            setEnabled(true);   // 录课必须开录制
        }
        lessonName = (name == null || name.trim().length() == 0)
                ? "录播课" : name.trim();
        // 录课用自己的清晰度/帧数
        try {
            this.profile = lessonProfile;
            this.fps = lessonFps;
            this.bitrate = bitrateFor(lessonProfile);
            Cfg c = Cfg.get(ctx);
            Cameras.live().ensure(cfgIntZ("rec_camera", 0), lessonProfile, lessonFps);
        } catch (Throwable e) {
            Store.get().log("rec.lesson", "切换录课清晰度失败：" + e.getMessage());
        }
        lessonStartAt = System.currentTimeMillis();
        Store.get().log("rec.lesson", "开始录课：" + lessonName
                + "（" + lessonProfile + " / " + lessonFps + "fps）");
        return true;
    }

    /** 结束录播课：把这段时间的段合并成一个归档文件。 */
    public String lessonStop() {
        final long from = lessonStartAt;
        if (from <= 0) {
            return "";
        }
        lessonStartAt = 0;
        final long to = System.currentTimeMillis();
        // 下课时正在写的那一段没有 moov，MediaExtractor 会整段跳过（实测 20 秒的课只出 14 秒）。
        // 下课本就是个天然边界，这里先把它收尾再合并。
        try {
            closeMuxer();
        } catch (Throwable ignored) {
        }
        final List<Seg> mine = new ArrayList<Seg>();
        synchronized (segs) {
            for (Seg s : segs) {
                // 按"重叠"挑段：跨过开课时刻的那一段也要（以前按段起点挑，会把开头漏掉）
                long end = s.endMs > 0 ? s.endMs : s.startMs;
                if (end >= from && s.startMs <= to) {
                    mine.add(s);
                }
            }
        }
        Collections.sort(mine, new Comparator<Seg>() {
            @Override
            public int compare(Seg a, Seg b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        if (mine.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            synchronized (segs) {
                for (Seg s : segs) {
                    sb.append(s.file.getName()).append(":start=").append(s.startMs)
                      .append(",end=").append(s.endMs).append(" ");
                }
            }
            Store.get().log("rec.lesson", "录课结束但没有可用分段 from=" + from + " to=" + to
                    + " 现有段[" + sb + "]");
            return "";
        }
        String safe = lessonName.replaceAll("[\\\\/:*?\"<>|]", "_");
        File out = new File(lessonDir, "lesson_" + safe + "_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(from)) + ".mp4");
        try {
            Mux.cutRange(mine, out, from, to);
            // 元信息落到 lessonDir/index.jsonl，列表里能显示教师/起止时间
            try {
                JSONObject o = new JSONObject();
                o.put("name", out.getName());
                o.put("title", lessonName);
                o.put("teacher", lessonTeacher);
                o.put("start", from);
                o.put("end", to);
                o.put("profile", lessonProfile);
                o.put("fps", lessonFps);
                o.put("size", out.length());
                File idx = new File(lessonDir, "index.jsonl");
                java.io.FileWriter fw = new java.io.FileWriter(idx, true);
                fw.write(o.toString());
                fw.write("\n");
                fw.close();
            } catch (Throwable ignored) {
            }
            Store.get().log("rec.lesson", "录课已归档：" + out.getName()
                    + "（" + (out.length() / 1024 / 1024) + "MB）");
            // 恢复常规录制的清晰度/帧率
            try {
                applyRecParams();
                Cfg c = Cfg.get(ctx);
                Cameras.live().ensure(cfgIntZ("rec_camera", 0), profile, fps);
            } catch (Throwable ignored) {
            }
            return out.getName();
        } catch (Throwable e) {
            Store.get().log("rec.lesson", "录课合并失败：" + e.getMessage());
            return "";
        }
    }

    public boolean lessonRunning() {
        return lessonStartAt > 0;
    }

    /** 列出环形/连续录像的分段（供"常规监控回放"用）。 */
    public JSONArray listSegments(int limit) {
        JSONArray arr = new JSONArray();
        List<Seg> copy;
        synchronized (segs) {
            copy = new ArrayList<Seg>(segs);
        }
        java.util.Collections.sort(copy, new java.util.Comparator<Seg>() {
            @Override
            public int compare(Seg a, Seg b) {
                return Long.compare(b.startMs, a.startMs);   // 新的在前
            }
        });
        int n = 0;
        for (Seg s : copy) {
            if (n++ >= limit) {
                break;
            }
            if (!s.file.exists()) {
                continue;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("name", s.file.getName());
                o.put("size", s.file.length());
                o.put("at", s.startMs);
                o.put("kind", "seg");
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    /** 事故类型的中文标签（列表里显示用）。 */
    static String eventLabel(String ty) {
        if ("reset_pwd".equals(ty)) {
            return "重置密码";
        }
        if ("power".equals(ty)) {
            return "恶意断电";
        }
        if ("background".equals(ty)) {
            return "退到后台";
        }
        if ("motion".equals(ty)) {
            return "画面变化";
        }
        if ("exit".equals(ty)) {
            return "异常退出";
        }
        if ("manual".equals(ty)) {
            return "手动保存";
        }
        if ("sound".equals(ty)) {
            return "异常声响";
        }
        if ("unlock".equals(ty)) {
            return "解除限制";
        }
        return ty == null ? "事故" : ty;
    }

    /** 列出目录里的成品文件（事件或录播课）。 */
    public JSONArray listFiles(boolean lessons) {
        File dir = lessons ? lessonDir : eventDir;
        JSONArray arr = new JSONArray();
        File[] fs = dir.listFiles();
        if (fs == null) {
            return arr;
        }
        List<File> list = new ArrayList<File>();
        for (File f : fs) {
            if (f.getName().endsWith(".mp4")) {
                list.add(f);
            }
        }
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        // 录课的元信息（课程名/教师/起止时间）存在 index.jsonl 里
        java.util.Map<String, JSONObject> meta = lessons ? lessonMeta() : null;
        java.util.Map<String, JSONObject> emeta = lessons ? null : eventMeta();
        for (File f : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("size", f.length());
                o.put("at", f.lastModified());
                o.put("kind", lessons ? "lesson" : "event");
                if (!lessons) {
                    String ty = "manual";
                    String nm2 = f.getName();
                    // 名字形如 event_reset_pwd_20261214_201615.mp4，类型里本身带下划线，
                    // 不能按第一个下划线截（会把 reset_pwd 截成 reset）
                    String[] kinds = {"reset_pwd", "power", "background", "motion",
                            "manual", "exit", "sound", "unlock"};
                    for (String kd : kinds) {
                        if (nm2.startsWith("event_" + kd + "_")) {
                            ty = kd;
                            break;
                        }
                    }
                    o.put("type", ty);
                    o.put("label", eventLabel(ty));
                    // 事故时刻 / 裁剪起点：播放器要拿它算"实际时间"和"距事故发生还有几秒"
                    if (emeta != null && emeta.containsKey(f.getName())) {
                        JSONObject m = emeta.get(f.getName());
                        long iat = m.optLong("at", 0);
                        int pre = m.optInt("preSec", 0);
                        if (iat > 0) {
                            o.put("incident_at", iat);
                            o.put("pre_sec", pre);
                            o.put("clip_start", iat - pre * 1000L);
                        }
                    }
                }
                if (meta != null && meta.containsKey(f.getName())) {
                    JSONObject m = meta.get(f.getName());
                    o.put("title", m.optString("title"));
                    o.put("teacher", m.optString("teacher"));
                    o.put("start", m.optLong("start", f.lastModified()));
                    o.put("end", m.optLong("end", 0));
                    o.put("profile", m.optString("profile"));
                    o.put("fps", m.optInt("fps", 0));
                }
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    /** 读 eventDir/index.jsonl → 文件名 → 元信息（事故时刻 at / preSec / postSec）。 */
    private java.util.Map<String, JSONObject> eventMeta() {
        return readIndexMeta(eventDir);
    }

    /** 读 lessonDir/index.jsonl → 文件名 → 元信息。 */
    private java.util.Map<String, JSONObject> lessonMeta() {
        return readIndexMeta(lessonDir);
    }

    private java.util.Map<String, JSONObject> readIndexMeta(File dir) {
        java.util.Map<String, JSONObject> map = new java.util.HashMap<String, JSONObject>();
        try {
            File idx = new File(dir, "index.jsonl");
            if (!idx.exists()) {
                return map;
            }
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(idx), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0) {
                    continue;
                }
                try {
                    JSONObject o = Json.parse(line);
                    // 录课索引里字段叫 name；事故索引里叫 file
                    String nm = o.optString("name");
                    if (nm == null || nm.length() == 0) {
                        nm = o.optString("file");
                    }
                    if (nm != null && nm.length() > 0) {
                        map.put(nm, o);
                    }
                } catch (Throwable ignored) {
                }
            }
            br.close();
        } catch (Throwable ignored) {
        }
        return map;
    }

    // ------------------------------------------------------------------ 开机对账

    /**
     * 开机对账：读心跳文件，判断上次是不是异常退出/异常断电。
     *
     * <p>心跳每 15 秒写一次 {@code last_alive}。如果"最后心跳"比"本次启动"早了超过 90 秒，
     * 且没有收到过正常关机广播，就判定为异常。
     */
    private void reconcileOnBoot() {
        try {
            File hb = new File(ctx.getFilesDir(), "rec/heartbeat");
            long now = System.currentTimeMillis();
            if (hb.exists()) {
                byte[] raw = new byte[(int) hb.length()];
                RandomAccessFile f = new RandomAccessFile(hb, "r");
                f.readFully(raw);
                f.close();
                String[] parts = new String(raw, "UTF-8").trim().split(",");
                long last = Long.parseLong(parts[0]);
                boolean clean = parts.length > 1 && "clean".equals(parts[1]);
                long gap = now - last;
                if (!clean && gap > 90_000L) {
                    Store.get().log("rec.exit", "检测到异常退出（上次心跳距今 " + (gap / 1000) + " 秒）");
                    trigger("exit");
                }
            }
            writeHeartbeat(false);
        } catch (Throwable e) {
            Log.w(TAG, "对账失败", e);
        }
    }

    /** 每 15 秒写一次心跳；顺带每分钟清一次过期文件。 */
    private void scheduleHeartbeat() {
        final Runnable beat = new Runnable() {
            @Override
            public void run() {
                if (!running) {
                    return;
                }
                writeHeartbeat(false);
                pruneExpired();
                cameraWatchdog();
                handler.postDelayed(this, 15_000L);
            }
        };
        handler.post(beat);
    }

    /**
     * 摄像头看门狗：录制开着但长时间没有新帧，就把预览会话重开一次。
     *
     * <p>实测：开机后偶尔预览回调会停掉（`latest()` 还是旧帧，所以快照看着正常，
     * 但录制一直接不到数据）。这里用"最后收帧时间"判断，超过 15 秒就重开。
     */
    private void cameraWatchdog() {
        if (!enabled) {
            return;
        }
        long last = lastFrameAt;
        long now = System.currentTimeMillis();
        if (last > 0 && now - last < 15_000L) {
            return;
        }
        try {
            Store.get().log("rec.cam", "超过 15 秒没收到画面帧，重开摄像头预览");
            Cameras.live().close();
            // 必须用和录制路径完全相同的参数重开：以前这里用的是 camera_quality（"high"），
            // 而录制用的是清晰度档位（"720p"），两者不相等 → ensure() 每次都判定"参数变了"，
            // 于是每 15 秒关一次再开一次，永远拿不到画面（真机上表现为反复 CONNECT/DISCONNECT）。
            Cameras.live().ensure(cfgIntZ("rec_camera", 0), profile, fps);
            lastFrameAt = now;
        } catch (Throwable e) {
            Store.get().log("rec.cam", "重开摄像头失败：" + e.getMessage());
        }
    }

    /** 按配置的保留天数清理事件片段与录播课。 */
    private void pruneExpired() {
        try {
            int days = cfgInt("rec_event_keep_days", 30);
            if (days > 0) {
                pruneDir(eventDir, days);
            }
            int ldays = cfgInt("rec_lesson_keep_days", 0);
            if (ldays > 0) {
                pruneDir(lessonDir, ldays);
            }
        } catch (Throwable ignored) {
        }
    }

    private void pruneDir(File dir, int days) {
        long cut = System.currentTimeMillis() - days * 24L * 3600_000L;
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            if (f.getName().endsWith(".mp4") && f.lastModified() < cut) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    /** 写心跳。{@code clean=true} 表示正常退出（此时不判定为异常）。 */
    public void writeHeartbeat(final boolean clean) {
        if (!running) {
            return;
        }
        try {
            File hb = new File(ctx.getFilesDir(), "rec/heartbeat");
            String s = System.currentTimeMillis() + "," + (clean ? "clean" : "alive");
            RandomAccessFile f = new RandomAccessFile(hb, "rw");
            f.setLength(0);
            f.write(s.getBytes("UTF-8"));
            f.getFD().sync();
            f.close();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 导出

    /**
     * 把事件/录播课文件导出到手机公共目录（下载文件夹），方便插电脑拷走。
     *
     * <p>API 29+ 用 MediaStore 写进 Movies/班级叫号器；API 21~28 直接写到
     * {@code /sdcard/Download/班级叫号器录像/}。
     *
     * @return 成功时的落盘位置描述
     */
    public String export(String kind, String name) throws Exception {
        File dir = "lesson".equals(kind) ? lessonDir : eventDir;
        File src = new File(dir, name);
        if (!src.exists()) {
            throw new IllegalArgumentException("文件不存在：" + name);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            cv.put(android.provider.MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/班级叫号器");
            android.net.Uri uri = ctx.getContentResolver().insert(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                throw new java.io.IOException("无法在相册里创建文件");
            }
            java.io.OutputStream os = ctx.getContentResolver().openOutputStream(uri);
            java.io.FileInputStream in = new java.io.FileInputStream(src);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
                os.flush();
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            Store.get().log("rec.export", "已导出到相册：Movies/班级叫号器/" + name);
            return "相册/Movies/班级叫号器/" + name;
        }
        File outDir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "班级叫号器录像");
        if (!outDir.exists() && !outDir.mkdirs()) {
            throw new java.io.IOException("无法创建目录：" + outDir);
        }
        File dst = new File(outDir, name);
        java.io.FileInputStream in = new java.io.FileInputStream(src);
        java.io.FileOutputStream os = new java.io.FileOutputStream(dst);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            os.flush();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            try {
                os.close();
            } catch (Throwable ignored) {
            }
        }
        Store.get().log("rec.export", "已导出：" + dst.getAbsolutePath());
        return dst.getAbsolutePath();
    }

    // ------------------------------------------------------------------ 统计

    /** 当前状态（给设置页与网页用）。 */
    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("on", savingContinuous());      // 常规录制开关（是否滚动保存）
            o.put("capturing", enabled);          // 是否在采集（事故缓存也算）
            o.put("running", running);
            o.put("width", width);
            o.put("height", height);
            o.put("fps", fps);
            o.put("bps", bitrate);
            o.put("seg_sec", segSec);
            o.put("pre_sec", preSec);
            o.put("post_sec", postSec);
            o.put("frames", frameCount);
            o.put("enc_queued", encQueued);
            o.put("enc_nobuf", encNoBuf);
            o.put("enc_out", encOut);
            o.put("enc_written", encWritten);
            o.put("taps", tapCount);
            try {
                com.xiaoli.xhzx.classcaller.core.Cameras.Live live =
                        com.xiaoli.xhzx.classcaller.core.Cameras.live();
                o.put("cam_error", live.error());
                o.put("cam_wh", live.width() + "x" + live.height());
            } catch (Throwable ignored) {
            }
            o.put("segs", segs.size());
            o.put("ring_bytes", dirSize(ringDir));
            o.put("events", eventCount());
            o.put("events_bytes", dirSize(eventDir));
            o.put("synthetic", synthOn);
            o.put("last_error", lastError);
            o.put("error", lastError);
            o.put("free_bytes", freeBytes());
            o.put("est", estimate());
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 存储估算：码率 → 每小时/每天占用 → 还能录多久。 */
    public JSONObject estimate() {
        JSONObject o = new JSONObject();
        try {
            long bytesPerSec = bitrate / 8L;
            long perHour = bytesPerSec * 3600L;
            long perDay = perHour * 24L;
            long free = freeBytes();
            o.put("bps", bitrate);
            o.put("bytes_per_hour", perHour);
            o.put("bytes_per_day", perDay);
            o.put("ring_bytes", bytesPerSec * preSec);
            o.put("event_bytes_each", bytesPerSec * (preSec + postSec));
            double days = perDay > 0 ? (free * 0.8) / (double) perDay : 0;
            o.put("days_24h", Math.round(days * 10) / 10.0);
            long need2 = perDay * 2;
            o.put("need_2days", need2);
            o.put("enough_2days", free * 0.8 >= need2);
        } catch (Throwable ignored) {
        }
        return o;
    }

    public long freeBytes() {
        try {
            File f = Environment.getDataDirectory();
            return f.getUsableSpace();
        } catch (Throwable e) {
            return 0;
        }
    }

    private long dirSize(File d) {
        long n = 0;
        File[] fs = d.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile()) {
                    n += f.length();
                }
            }
        }
        return n;
    }

    private int eventCount() {
        File[] fs = eventDir.listFiles();
        if (fs == null) {
            return 0;
        }
        int n = 0;
        for (File f : fs) {
            if (f.getName().endsWith(".mp4")) {
                n++;
            }
        }
        return n;
    }

    /** 事件列表（按时间倒序）。 */
    public JSONArray listEvents() {
        JSONArray arr = new JSONArray();
        File[] fs = eventDir.listFiles();
        if (fs == null) {
            return arr;
        }
        List<File> list = new ArrayList<File>();
        for (File f : fs) {
            if (f.getName().endsWith(".mp4")) {
                list.add(f);
            }
        }
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (File f : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("size", f.length());
                o.put("at", f.lastModified());
                o.put("kind", "event");
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    public File eventDir() {
        return eventDir;
    }

    public File ringDir() {
        return ringDir;
    }

    public File lessonDir() {
        return lessonDir;
    }

    // ------------------------------------------------------------------ 内部类型

    static final class Seg {
        final File file;
        final long startMs;
        volatile boolean locked = false;
        volatile String eventId;

        Seg(File f, long start) {
            this.file = f;
            this.startMs = start;
        }

        volatile long endMs = 0;

        long endMs() {
            return endMs > startMs ? endMs : startMs + 5000;
        }
    }

    static final class Event {
        String id;
        String type;
        long at;
        int preSec;
        int postSec;
        String file;
        long size;
        int segments;
        /** 本次事件真正要合并的分段。
         *  以前靠 Seg.eventId 反查，窗口内再来一次触发就会把标记覆盖掉、
         *  收尾时只剩几段（实测 30 段变 9 段，成品只有 4 秒）。 */
        final java.util.List<Seg> segList = new java.util.ArrayList<Seg>();

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("type", type);
                o.put("at", at);
                o.put("preSec", preSec);
                o.put("postSec", postSec);
                o.put("file", file);
                o.put("size", size);
                o.put("segments", segments);
            } catch (Throwable ignored) {
            }
            return o;
        }
    }
}
