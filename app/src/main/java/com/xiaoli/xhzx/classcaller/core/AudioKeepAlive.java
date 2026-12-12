package com.xiaoli.xhzx.classcaller.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 「听教室声音 / 对讲」用的麦克风前台服务。
 *
 * <p>Android 会把**后台应用**的录音静音（系统日志里能看到
 * {@code AudioHardening background playback would be muted ... level: partial}，
 * 录音会话被标成 {@code silenced}）。实测：叫号界面被顶到后台之后，
 * 浏览器就再也听不到教室里的声音。
 *
 * <p>解决方式是让录音发生在一个 {@code foregroundServiceType="microphone"} 的
 * 前台服务里 —— 这样即使界面不在前台，系统也允许录音。
 *
 * <p>只在真正开麦时启动，关麦就停掉，平时不占通知栏、也不占麦克风。
 */
public final class AudioKeepAlive extends Service {

    private static final String CHANNEL = "cc_audio";
    private static final int NOTIF_ID = 0xCC01;
    private static volatile boolean running = false;

    /** 开麦时调用：确保前台服务在跑。 */
    public static void start(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            Intent i = new Intent(ctx, AudioKeepAlive.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable e) {
            Store.get(ctx).log("audio.keepalive", "启动前台服务失败：" + e.getMessage());
        }
    }

    /** 关麦时调用。 */
    public static void stop(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            ctx.stopService(new Intent(ctx, AudioKeepAlive.class));
        } catch (Throwable ignored) {
        }
        running = false;
    }

    public static boolean isRunning() {
        return running;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(NOTIF_ID, n);
            }
            running = true;
        } catch (Throwable e) {
            running = false;
            Store.get(ctx()).log("audio.keepalive", "转入前台失败：" + e.getMessage());
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Context ctx() {
        return this;
    }

    private Notification build() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    "教室声音/对讲", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("班级叫号器")
                .setContentText("正在使用麦克风（听教室声音 / 对讲）")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW);
        if (Build.VERSION.SDK_INT >= 16) {
            return b.build();
        }
        return b.getNotification();
    }
}
