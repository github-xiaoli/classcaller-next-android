package com.xiaoli.xhzx.classcaller;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机自启：把 P2P 信令和局域网服务先拉起来（不等用户点开界面）。
 *
 * <p>说明：本 App 作为「主屏幕应用」时，开机后系统本来就会拉起桌面（也就是本 App）；
 * 这个接收器是为了覆盖「用户没把它设成桌面、但希望后台服务自己起来」的情况。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = intent == null ? "" : intent.getAction();
            if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                    && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                    && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                return;
            }
            if (!Core.startAllowed(context)) {
                return;
            }
            Core.ensure(context);
            Core.start(context);
        } catch (Throwable ignored) {
        }
    }
}
