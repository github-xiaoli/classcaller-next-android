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
        CrashLog.install(this);
        Core.ensure(this);
    }
}
