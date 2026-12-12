package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.YuvImage;
import android.hardware.Camera;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;

/**
 * 班级监控的摄像头取帧。
 *
 * <p>做法与桌面版一致：**常驻抓帧 + JPEG 快照**，而不是视频轨。
 * 好处是断线重连简单、带宽可控（640×480 一帧约 7KB，10fps 才 70KB/s），
 * 而且远端页面本来就是用 {@code camera.snapshot} 轮询画面的。
 *
 * <p>用的是从 API 1 就存在的 {@code android.hardware.Camera}：在 Android 5~15 上都能跑，
 * 并且 {@link YuvImage} 自带 NV21→JPEG，不用引第三方编码器。
 */
public final class Cameras {

    private static final String TAG = "Cameras";

    private Cameras() {
    }

    // --------------------------------------------------------------- 列表
    public static JSONArray list() {
        JSONArray arr = new JSONArray();
        try {
            int n = Camera.getNumberOfCameras();
            for (int i = 0; i < n; i++) {
                Camera.CameraInfo info = new Camera.CameraInfo();
                Camera.getCameraInfo(i, info);
                String name;
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
                    name = "前置摄像头";
                } else if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                    name = "后置摄像头";
                } else {
                    name = "外接摄像头";
                }
                JSONObject o = new JSONObject();
                o.put("index", i);
                o.put("name", name);
                arr.put(o);
            }
        } catch (Exception e) {
            Log.w(TAG, "读摄像头列表失败", e);
        }
        return arr;
    }

    public static int count() {
        try {
            return Camera.getNumberOfCameras();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 画面档位 → 目标长边像素。 */
    public static int targetWidth(String quality) {
        if ("smooth".equals(quality)) {
            return 480;
        }
        if ("hd".equals(quality)) {
            return 1280;
        }
        return 800;
    }

    static int jpegQuality(String quality) {
        if ("hd".equals(quality)) {
            return 72;
        }
        if ("smooth".equals(quality)) {
            return 55;
        }
        return 62;
    }

    // ------------------------------------------------------------ 常驻取帧
    private static Live live;

    public static synchronized Live live() {
        if (live == null) {
            live = new Live();
        }
        return live;
    }

    /** 常驻摄像头会话：一直开着，按 fps 节流，永远保留最新一帧。 */
    public static final class Live {

        private Camera camera;
        private HandlerThread thread;
        private Handler handler;
        private int index = -1;
        private String quality = "standard";
        private int fps = 10;
        private int width;
        private int height;
        private byte[] latest;
        private long latestTs;
        private long lastPush;
        private String error = "";
        private SurfaceTexture dummy;

        public synchronized String error() {
            return error;
        }

        public synchronized void ensure(int idx, String q, int f) {
            boolean same = camera != null && idx == index && q.equals(quality) && f == fps;
            if (same) {
                return;
            }
            close();
            index = idx;
            quality = q == null ? "standard" : q;
            fps = Math.max(1, Math.min(30, f));
            open();
        }

        private void open() {
            try {
                thread = new HandlerThread("cam");
                thread.start();
                handler = new Handler(thread.getLooper());
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        doOpen();
                    }
                });
            } catch (Exception e) {
                error = "摄像头线程启动失败：" + e.getMessage();
                Log.w(TAG, error, e);
            }
        }

        private void doOpen() {
            try {
                if (index < 0 || index >= Camera.getNumberOfCameras()) {
                    index = 0;
                }
                camera = Camera.open(index);
                Camera.Parameters p = camera.getParameters();
                p.setPreviewFormat(ImageFormat.NV21);
                Camera.Size best = pick(p.getSupportedPreviewSizes(), targetWidth(quality));
                if (best != null) {
                    p.setPreviewSize(best.width, best.height);
                    width = best.width;
                    height = best.height;
                }
                // 连续对焦 + 自动曝光，教室这种固定机位够用
                try {
                    java.util.List<String> modes = p.getSupportedFocusModes();
                    if (modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                        p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                    }
                } catch (Exception ignored) {
                }
                camera.setParameters(p);
                try {
                    dummy = new SurfaceTexture(0);
                    camera.setPreviewTexture(dummy);
                } catch (Exception e) {
                    Log.w(TAG, "无预览表面，试试直接回调", e);
                }
                camera.setPreviewCallback(new Camera.PreviewCallback() {
                    @Override
                    public void onPreviewFrame(byte[] data, Camera cam) {
                        if (data == null) {
                            return;
                        }
                        long now = System.currentTimeMillis();
                        long gap = 1000L / Math.max(1, fps);
                        if (now - lastPush < gap) {
                            return;
                        }
                        lastPush = now;
                        try {
                            Camera.Parameters pp = cam.getParameters();
                            int w = pp.getPreviewSize().width;
                            int h = pp.getPreviewSize().height;
                            // 录制抽帧：把原始 NV21 交给录制引擎（它会自己拷贝/编码，不阻塞这里）
                            try {
                                Rec.tapFrame(data, w, h, now);
                            } catch (Throwable ignored) {
                            }
                            YuvImage yuv = new YuvImage(data, ImageFormat.NV21, w, h, null);
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            yuv.compressToJpeg(new Rect(0, 0, w, h), jpegQuality(quality), bos);
                            synchronized (Live.this) {
                                latest = bos.toByteArray();
                                latestTs = System.currentTimeMillis();
                                width = w;
                                height = h;
                                error = "";
                            }
                        } catch (Exception e) {
                            synchronized (Live.this) {
                                error = "取帧失败：" + e.getMessage();
                            }
                        }
                    }
                });
                camera.startPreview();
                error = "";
                Store.get().log("camera.open", "摄像头 #" + index + " 已打开（" + quality + "）");
            } catch (Exception e) {
                error = "摄像头打不开：" + e.getMessage();
                Log.w(TAG, error, e);
                close();
            }
        }

        private Camera.Size pick(java.util.List<Camera.Size> sizes, int targetW) {
            if (sizes == null || sizes.isEmpty()) {
                return null;
            }
            Camera.Size best = null;
            int bestScore = Integer.MAX_VALUE;
            for (Camera.Size s : sizes) {
                int longSide = Math.max(s.width, s.height);
                int shortSide = Math.min(s.width, s.height);
                // 打分：长边接近目标 + 必须是接近 4:3 的横画幅
                // （曾经选到 720x720 方图，录出来是方的；方图/竖图直接重罚）
                int score = Math.abs(longSide - targetW);
                double ratio = shortSide == 0 ? 0 : (double) longSide / shortSide;
                if (ratio > 2.2) {
                    score += 3000;                       // 太狭长（16:9 之类）
                }
                if (Math.abs(ratio - 4.0 / 3.0) > 0.12) {
                    score += 1200;                       // 不是 4:3
                }
                if (s.width == s.height) {
                    score += 8000;                       // 方图，坚决不要
                }
                if (shortSide < 480) {
                    score += 2000;                       // 太小看不清板书
                }
                if (s.width > 1920 || s.height > 1920) {
                    score += 5000;
                }
                if (score < bestScore) {
                    bestScore = score;
                    best = s;
                }
            }
            return best;
        }

        public synchronized byte[] latest() {
            return latest;
        }

        public synchronized int width() {
            return width;
        }

        public synchronized int height() {
            return height;
        }

        public synchronized long ts() {
            return latestTs;
        }

        /** 取一帧（最多等 timeoutMs），拿不到返回 null。 */
        public byte[] grab(long timeoutMs) {
            long end = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < end) {
                byte[] b = latest();
                if (b != null) {
                    return b;
                }
                try {
                    Thread.sleep(80);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return null;
        }

        public void close() {
            Camera c = camera;
            camera = null;
            if (c != null) {
                try {
                    c.setPreviewCallback(null);
                    c.stopPreview();
                } catch (Exception ignored) {
                }
                try {
                    c.release();
                } catch (Exception ignored) {
                }
            }
            if (dummy != null) {
                try {
                    dummy.release();
                } catch (Exception ignored) {
                }
                dummy = null;
            }
            if (thread != null) {
                try {
                    thread.quitSafely();
                } catch (Exception ignored) {
                }
                thread = null;
            }
            handler = null;
            latest = null;
        }
    }
}
