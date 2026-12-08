package com.xiaoli.xhzx.classcaller.priv;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 设备管理员接收器。
 *
 * <p>为什么需要它：Dhizuku 的「用户服务」在部分 ROM（例如华为 EMUI 9）上会因为
 * {@code app_process + ActivityThread.systemMain()} 取不到主题资源而崩溃，
 * 导致本 App 永远拿不到设备所有者能力。
 *
 * <p>所以本 App 也支持**自己当设备所有者**：
 * 用 adb 执行 {@code dpm set-device-owner com.xiaoli.xhzx.classcaller/.priv.CcAdminReceiver}
 * 之后，{@link Priv} 会检测到「我就是 DO」，直接在本进程调用 DevicePolicyManager，
 * 完全不需要 Dhizuku。
 */
public class CcAdminReceiver extends DeviceAdminReceiver {

    private static final String TAG = "CcAdmin";

    @Override
    public void onEnabled(Context context, Intent intent) {
        super.onEnabled(context, intent);
        Log.i(TAG, "设备管理员已启用");
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        super.onDisabled(context, intent);
        Log.i(TAG, "设备管理员已停用");
    }
}
