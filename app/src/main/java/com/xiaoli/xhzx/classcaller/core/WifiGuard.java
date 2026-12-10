package com.xiaoli.xhzx.classcaller.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.provider.Settings;
import android.util.Log;

/**
 * Wi-Fi 看护。
 *
 * <p>为什么需要：Android 9 上设备所有者**没有**「禁止开关 Wi-Fi」的限制项
 * （{@code DISALLOW_CHANGE_WIFI_STATE} 是 API 33+，{@code DISALLOW_AIRPLANE_MODE} 是 API 32+），
 * 所以快捷开关一拨就断网，限制拦不住。
 *
 * <p>既然拦不住，就换个思路：**断了立刻连回来**。
 * 检测到 Wi-Fi 从「开」变「关」，1 秒内重新打开；飞行模式被打开也一样处理。
 */
public final class WifiGuard {

    private static final String TAG = "CcWifiGuard";
    private static BroadcastReceiver rx;
    private static boolean armed;
    /** 上次尝试恢复的时间 / 连续尝试次数：EMUI 会弹「是否允许开启WLAN」，
     *  每次尝试都弹一次，所以必须节流，不能 5 秒一次地骚扰用户。 */
    private static long lastTryAt = 0L;
    private static int tryCount = 0;

    private WifiGuard() {
    }

    public static synchronized void start(final Context ctx) {
        if (rx != null) {
            return;
        }
        try {
            final WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) {
                return;
            }
            armed = wm.isWifiEnabled();
            rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    try {
                        if (intent == null) {
                            return;
                        }
                        String a = intent.getAction();
                        if (Intent.ACTION_AIRPLANE_MODE_CHANGED.equals(a)) {
                            boolean on = intent.getBooleanExtra("state", false);
                            if (on) {
                                restoreAirplane(ctx);
                            }
                            return;
                        }
                        int st = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE,
                                WifiManager.WIFI_STATE_UNKNOWN);
                        if (st == WifiManager.WIFI_STATE_DISABLED) {
                            if (armed) {
                                Store.get(ctx).log("wifi.guard", "Wi-Fi 被关闭，正在自动恢复");
                                // 稍等一下再开，避免和系统关闭流程抢
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    wm.setWifiEnabled(true);
                                                } catch (Throwable e) {
                                                    Log.w(TAG, "恢复 Wi-Fi 失败", e);
                                                }
                                            }
                                        }, 1200);
                            }
                        } else if (st == WifiManager.WIFI_STATE_ENABLED) {
                            armed = true;
                        }
                    } catch (Throwable e) {
                        Log.w(TAG, "处理 Wi-Fi 状态失败", e);
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            f.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            try {
                ctx.registerReceiver(rx, f);
            } catch (Throwable e) {
                Log.w(TAG, "注册广播失败（改用轮询）", e);
            }

            // 广播在 EMUI 9 上实测收不到（wifi.guard 零条日志），
            // 所以再加一层轮询兜底：每 5 秒看一眼，被关了就直接打开。
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        boolean on = wm.isWifiEnabled();
                        if (on) {
                            armed = true;
                            tryCount = 0;          // 开了就重置，下次被关还能再请求
                        } else {
                            // 节流：一次「被关闭」最多尝试 2 次，两次之间至少 45 秒
                            long now = System.currentTimeMillis();
                            if (tryCount >= 2 || (now - lastTryAt) < 45000L) {
                                h.postDelayed(this, 5000);
                                return;
                            }
                            tryCount++;
                            lastTryAt = now;
                            boolean ok = false;
                            String err = "";
                            try {
                                ok = wm.setWifiEnabled(true);
                            } catch (Throwable se) {
                                err = " / " + se.getClass().getSimpleName() + ": " + se.getMessage();
                            }
                            Log.i(TAG, "poll: isWifiEnabled=false, setWifiEnabled=" + ok + err);
                            Store.get(ctx).log("wifi.guard",
                                    "检测到 Wi-Fi 被关闭，正在自动恢复（setWifiEnabled=" + ok + "）");
                        }
                    } catch (Throwable e) {
                        Log.w(TAG, "轮询恢复 Wi-Fi 失败", e);
                    }
                    h.postDelayed(this, 5000);
                }
            }, 5000);
            Log.i(TAG, "Wi-Fi 看护已启动（广播 + 5 秒轮询）");
        } catch (Throwable e) {
            Log.w(TAG, "启动 Wi-Fi 看护失败", e);
            rx = null;
        }
    }

    /** 飞行模式被打开：能关就关掉。 */
    private static void restoreAirplane(Context ctx) {
        try {
            Store.get(ctx).log("wifi.guard", "检测到飞行模式，正在关闭");
            Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0);
            Intent i = new Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            i.putExtra("state", false);
            ctx.sendBroadcast(i);
        } catch (Throwable e) {
            Log.w(TAG, "关闭飞行模式失败", e);
        }
    }
}
