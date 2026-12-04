package com.xiaoli.xhzx.classcaller;

import android.content.Context;
import android.util.Log;

import com.xiaoli.xhzx.classcaller.core.Api;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.core.Speaker;
import com.xiaoli.xhzx.classcaller.core.Store;
import com.xiaoli.xhzx.classcaller.core.Tls;

/**
 * 全局装配点：所有单例在这里初始化一次，界面和网络层都从这里拿。
 *
 * <p>初始化分两步：
 * <ul>
 *   <li>{@link #ensure(Context)}：只碰内存和本地文件（配置、数据库、PIN、语音），
 *       在 {@code Application.onCreate} 里调用，很快；</li>
 *   <li>{@link #start(Context)}：拉起网络服务（P2P 信令 + 局域网 HTTP），
 *       由界面在拿到权限之后调用。</li>
 * </ul>
 */
public final class Core {

    private static final String TAG = "Core";

    public static final String VERSION_NAME = "0.1.2";
    public static final String VERSION_CODE = "3";

    private static Context app;
    private static Api api;

    private Core() {
    }

    public static synchronized void ensure(Context ctx) {
        if (app == null) {
            app = ctx.getApplicationContext();
        }
        Cfg.get(app);
        Store.get(app);
        Pin.get(app);
        Speaker.get(app);
        Tls.init(app);
    }

    public static synchronized void start(Context ctx) {
        ensure(ctx);
        try {
            com.xiaoli.xhzx.classcaller.core.NetWatch.get(app).start();
        } catch (Throwable e) {
            Log.w(TAG, "网络检测启动失败", e);
        }
        try {
            if (Cfg.get(app).bool("p2p_enabled")) {
                com.xiaoli.xhzx.classcaller.net.RtcHost.get(app).start();
            }
        } catch (Throwable e) {
            Log.w(TAG, "P2P 启动失败", e);
        }
        try {
            com.xiaoli.xhzx.classcaller.http.LocalHttp.get(app).start();
        } catch (Throwable e) {
            Log.w(TAG, "局域网服务启动失败", e);
        }
    }

    /** 「重启软件」：只重启网络服务，不杀进程（教室设备别随便掉线）。 */
    public static synchronized void restartServices(Context ctx) {
        ensure(ctx);
        try {
            com.xiaoli.xhzx.classcaller.net.RtcHost.get(app).stop();
        } catch (Throwable ignored) {
        }
        try {
            com.xiaoli.xhzx.classcaller.http.LocalHttp.get(app).stop();
        } catch (Throwable ignored) {
        }
        try {
            Thread.sleep(400);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        start(ctx);
    }

    public static synchronized Api api(Context ctx) {
        ensure(ctx);
        if (api == null) {
            api = new Api(app);
        }
        return api;
    }

    public static Api api() {
        return app == null ? null : api(app);
    }

    public static Context ctx() {
        return app;
    }

    /** 开机自启开关（设置里关掉就不再自动起服务）。 */
    public static boolean startAllowed(Context ctx) {
        try {
            return Cfg.get(ctx).bool("autostart");
        } catch (Throwable e) {
            return true;
        }
    }
}
