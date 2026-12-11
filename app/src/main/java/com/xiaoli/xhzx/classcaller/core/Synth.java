package com.xiaoli.xhzx.classcaller.core;

/**
 * 合成测试图案生成器（只给自测用，正式运行不参与）。
 *
 * <p>生成一段会动的 NV21：背景渐变 + 一根横向扫描线 + 一个方块。
 * 扫描线和方块保证"画面一直在变"，这样帧差检测、码率估算、切段都能被真实触发。
 */
final class Synth {

    private Synth() {
    }

    private static int phase = 0;

    static synchronized void reset() {
        phase = 0;
    }

    /** 生成一帧 NV21。 */
    static synchronized byte[] frame(int w, int h, long tsMs) {
        int ySize = w * h;
        byte[] buf = new byte[ySize + ySize / 2];

        phase = (phase + 7) % Math.max(1, w);

        // Y 平面：竖向渐变 + 一条移动的亮线 + 一个移动的方块
        for (int y = 0; y < h; y++) {
            int rowBase = y * w;
            int base = 40 + (y * 120 / Math.max(1, h));
            for (int x = 0; x < w; x++) {
                int v = base;
                if (y == (int) ((tsMs / 16) % h)) {
                    v = 230;                       // 扫描线：保证帧间差异明显
                }
                int boxX = phase;
                int boxY = h / 2 - h / 8;
                if (x >= boxX && x < boxX + w / 8 && y >= boxY && y < boxY + h / 4) {
                    v = 200;                       // 移动方块
                }
                buf[rowBase + x] = (byte) (v & 0xFF);
            }
        }
        // UV 平面：填中性灰（128），避免色偏影响编码器
        for (int i = ySize; i < buf.length; i++) {
            buf[i] = (byte) 128;
        }
        return buf;
    }
}
