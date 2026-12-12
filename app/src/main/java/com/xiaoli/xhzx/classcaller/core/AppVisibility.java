package com.xiaoli.xhzx.classcaller.core;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 前台/后台可见性跟踪：把"整个 App 退到后台"当成一次事故。
 *
 * <p>关键点：不能简单地用 {@code MainActivity.onStop()} 判断——老师点「设置」「录制」会打开
 * 我们自己的另一个 Activity，那也会 onStop，但不是"切到后台"。所以这里统计**可见的
 * Activity 数量**：归零并持续 {@link #GRACE_MS} 毫秒，才算真的进入后台。
 */
public final class AppVisibility implements Application.ActivityLifecycleCallbacks {

    private static final String TAG = "CcVisibility";
    /** 归零后再等这么久，避免 Activity 切换抖动造成误判。 */
    private static final long GRACE_MS = 1500L;
    /** 两次"切后台"事件的最小间隔，避免来回切换刷出一堆事件。 */
    private static final long COOLDOWN_MS = 60_000L;

    private static final AtomicInteger resumed = new AtomicInteger(0);
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static volatile boolean installed = false;
    private static volatile long lastFireAt = 0;

    private AppVisibility() {
    }

    public static void install(android.content.Context ctx) {
        if (installed) {
            return;
        }
        try {
            Application app = (Application) ctx.getApplicationContext();
            app.registerActivityLifecycleCallbacks(new AppVisibility());
            installed = true;
        } catch (Throwable e) {
            Log.w(TAG, "注册生命周期回调失败", e);
        }
    }

    /** 当前是否有我们自己的界面在前台。 */
    public static boolean isForeground() {
        return resumed.get() > 0;
    }

    @Override
    public void onActivityResumed(Activity activity) {
        resumed.incrementAndGet();
        handler.removeCallbacksAndMessages(null);
    }

    @Override
    public void onActivityPaused(Activity activity) {
        int n = resumed.decrementAndGet();
        if (n <= 0) {
            resumed.set(0);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (resumed.get() > 0) {
                        return;                     // 又回来了，不算后台
                    }
                    if (!Cfg.get().bool("rec_inc_background")) {
                        return;
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastFireAt < COOLDOWN_MS) {
                        return;
                    }
                    lastFireAt = now;
                    Store.get().log("rec.bg", "检测到 App 切到后台，按事故处理");
                    Rec r = Rec.get();
                    if (r != null) {
                        r.trigger("background");
                    }
                }
            }, GRACE_MS);
        }
    }

    @Override
    public void onActivityStarted(Activity activity) {
    }

    @Override
    public void onActivityStopped(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
    }
}
