package com.xiaoli.xhzx.classcaller;

import android.app.Application;

/**
 * 进程入口：只做「轻量、可重复调用、不能崩」的初始化。
 *
 * <p>真正的业务初始化（配置、数据库、PIN、信令、摄像头）都在
 * {@link com.xiaoli.xhzx.classcaller.core.Core#start(android.content.Context)} 里，
 * 由界面在需要时显式触发，避免低端机开机就拉起一堆东西。
 */
public class App extends Application {

    private static App instance;

    public static App get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        // 必须在任何 DPM 反射之前解除隐藏 API 限制，否则反射 mService 会抛 NoSuchFieldException。
        // ART 会缓存判定结果，所以只能在这里最早执行。
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                org.lsposed.hiddenapibypass.HiddenApiBypass.setHiddenApiExemptions("");
                android.util.Log.i("App", "隐藏 API 限制已解除");
            } catch (Throwable e) {
                android.util.Log.w("App", "解除隐藏 API 限制失败", e);
            }
        }
        CrashLog.install(this);
        Core.ensure(this);
        // Wi-Fi 看护放在这里：Core.start() 只在开机/更新时跑，
        // 正常启动走 MainActivity 流程，放那里会漏掉（实测确实漏了）。
        try {
            com.xiaoli.xhzx.classcaller.core.WifiGuard.start(this);
        } catch (Throwable e) {
            android.util.Log.w("App", "Wi-Fi 看护启动失败", e);
        }
        try {
            com.xiaoli.xhzx.classcaller.core.IdleReturn.start(this);
        } catch (Throwable e) {
            android.util.Log.w("App", "空闲回落启动失败", e);
        }
        // 前台/后台可见性：切后台也按事故处理
        try {
            com.xiaoli.xhzx.classcaller.core.AppVisibility.install(this);
        } catch (Throwable e) {
            android.util.Log.w("App", "可见性跟踪启动失败", e);
        }
        // 开机/更新后软性把界面拉回前台（不用 Kiosk，只 startActivity）
        try {
            com.xiaoli.xhzx.classcaller.core.BootLaunch.schedule(this);
        } catch (Throwable e) {
            android.util.Log.w("App", "开机拉起安排失败", e);
        }
        // 录制引擎：常开环形缓冲 + 事故定格。是否真的编码由配置项 rec_on 决定。
        try {
            com.xiaoli.xhzx.classcaller.core.Rec.get(this).start();
        } catch (Throwable e) {
            android.util.Log.w("App", "录制引擎启动失败", e);
        }
        // 电源守护：拔掉充电线 → 语音告警 + 触发事故录像
        try {
            com.xiaoli.xhzx.classcaller.core.PowerWatch.start(this);
        } catch (Throwable e) {
            android.util.Log.w("App", "电源守护启动失败", e);
        }
    }
}
