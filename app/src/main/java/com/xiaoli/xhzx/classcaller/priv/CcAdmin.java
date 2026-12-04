package com.xiaoli.xhzx.classcaller.priv;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 设备管理员接收器。
 *
 * <p>两条提权路线都会用到它：
 * <ul>
 *   <li><b>本机是设备所有者</b>：用 {@code adb shell dpm set-device-owner
 *       com.xiaoli.xhzx.classcaller/.priv.CcAdmin} 把本 App 设成 device owner；</li>
 *   <li><b>通过 Dhizuku</b>：把本 App 作为「代理」交给 Dhizuku 的设备所有者权限来执行
 *       （见 {@link Priv}），此时不需要本 App 自己是设备所有者。</li>
 * </ul>
 */
public class CcAdmin extends DeviceAdminReceiver {

    @Override
    public void onEnabled(Context context, Intent intent) {
        super.onEnabled(context, intent);
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        super.onDisabled(context, intent);
    }
}
