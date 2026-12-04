package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * 断网检测告警。
 *
 * <p>设备所有者能「禁止用户关掉 WiFi/移动数据」，但**没法阻止路由器断网、拔网线、运营商掉线**。
 * 所以这里做另一半：一旦发现没网，立刻在界面上给出明确提示并写日志，
 * 让老师知道「现在是手机自己在叫号，浏览器那边连不上了」，而不是以为程序坏了。
 *
 * <p>实现上两条路：
 * <ul>
 *   <li>Android 7.0+：{@link ConnectivityManager#registerDefaultNetworkCallback}，实时；</li>
 *   <li>Android 5.0~6.0：定时（15 秒）轮询默认网络，够用且省事。</li>
 * </ul>
 *
 * <p>注意：**断网不影响叫号**——名条、记录、语音全在本机，离线时语音自动退到系统 TTS。
 */
public final class NetWatch {

    private static final long POLL_MS = 15000;

    public interface Listener {
        /** online=false 表示现在没网。 */
        void onNet(boolean online, boolean wifi, String detail);
    }

    private static NetWatch instance;

    private final Context ctx;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<Listener>();

    private volatile boolean online = true;
    private volatile boolean wifi = false;
    private volatile String detail = "";
    private volatile boolean started;
    private Object callback;
    private boolean wasOnline = true;

    public static synchronized NetWatch get(Context ctx) {
        if (instance == null) {
            instance = new NetWatch(ctx.getApplicationContext());
        }
        return instance;
    }

    public static NetWatch get() {
        return instance;
    }

    private NetWatch(Context ctx) {
        this.ctx = ctx;
    }

    // ================================================================== 启动
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        refresh("启动检测");
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                ConnectivityManager cm = cm();
                if (cm != null) {
                    ConnectivityManager.NetworkCallback cb =
                            new ConnectivityManager.NetworkCallback() {
                                @Override
                                public void onAvailable(Network network) {
                                    refresh("网络已连接");
                                }

                                @Override
                                public void onLost(Network network) {
                                    refresh("网络已断开");
                                }

                                @Override
                                public void onCapabilitiesChanged(Network network,
                                                                  NetworkCapabilities caps) {
                                    refresh("网络能力变化");
                                }
                            };
                    cm.registerDefaultNetworkCallback(cb);
                    callback = cb;
                }
            } catch (Throwable e) {
                // 个别 ROM 会拒绝，退回轮询
            }
        }
        if (callback == null) {
            handler.postDelayed(poll, POLL_MS);
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh("定时检测");
            if (started && callback == null) {
                handler.postDelayed(this, POLL_MS);
            }
        }
    };

    // ================================================================== 探测
    private ConnectivityManager cm() {
        try {
            return (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        } catch (Throwable e) {
            return null;
        }
    }

    private void refresh(String why) {
        boolean on;
        boolean wf;
        String d;
        try {
            ConnectivityManager c = cm();
            if (c == null) {
                on = true;
                wf = false;
                d = "读不到网络状态";
            } else if (Build.VERSION.SDK_INT >= 23) {
                Network n = c.getActiveNetwork();
                NetworkCapabilities caps = n == null ? null : c.getNetworkCapabilities(n);
                on = caps != null
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                wf = caps != null
                        && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                d = on ? (wf ? "WiFi 已连接" : "移动网络已连接") : "没有可用网络";
            } else {
                NetworkInfo info = c.getActiveNetworkInfo();
                on = info != null && info.isConnected();
                wf = info != null && info.getType() == ConnectivityManager.TYPE_WIFI;
                d = on ? (wf ? "WiFi 已连接" : "移动网络已连接") : "没有可用网络";
            }
        } catch (Throwable e) {
            on = true;
            wf = false;
            d = "网络状态未知";
        }
        boolean changed = (on != online) || (wf != wifi);
        online = on;
        wifi = wf;
        detail = d;
        if (wasOnline != on) {
            wasOnline = on;
            try {
                Store.get(ctx).log(on ? "net.on" : "net.off",
                        d + "（" + why + "）" + (on ? "" : "：叫号仍可用，浏览器将连不上"));
            } catch (Throwable ignored) {
            }
        }
        if (changed) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    notifyListeners();
                }
            });
        }
    }

    private void notifyListeners() {
        List<Listener> copy;
        synchronized (listeners) {
            copy = new ArrayList<Listener>(listeners);
        }
        for (Listener l : copy) {
            try {
                l.onNet(online, wifi, detail);
            } catch (Throwable ignored) {
            }
        }
    }

    // ================================================================== 对外
    public boolean online() {
        return online;
    }

    public boolean wifi() {
        return wifi;
    }

    public String detail() {
        return detail;
    }

    public void addListener(Listener l) {
        if (l == null) {
            return;
        }
        synchronized (listeners) {
            if (!listeners.contains(l)) {
                listeners.add(l);
            }
        }
        // 新加进来的先给一次当前状态
        try {
            l.onNet(online, wifi, detail);
        } catch (Throwable ignored) {
        }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    /** 手动再探一次（界面下拉刷新、或点「重连」时用）。 */
    public void poke() {
        refresh("手动检测");
    }
}
