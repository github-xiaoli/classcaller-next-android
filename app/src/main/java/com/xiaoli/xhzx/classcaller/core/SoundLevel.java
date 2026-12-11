package com.xiaoli.xhzx.classcaller.core;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

/**
 * 异常声响检测：用 AudioRecord 低频采样（8kHz 单声道），每 100 毫秒算一次 RMS。
 *
 * <p>不用任何模型，只看"短时能量是否突然远超基线"：
 * 尖叫、拍桌、玻璃碎裂都会让能量几倍于环境噪声。
 *
 * <p>与对讲（WebRTC 麦克风）争用：如果 AudioRecord 拿不到麦克风，
 * 就静静降级为"不检测"，不影响其它功能。
 */
final class SoundLevel {

    private static final String TAG = "CcSound";

    private static final int SAMPLE_RATE = 8000;
    private static final long COOLDOWN_MS = 60_000L;
    /** 触发后重新建立基线的时间，避免报警声本身把基线拉高。 */
    private static final long REBASE_MS = 8_000L;

    private AudioRecord recorder;
    private Thread thread;
    private volatile boolean running;

    private double baseline = 0;
    private long lastFireAt = 0;
    private long lastRebaseAt = 0;
    private int threshold = 70;

    /** @param threshold0to100 阈值，0~100，越大越不敏感 */
    void setThreshold(int threshold0to100) {
        threshold = Math.max(1, Math.min(100, threshold0to100));
    }

    void start() {
        if (running) {
            return;
        }
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            Log.w(TAG, "本机不支持该采样配置，跳过声响检测");
            return;
        }
        try {
            int bufSize = Math.max(min, SAMPLE_RATE / 2); // 约 0.5 秒
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufSize * 2);
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                release();
                Log.w(TAG, "麦克风被占用，声响检测降级关闭");
                return;
            }
            running = true;
            recorder.startRecording();
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "cc-sound");
            thread.setDaemon(true);
            thread.start();
            Store.get().log("rec.sound", "声响检测已启动");
        } catch (Throwable e) {
            Log.w(TAG, "声响检测启动失败", e);
            release();
        }
    }

    private void loop() {
        short[] buf = new short[SAMPLE_RATE / 10]; // 100ms
        while (running) {
            int n;
            try {
                n = recorder.read(buf, 0, buf.length);
            } catch (Throwable e) {
                break;
            }
            if (n <= 0) {
                continue;
            }
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double v = buf[i];
                sum += v * v;
            }
            double rms = Math.sqrt(sum / n);
            long now = System.currentTimeMillis();

            if (baseline <= 0 || now - lastRebaseAt > REBASE_MS) {
                baseline = rms > 0 ? rms : 1;
                lastRebaseAt = now;
                continue;
            }

            // 用分贝比判定：能量涨到基线的若干倍才算异常
            double ratio = baseline > 0 ? rms / baseline : 1;
            double need = 3.0 + (threshold / 100.0) * 6.0;  // 阈值 0→3 倍，100→9 倍
            if (ratio >= need && now - lastFireAt > COOLDOWN_MS) {
                lastFireAt = now;
                lastRebaseAt = now;   // 避免报警声自激
                Store.get().log("rec.sound", "检测到异常声响（能量为基线 "
                        + String.format(java.util.Locale.US, "%.1f", ratio) + " 倍）");
                Rec r = Rec.get();
                if (r != null) {
                    r.trigger("sound");
                }
            }
            // 基线缓慢跟随（指数平滑），适应教室噪声变化
            baseline = baseline * 0.985 + rms * 0.015;
        }
    }

    void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            try {
                t.join(600);
            } catch (Throwable ignored) {
            }
        }
        release();
    }

    private void release() {
        try {
            if (recorder != null) {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop();
                }
                recorder.release();
            }
        } catch (Throwable ignored) {
        }
        recorder = null;
    }
}
