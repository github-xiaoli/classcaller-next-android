package com.xiaoli.xhzx.classcaller.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.app.Activity;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 开机（或解锁）后**软性**把叫号界面拉回前台。
 *
 * <p>为什么是"软"的：不动 Kiosk / 屏幕固定，也不用 {@code startLockTask}，
 * 就是普通的一次 {@code startActivity}——老师和学生都能随时退出去，
 * 但没人管的时候它会自己回来。
 *
 * <p>开机时系统还没完全就绪，单次启动经常失败，所以这里做一个**有限次重试**：
 * 前 {@link #RETRIES} 次每隔 {@link #GAP_MS} 毫秒试一次，成功（{@link AppVisibility#isForeground()}）就停。
 */
public final class BootLaunch {

    private static final String TAG = "CcBootLaunch";
    private static final int RETRIES = 30;
    private static final long GAP_MS = 10_000L;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static boolean scheduled = false;
    private static BroadcastReceiver unlockReceiver;

    private BootLaunch() {
    }

    /** 是否已获得"悬浮窗"权限 —— Android 10+ 只有它能豁免后台启动界面的限制。 */
    public static boolean canDrawOverlays(Context ctx) {
        try {
            return android.provider.Settings.canDrawOverlays(ctx);
        } catch (Throwable e) {
            return false;
        }
    }

    /** 打开系统页面让用户授予悬浮窗权限。 */
    public static void requestOverlay(Activity act) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
        } catch (Throwable e) {
            try {
                act.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 没有悬浮窗权限时的兜底：发一条"全屏意图"通知，点一下立刻回到叫号界面。 */
    private static void postFullScreenFallback(Context ctx) {
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            String ch = "cc_boot";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel c = new android.app.NotificationChannel(
                        ch, "开机启动", android.app.NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(c);
            }
            Intent open = new Intent();
            open.setClassName(ctx.getPackageName(), "com.xiaoli.xhzx.classcaller.ui.MainActivity");
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(ctx, 1, open,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | (android.os.Build.VERSION.SDK_INT >= 23
                               ? android.app.PendingIntent.FLAG_IMMUTABLE : 0));
            android.app.Notification.Builder nb = android.os.Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(ctx, ch)
                    : new android.app.Notification.Builder(ctx);
            nb.setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentTitle("班级叫号器")
                    .setContentText("点一下回到叫号界面")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setFullScreenIntent(pi, true);
            nm.notify(1001, nb.build());
            Store.get().log("boot.ui", "已发全屏通知兜底（无悬浮窗权限）");
        } catch (Throwable e) {
            Log.w(TAG, "全屏通知兜底失败", e);
        }
    }

    /** 开机 / 更新后调用：安排一次"把界面拉回前台"的重试序列。 */
    public static synchronized void schedule(final Context ctx) {
        if (!Cfg.get(ctx).bool("boot_show_ui")) {
            Store.get().log("boot.ui", "配置里关闭了开机自动回到前台");
            return;
        }
        if (scheduled) {
            return;
        }
        scheduled = true;
        final Context app = ctx.getApplicationContext();

        // 锁屏状态下 startActivity 会被压到后面，解锁后再来一次
        registerUnlock(app);

        final int[] tries = {0};
        Runnable task = new Runnable() {
            @Override
            public void run() {
                tries[0]++;
                boolean fg = AppVisibility.isForeground();
                if (fg) {
                    // 在前台就这轮不拉，但**不停止整轮重试**：
                    // 实测开机时界面可能只闪一下就被桌面盖住，停下来就不管了会永远回不来。
                    if (tries[0] % 4 == 1) {
                        Store.get().log("boot.ui", "界面已在前台，本轮跳过");
                    }
                    if (tries[0] < RETRIES) {
                        handler.postDelayed(this, GAP_MS);
                    } else {
                        scheduled = false;
                    }
                    return;
                }
                try {
                    Intent i = new Intent();
                    i.setClassName(app, "com.xiaoli.xhzx.classcaller.ui.MainActivity");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    app.startActivity(i);
                    if (tries[0] == 1) {
                        Store.get().log("boot.ui", "开机拉起叫号界面（第 1 次尝试）");
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "拉起失败", e);
                    if (tries[0] == 1) {
                        Store.get().log("boot.ui", "拉起失败：" + e.getMessage());
                    }
                }
                if (tries[0] < RETRIES) {
                    handler.postDelayed(this, GAP_MS);
                } else {
                    scheduled = false;
                }
            }
        };
        if (!canDrawOverlays(app)) {
            Store.get().log("boot.ui", "没有悬浮窗权限，后台拉起会被系统拦截，改用全屏通知兜底");
            postFullScreenFallback(app);
        }
        handler.postDelayed(task, 3000L);
    }

    /** 屏幕解锁后如果界面还没回来，再补一次。 */
    private static void registerUnlock(final Context app) {
        if (unlockReceiver != null) {
            return;
        }
        unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (AppVisibility.isForeground()) {
                    return;
                }
                if (!Cfg.get(app).bool("boot_show_ui")) {
                    return;
                }
                try {
                    Intent i = new Intent();
                    i.setClassName(app, "com.xiaoli.xhzx.classcaller.ui.MainActivity");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    app.startActivity(i);
                    Store.get().log("boot.ui", "解锁后把界面拉回前台");
                    scheduled = false;
                    schedule(app);      // 解锁后再排一轮，防止又被桌面盖住
                } catch (Throwable ignored) {
                }
            }
        };
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_USER_PRESENT);
            app.registerReceiver(unlockReceiver, f);
        } catch (Throwable e) {
            Log.w(TAG, "注册解锁监听失败", e);
        }
    }
}
