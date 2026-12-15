package com.xiaoli.xhzx.classcaller.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 电源守护：检测「充电中 → 放电中」这一瞬间，认为是电源被拔。
 *
 * <p>做的事：
 * <ol>
 *   <li>触发一次事故录像（{@code power}），前后各 3 分钟；</li>
 *   <li>如果配置里开了断电警报，切到专用的告警界面，并按叫号音量播报 3 次。</li>
 * </ol>
 *
 * <p>注意：手机有电池，拔线之后本体还活着 —— 这正是能"当场发现并报警"的原因。
 * 只有关机/拔电池才只能靠开机心跳对账补报（见 {@link Rec#reconcileOnBoot}）。
 */
public final class PowerWatch {

    private static final String TAG = "CcPowerWatch";
    /** 播报次数：用户要求 3 次。 */
    private static final int REPEAT = 3;
    private static final long REPEAT_GAP_MS = 4500L;

    private static BroadcastReceiver receiver;
    private static Handler handler;
    private static int speakRound = 0;
    private static volatile boolean alarming = false;

    private PowerWatch() {
    }

    public static synchronized void start(final Context ctx) {
        if (receiver != null) {
            return;
        }
        handler = new Handler(Looper.getMainLooper());
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                String a = intent == null ? "" : intent.getAction();
                if (Intent.ACTION_POWER_DISCONNECTED.equals(a)) {
                    onPowerLost(c);
                } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
                    onPowerBack(c);
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        try {
            ctx.getApplicationContext().registerReceiver(receiver, f);
            Log.i(TAG, "电源守护已启动");
        } catch (Throwable e) {
            Log.w(TAG, "电源守护注册失败", e);
        }
    }

    /** 当前是否处于充电/供电状态。 */
    public static boolean isPowered(Context ctx) {
        try {
            Intent i = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) {
                return false;
            }
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            return status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL
                    || i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        } catch (Throwable e) {
            return false;
        }
    }

    private static void onPowerLost(Context ctx) {
        Store.get().log("rec.power", "检测到电源被断开");
        boolean rec = Cfg.get(ctx).bool("rec_inc_power");
        if (rec) {
            // 勾了「恶意断电」才录事故，并且同时发警报
            try {
                Rec.get(ctx).trigger("power");
            } catch (Throwable ignored) {
            }
            startAlarm(ctx);
        } else {
            Store.get().log("rec.power", "未勾选「恶意断电」，不录像也不报警");
        }
    }

    private static void onPowerBack(Context ctx) {
        Store.get().log("rec.power", "电源已恢复");
        if (alarming) {
            stopAlarm(ctx);
        }
    }

    /** 切到告警界面 + 按 3 次播报。 */
    public static void startAlarm(final Context ctx) {
        alarming = true;
        speakRound = 0;
        try {
            Intent i = new Intent(ctx, com.xiaoli.xhzx.classcaller.ui.AlarmActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ctx.startActivity(i);
        } catch (Throwable e) {
            Log.w(TAG, "告警界面打不开", e);
        }
        speakOnce(ctx);
    }

    private static void speakOnce(final Context ctx) {
        if (!alarming || speakRound >= REPEAT) {
            return;
        }
        speakRound++;
        try {
            Speaker.get(ctx).say("电源被断开，请插回电源线", false, "power-alarm");
        } catch (Throwable e) {
            Log.w(TAG, "播报失败", e);
        }
        if (speakRound < REPEAT) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    speakOnce(ctx);
                }
            }, REPEAT_GAP_MS);
        }
    }

    /** 停止告警（点「停止」按钮，或电源已插回）。 */
    public static void stopAlarm(Context ctx) {
        alarming = false;
        speakRound = REPEAT;
        try {
            if (handler != null) {
                handler.removeCallbacksAndMessages(null);
            }
        } catch (Throwable ignored) {
        }
        // 插电即停：不只是停"后面几轮"，正在念的那条也要立刻断，红屏窗口也要立刻关
        try {
            Speaker.get(ctx).stopNow();
        } catch (Throwable ignored) {
        }
        try {
            com.xiaoli.xhzx.classcaller.ui.AlarmActivity a =
                    com.xiaoli.xhzx.classcaller.ui.AlarmActivity.CURRENT;
            if (a != null) {
                a.finish();
            }
        } catch (Throwable ignored) {
        }
        Store.get().log("rec.power", "断电告警已停止");
    }

    public static boolean isAlarming() {
        return alarming;
    }
}
