package com.xiaoli.xhzx.classcaller.core;

/**
 * 画面突变检测（帧差）：在 NV21 的 Y 平面上按网格抽样，比较相邻两帧的差异比例。
 *
 * <p>不用任何模型，纯像素统计，单帧开销约 1~2 毫秒（1280x720 抽 1/64 像素）。
 * 只在"连续两帧都超过阈值"时才判定，避免灯光闪一下、自动曝光跳变造成误报。
 */
final class Motion {

    private static final String TAG = "CcMotion";

    /** 抽样步长：越大越快、越粗糙。16 表示每 16 个像素取一个。 */
    private static final int STEP = 16;

    /** 判定为"疑似突变"的像素变化比例（可被灵敏度设置调整）。 */
    private static double threshold = 0.28;

    /** 两次触发之间的最短间隔，防止一个持续动作刷出一堆事件。 */
    private static final long COOLDOWN_MS = 60_000L;

    private static byte[] prev;
    private static int prevW = 0;
    private static int prevH = 0;
    private static int hot = 0;
    private static long lastFireAt = 0;
    private static long lastTs = 0;

    private Motion() {
    }

    /** 灵敏度 0~2：0 保守、1 中等、2 灵敏。 */
    static void setSensitivity(int level) {
        if (level <= 0) {
            threshold = 0.38;
        } else if (level >= 2) {
            threshold = 0.18;
        } else {
            threshold = 0.28;
        }
    }

    static double threshold() {
        return threshold;
    }

    /**
     * 送入一帧。
     *
     * @return true 表示本帧判定为"画面突变"（调用方据此触发录像）
     */
    static synchronized boolean feed(byte[] nv21, int w, int h, long tsMs) {
        if (nv21 == null || w <= 0 || h <= 0) {
            return false;
        }
        if (tsMs > 0 && tsMs <= lastTs) {
            return false; // 同一帧重复回调
        }
        lastTs = tsMs;

        int gw = w / STEP;
        int gh = h / STEP;
        if (gw <= 0 || gh <= 0) {
            return false;
        }
        if (prev == null || prevW != w || prevH != h) {
            prev = new byte[gw * gh];
            prevW = w;
            prevH = h;
            hot = 0;
            return false;
        }

        int changed = 0;
        int total = gw * gh;
        int idx = 0;
        for (int gy = 0; gy < gh; gy++) {
            int rowBase = gy * STEP * w;
            for (int gx = 0; gx < gw; gx++) {
                int p = nv21[rowBase + gx * STEP] & 0xFF;
                int q = prev[idx] & 0xFF;
                int d = p > q ? p - q : q - p;
                if (d > 26) {           // 亮度差超过 26 才算"变了"
                    changed++;
                    prev[idx] = (byte) p;   // 只更新变化点，抑制缓慢漂移
                }
                idx++;
            }
        }

        double ratio = total > 0 ? changed / (double) total : 0;

        // 连续两帧都超阈值才认，压掉瞬时闪烁
        if (ratio >= threshold) {
            hot++;
        } else {
            hot = 0;
        }

        long now = System.currentTimeMillis();
        if (hot >= 2 && now - lastFireAt > COOLDOWN_MS) {
            lastFireAt = now;
            hot = 0;
            return true;
        }
        return false;
    }

    /** 录制重启或切换摄像头时清状态。 */
    static synchronized void reset() {
        prev = null;
        prevW = 0;
        prevH = 0;
        hot = 0;
        lastTs = 0;
    }
}
