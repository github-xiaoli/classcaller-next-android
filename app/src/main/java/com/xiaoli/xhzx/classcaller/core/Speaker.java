package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 语音播报：提示音 + 叫号语音，单线程排队，避免两句话叠在一起听不清。
 *
 * <p>三条路按可靠程度退让（和桌面对齐）：
 * <ol>
 *   <li>edge-tts 在线自然语音（音质最好，教室有网就用它）；</li>
 *   <li>系统 TTS（离线，手机自带中文语音包）；</li>
 *   <li>实在不行只留横幅文字和记录，叫号流程照样走完。</li>
 * </ol>
 */
public final class Speaker {

    private static final String TAG = "Speaker";

    private static Speaker instance;

    private final Context ctx;
    private final LinkedBlockingQueue<Job> queue = new LinkedBlockingQueue<Job>();
    private Thread worker;
    private volatile boolean busy;

    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private volatile String ttsError = "";

    private ToneGenerator tone;
    private MediaPlayer player;
    /** 系统音量已到顶时再叠加的增益（LoudnessEnhancer，最多约 +20dB）。 */
    private android.media.audiofx.LoudnessEnhancer loudness;
    /** 对讲中：对讲时先不播报，防止声音回环。 */
    private volatile boolean talking = false;

    /** 念到某一句话时回调（让界面横幅和语音同步）。 */
    public interface Listener {
        void onSpeaking(String text);

        void onIdle();
    }

    private volatile Listener listener;

    public static synchronized Speaker get(Context ctx) {
        if (instance == null) {
            instance = new Speaker(ctx.getApplicationContext());
        }
        return instance;
    }

    public static Speaker get() {
        return instance;
    }

    /** 播完一句的回调（主界面用它决定「什么时候显示下一个学号」）。 */
    public interface Done {
        void onDone(String tag);
    }
    /** 开播回调：这一条开始播了，主界面据此把屏幕切到这条叫号。 */
    public interface Started {
        void onStart(String tag);
    }

    private static final java.util.List<Started> starters =
            new java.util.concurrent.CopyOnWriteArrayList<Started>();

    public static void addStartListener(Started s) {
        if (s != null && !starters.contains(s)) {
            starters.add(s);
        }
    }

    public static void removeStartListener(Started s) {
        starters.remove(s);
    }

    private void notifyStart2(String tag) {
        for (Started s : starters) {
            try {
                s.onStart(tag);
            } catch (Throwable ignored) {
            }
        }
    }


    private static final java.util.List<Done> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<Done>();

    public static void addDoneListener(Done d) {
        if (d != null && !listeners.contains(d)) {
            listeners.add(d);
        }
    }

    public static void removeDoneListener(Done d) {
        listeners.remove(d);
    }

    private void notifyDone(String tag) {
        for (Done d : listeners) {
            try {
                d.onDone(tag);
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class Job {
        final String text;
        final boolean prompt;
        final java.util.Map<String, Object> cfg;
        /** 这条播报对应的业务标识，例如 "call:123"。 */
        final String tag;

        Job(String text, boolean prompt, java.util.Map<String, Object> cfg, String tag) {
            this.tag = tag;
            this.text = text;
            this.prompt = prompt;
            this.cfg = cfg;
        }
    }

    private Speaker(Context ctx) {
        this.ctx = ctx;
        try {
            tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
        } catch (Exception e) {
            tone = null;
        }
        tts = new TextToSpeech(ctx, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true;
                    try {
                        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override
                            public void onStart(String utteranceId) {
                            }

                            @Override
                            public void onDone(String utteranceId) {
                                CountDownLatch l = latchOf(utteranceId);
                                if (l != null) {
                                    l.countDown();
                                }
                            }

                            @Override
                            public void onError(String utteranceId) {
                                CountDownLatch l = latchOf(utteranceId);
                                if (l != null) {
                                    l.countDown();
                                }
                            }
                        });
                    } catch (Exception ignored) {
                    }
                } else {
                    ttsError = "系统语音引擎初始化失败（可能没装中文语音包）";
                    Log.w(TAG, ttsError);
                }
            }
        });
    }

    /** 当前正在播的那条（MediaPlayer 路径）的等待闩，stopNow 时提前放掉 */
    private volatile CountDownLatch curLatch;

    private final java.util.Map<String, CountDownLatch> latches =
            new java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>();

    private CountDownLatch latchOf(String id) {
        return latches.remove(id);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public boolean busy() {
        return busy || !queue.isEmpty();
    }

    public String systemError() {
        return ttsReady ? "" : ttsError;
    }

    /** 入队播报。prompt=true 表示先播提示音（叫号场景）。 */
    /**
     * 对讲时暂停播报（避免自己的声音被麦克风收回去形成回环）。
     *
     * <p>对讲结束再 {@link #resumeAfterTalk()} 恢复。
     */
    public void pauseForTalk() {
        talking = true;
        try {
            if (player != null && player.isPlaying()) {
                player.pause();
            }
        } catch (Throwable ignored) {
        }
        try {
            com.xiaoli.xhzx.classcaller.core.Store.get(ctx)
                    .log("tts.talk", "对讲中，暂停播报避免回环");
        } catch (Throwable ignored) {
        }
    }

    /** 对讲结束，恢复播报。 */
    public void resumeAfterTalk() {
        talking = false;
        try {
            com.xiaoli.xhzx.classcaller.core.Store.get(ctx).log("tts.talk", "对讲结束，恢复播报");
        } catch (Throwable ignored) {
        }
    }

    /** 对讲中？（对讲时新来的叫号先不播，避免回环） */
    public boolean isTalking() {
        return talking;
    }

    public void say(String text, boolean prompt) {
        say(text, prompt, "");
    }

    /** @param tag 播完会原样回调给 {@link Done}，例如 "call:123" */
    public void say(String text, boolean prompt, String tag) {
        if (text == null || text.trim().length() == 0) {
            return;
        }
        if (talking) {
            // 对讲中：不播，避免自己被麦克风收回去
            try {
                com.xiaoli.xhzx.classcaller.core.Store.get(ctx)
                        .log("tts.talk", "对讲中，暂不播报：" + text);
            } catch (Throwable ignored) {
            }
            return;
        }
        ensureWorker();
        Job j = new Job(text.trim(), prompt, Cfg.get(ctx).asMap(), tag);
        if (!queue.offer(j)) {
            try {
                queue.poll();
                queue.offer(j);
            } catch (Exception ignored) {
            }
        }
    }

    private void ensureWorker() {
        synchronized (queue) {
            if (worker != null && worker.isAlive()) {
                return;
            }
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "tts");
            worker.setDaemon(true);
            worker.start();
        }
    }

    private void loop() {
        while (true) {
            Job job;
            try {
                job = queue.take();
            } catch (InterruptedException e) {
                return;
            }
            busy = true;
            try {
                run(job);
            } catch (Exception e) {
                Log.w(TAG, "播报失败", e);
            } finally {
                busy = false;
                if (queue.isEmpty() && listener != null) {
                    try {
                        listener.onIdle();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void run(Job job) {
        java.util.Map<String, Object> cfg = job.cfg;
        prepareAudio(cfg);
        if (job.prompt) {
            promptSound(cfg);
        }
        notifyStart2(job.tag);   // 开播 → 屏幕切到这条
        try {
            int times = Math.max(1, Math.min(10, intOf(cfg.get("play_count"), 1)));
            for (int i = 0; i < times; i++) {
                speakOnce(job.text, cfg, i == 0);
            }
        } finally {
            // 必须放 finally：中间抛异常也要通知「播完了」。
            // 以前异常时这里不执行，「正在播音」的标志就永远停在 true，
            // 连带把麦克风轨一直压成 disabled —— 表现为「系统显示在用麦克风，
            // 但浏览器一点声音都收不到」。
            notifyDone(job.tag);
        }
    }

    /**
     * 播报前的音频准备。
     *
     * <p><b>尊重设置</b>：只有勾了「叫号时切换系统音量」才去改音量。
     * 以前这里还有一条「音量太低就临时调到 70%」的兜底，用户明确反馈
     * 「我没设置叫号切换音量，还是被改了」—— 所以现在一律不动音量，
     * 唯一保留的是**解除静音**（静音状态下滑块等于没声，属于故障而非偏好）。
     */
    private void prepareAudio(java.util.Map<String, Object> cfg) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            if (android.os.Build.VERSION.SDK_INT >= 23 && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                Store.get(ctx).log("tts.unmute", "媒体流之前是静音的，已解除");
            }
            if (boolOf(cfg.get("volume_enabled"))) {
                setMusicVolume(ctx, intOf(cfg.get("volume"), 100));
            }
        } catch (Throwable ignored) {
        }
    }

    private void speakOnce(String text, java.util.Map<String, Object> cfg, boolean notify) {
        String engine = strOf(cfg.get("tts_engine"), "auto");
        String voice = strOf(cfg.get("tts_voice"), "");
        int rate = intOf(cfg.get("tts_rate"), 0);

        boolean wantEdge = "auto".equals(engine) || "edge".equals(engine)
                || (voice != null && voice.startsWith("edge:"));
        if (wantEdge) {
            File mp3 = null;
            try {
                mp3 = EdgeTts.synth(ctx, text, voice, rate);
            } catch (Exception e) {
                Log.w(TAG, "在线合成异常", e);
            }
            if (mp3 != null) {
                Store.get(ctx).log("tts.engine", "语音通道=" + EdgeTts.lastEngine + "（" + (mp3.length() / 1024) + " KB）");
                if (notify) {
                    notifyStart(text);
                }
                if (playFile(mp3)) {
                    return;
                }
                Store.get(ctx).log("tts.edge", "在线语音播放失败，改用系统语音");
            } else {
                Store.get(ctx).log("tts.edge", "在线语音合成失败（没网/被墙/接口变了），改用系统语音");
            }
        }
        // 离线：系统 TTS
        if (notify) {
            notifyStart(text);
        }
        speakSystem(text, voice, rate);
    }

    private void notifyStart(String text) {
        Store.get(ctx).log("tts.say", text);
        if (listener != null) {
            try {
                listener.onSpeaking(text);
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------- 提示音
    private void promptSound(java.util.Map<String, Object> cfg) {
        String kind = strOf(cfg.get("prompt_sound"), "beep");
        if ("none".equals(kind)) {
            return;
        }
        if ("custom".equals(kind)) {
            String name = strOf(cfg.get("sound_file"), "");
            if (name != null && name.length() > 0) {
                File f = new File(new File(ctx.getFilesDir(), "sounds"), name);
                if (f.exists() && playFile(f)) {
                    return;
                }
            }
        }
        beep();
    }

    private void beep() {
        if (tone == null) {
            return;
        }
        try {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 180);
            Thread.sleep(240);
            tone.stopTone();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------- 播放器
    /**
     * 立刻停掉所有播报：清空队列 + 停掉正在念的那一条。
     * 断电告警"插电即停"要用（以前只清了定时器，队伍里的还会继续念）。
     */
    public void stopNow() {
        try {
            queue.clear();
        } catch (Throwable ignored) {
        }
        try {
            if (tts != null) {
                tts.stop();
            }
        } catch (Throwable ignored) {
        }
        try {
            // 系统 TTS 被 stop 后不一定回调 onDone，这里把等着的闩全放掉，避免卡 90 秒
            for (java.util.Map.Entry<String, CountDownLatch> e : latches.entrySet()) {
                try {
                    e.getValue().countDown();
                } catch (Throwable ignored) {
                }
            }
            latches.clear();
        } catch (Throwable ignored) {
        }
        try {
            if (player != null) {
                player.stop();
            }
        } catch (Throwable ignored) {
        }
        try {
            CountDownLatch l = curLatch;
            curLatch = null;
            if (l != null) {
                l.countDown();
            }
        } catch (Throwable ignored) {
        }
    }

    private synchronized boolean playFile(File f) {
        releasePlayer();
        try {
            player = new MediaPlayer();
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDataSource(f.getAbsolutePath());
            final CountDownLatch done = new CountDownLatch(1);
            curLatch = done;
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    done.countDown();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    done.countDown();
                    return true;
                }
            });
            player.prepare();
            // 系统音量到顶也不够响时，在音频会话上叠加增益（+N dB）
            attachLoudness();
            player.start();
            done.await(60, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "播放失败：" + f, e);
            return false;
        } finally {
            releasePlayer();
        }
    }

    /**
     * 给当前播放会话叠加增益。
     *
     * <p>为什么需要：安卓的 STREAM_MUSIC 拉到 100% 后就没有余量了，
     * 教室里喇叭偏小时依然不够响。{@link android.media.audiofx.LoudnessEnhancer}
     * 可以在会话级再加最多约 +20dB，属于系统官方能力，不需要 root。
     */
    private void attachLoudness() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 19) {
                return;
            }
            int db = 12;
            try {
                db = Cfg.get(ctx).num("volume_boost_db");
            } catch (Throwable ignored) {
            }
            if (db <= 0) {
                return;
            }
            if (db > 20) {
                db = 20;
            }
            int sessionId = player.getAudioSessionId();
            if (sessionId == 0) {
                return;
            }
            loudness = new android.media.audiofx.LoudnessEnhancer(sessionId);
            loudness.setEnabled(true);
            loudness.setTargetGain(db * 100);   // 单位是 mB（毫贝），1200mB ≈ +12dB
        } catch (Throwable e) {
            Log.w(TAG, "音量增益不可用", e);
        }
    }

    private void releasePlayer() {
        if (loudness != null) {
            try {
                loudness.setEnabled(false);
                loudness.release();
            } catch (Throwable ignored) {
            }
            loudness = null;
        }
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    // ------------------------------------------------------------ 系统 TTS
    private void speakSystem(String text, String voice, int rate) {
        if (!ttsReady || tts == null) {
            Store.get(ctx).log("tts.none",
                    "这台设备没有可用的系统语音引擎（也没装中文语音包），"
                            + "在线语音又没成功 —— 所以只有横幅和记录，没有声音");
            Log.w(TAG, "系统 TTS 不可用：" + ttsError);
            return;
        }
        try {
            applyVoice(voice);
            // tts_rate(-50~50) 映射到系统语速（0.5~1.5 倍），够用且单调
            float speed = 1.0f + (rate / 100.0f);
            if (speed < 0.4f) {
                speed = 0.4f;
            }
            if (speed > 2.0f) {
                speed = 2.0f;
            }
            tts.setSpeechRate(speed);
            String id = "u" + System.nanoTime();
            CountDownLatch latch = new CountDownLatch(1);
            latches.put(id, latch);
            java.util.HashMap<String, String> params = new java.util.HashMap<String, String>();
            params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id);
            params.put(TextToSpeech.Engine.KEY_PARAM_STREAM,
                    String.valueOf(AudioManager.STREAM_MUSIC));
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params);
            latch.await(90, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.w(TAG, "系统朗读失败", e);
        }
    }

    private String appliedVoice = "";

    private void applyVoice(String voice) {
        if (voice == null || voice.length() == 0 || voice.equals(appliedVoice)) {
            return;
        }
        appliedVoice = voice;
        try {
            // 形如 sys:<引擎内名称>#<语言标签>
            String v = voice;
            if (v.startsWith("edge:")) {
                v = "";                          // 在线发音人不适用于系统引擎
            }
            if (v.startsWith("sys:")) {
                v = v.substring(4);
            }
            String name = v;
            String lang = "";
            int at = v.indexOf('#');
            if (at > 0) {
                name = v.substring(0, at);
                lang = v.substring(at + 1);
            }
            if (lang.length() > 0) {
                tts.setLanguage(localeOf(lang));
            } else {
                tts.setLanguage(Locale.CHINA);
            }
            if (name.length() > 0) {
                try {
                    for (android.speech.tts.Voice sv : tts.getVoices()) {
                        if (sv.getName().equals(name)) {
                            tts.setVoice(sv);
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "设置发音人失败", e);
        }
    }

    private static Locale localeOf(String tag) {
        String t = tag.replace('_', '-');
        String[] p = t.split("-");
        if (p.length >= 2) {
            return new Locale(p[0], p[1]);
        }
        return p.length == 1 ? new Locale(p[0]) : Locale.CHINA;
    }

    // --------------------------------------------------------------- 音量
    /** 设置媒体音量（0~100）。叫号时把系统音量拉到设定值，就是「音量锁定」的一半。 */
    public static boolean setMusicVolume(Context ctx, int percent) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return false;
            }
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int v = Math.round(max * Math.max(0, Math.min(100, percent)) / 100f);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void setMusicVolume(int percent) {
        setMusicVolume(ctx, percent);
    }

    public static int musicVolumePercent(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return 0;
            }
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            return Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------- 发音人下拉列表
    public JSONObject[] voiceOptions() {
        List<JSONObject> out = new ArrayList<JSONObject>();
        for (JSONObject o : EdgeTts.voices()) {
            out.add(o);
        }
        try {
            if (ttsReady && tts != null) {
                java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
                if (voices != null) {
                    List<android.speech.tts.Voice> list =
                            new ArrayList<android.speech.tts.Voice>(voices);
                    java.util.Collections.sort(list, new java.util.Comparator<android.speech.tts.Voice>() {
                        @Override
                        public int compare(android.speech.tts.Voice a, android.speech.tts.Voice b) {
                            return a.getName().compareToIgnoreCase(b.getName());
                        }
                    });
                    for (android.speech.tts.Voice v : list) {
                        Locale l = v.getLocale();
                        boolean zh = l != null && "zh".equals(l.getLanguage());
                        JSONObject o = new JSONObject();
                        o.put("id", "sys:" + v.getName() + "#" + (l == null ? "zh-CN" : l.toString()));
                        o.put("name", (zh ? "系统·" : "") + v.getName()
                                + "（" + (l == null ? "?" : l.getDisplayName()) + "）");
                        out.add(o);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out.toArray(new JSONObject[0]);
    }

    public void shutdown() {
        releasePlayer();
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Exception ignored) {
            }
            tts = null;
        }
        if (tone != null) {
            try {
                tone.release();
            } catch (Exception ignored) {
            }
            tone = null;
        }
    }

    // ----------------------------------------------------------- 小工具
    private static String strOf(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static int intOf(Object o, int def) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean boolOf(Object o) {
        if (o instanceof Boolean) {
            return ((Boolean) o).booleanValue();
        }
        return o != null && "true".equalsIgnoreCase(String.valueOf(o));
    }
}
