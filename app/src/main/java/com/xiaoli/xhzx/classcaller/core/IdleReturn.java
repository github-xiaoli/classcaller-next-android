package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

/**
 * L1 空闲回落：如果叫号器已经不在前台、并且超过 N 分钟都没回到前台，就自己回来。
 *
 * <p>为什么做 L1 而不是"检测有没有人触摸"：真机实测（荣耀 V10 / EMUI 9.1 / API 28）
 * 上无障碍**收不到** {@code TYPE_TOUCH_INTERACTION_START/END}，拿不到全局原始触摸；
 * 而"退到后台 N 秒后 startActivity 拉回前台"已经实测可用（130~200ms，幂等）。
 *
 * <p>护栏（防止变成硬锁）：
 * <ul>
 *   <li>默认关闭，只有设置里勾选才生效；</li>
 *   <li>灭屏不拉（看不见，白耗电）；</li>
 *   <li>1 小时内最多拉 3 次，然后停手，等用户自己回来；</li>
 *   <li>用户一回到前台就把计数清零。</li>
 * </ul>
 */
public final class IdleReturn {

    private static final String TAG = "CcIdleReturn";
    private static final long TICK_MS = 15000L;

    /** 自己维护的前台状态位：不要用 importance 判断（无障碍常驻会把它报成可见）。 */
    private static volatile boolean foreground = true;
    private static volatile long leftAt = 0L;
    private static int raises = 0;
    private static long windowStart = 0L;
    private static Handler handler;

    private IdleReturn() {
    }

    public static synchronized void start(final Context ctx) {
        if (handler != null) {
            return;
        }
        handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    tick(ctx);
                } catch (Throwable e) {
                    Log.w(TAG, "tick 失败", e);
                }
                if (handler != null) {
                    handler.postDelayed(this, TICK_MS);
                }
            }
        }, TICK_MS);
    }

    public static void onForeground() {
        foreground = true;
        leftAt = 0L;
        raises = 0;
        windowStart = 0L;
    }

    public static void onBackground() {
        foreground = false;
        leftAt = System.currentTimeMillis();
    }

    private static void tick(Context ctx) {
        Cfg c = Cfg.get(ctx);
        if (!c.bool("idle_return")) {
            return;
        }
        // 已经「解除限制」的设备，老师是故意让它退出的，别自动拉回来
        if (c.bool("rec_unlocked")) {
            return;
        }
        if (foreground || leftAt <= 0L) {
            return;
        }
        int minutes = (int) c.num("idle_return_min");
        if (minutes <= 0) {
            minutes = 5;
        }
        if (System.currentTimeMillis() - leftAt < minutes * 60000L) {
            return;
        }
        // 灭屏不拉
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        long now = System.currentTimeMillis();
        if (windowStart == 0L || now - windowStart > 3600000L) {
            windowStart = now;
            raises = 0;
        }
        if (raises >= 3) {
            return;                     // 一小时内已拉 3 次，停手（防死锁）
        }
        raises++;
        try {
            Intent i = new Intent(ctx, com.xiaoli.xhzx.classcaller.ui.MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ctx.startActivity(i);
            leftAt = System.currentTimeMillis();   // 重置计时，避免每 15 秒连拉
            Store.get(ctx).log("idle.return", "空闲 " + minutes + " 分钟未回，第 " + raises + " 次拉回叫号器");
        } catch (Throwable e) {
            Store.get(ctx).log("idle.return", "拉回失败：" + e.getMessage());
        }
    }
}
