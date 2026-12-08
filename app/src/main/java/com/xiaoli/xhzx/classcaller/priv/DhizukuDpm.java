package com.xiaoli.xhzx.classcaller.priv;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.reflect.Field;

/**
 * Dhizuku「直连」通道：把 DevicePolicyManager 内部的 {@code mService} 换成
 * {@code Dhizuku.binderWrapper(原binder)}，之后所有 dpm.xxx() 调用都会由 Dhizuku
 * 在它自己的特权进程里以设备所有者身份执行。
 *
 * <p>为什么不用 Dhizuku 的「用户服务」：那条路会在华为/荣耀等 ROM 上 fork 一个
 * {@code app_process} 裸进程并调用 {@code ActivityThread.systemMain()}，
 * EMUI 的 HwResources 在那里取不到主题资源会直接崩溃，导致服务永远连不上。
 * 本类全程只做一次普通 Binder 调用，不 fork 进程、不碰 Resources.getSystem()。
 */
public final class DhizukuDpm {

    private static final String TAG = "DhizukuDpm";

    private static DevicePolicyManager wrapped;
    private static Context dpContext;
    private static String error = "尚未初始化";

    private DhizukuDpm() {
    }

    /** 上次失败的具体原因，用于界面提示和日志。 */
    public static String error() {
        return error;
    }

    /** 包装后的 DPM（调用它的方法即以设备所有者身份执行）。 */
    public static DevicePolicyManager dpm() {
        return wrapped;
    }

    /** 以「设备所有者包名」为身份构造的 Context，传给 Protect 使用。 */
    public static Context dpCtx() {
        return dpContext;
    }

    public static void reset() {
        wrapped = null;
        dpContext = null;
        error = "尚未初始化";
    }

    /** 建链 + 包装。成功返回 true；失败把原因写进 {@link #error()}。 */
    public static synchronized boolean ready(Context host) {
        if (wrapped != null) {
            return true;
        }
        try {
            if (!com.rosan.dhizuku.api.Dhizuku.init(host)) {
                error = "Dhizuku 未初始化（未安装或未激活）";
                return false;
            }
            if (!com.rosan.dhizuku.api.Dhizuku.isPermissionGranted()) {
                error = "Dhizuku 未授权给本应用";
                return false;
            }
            ComponentName owner = com.rosan.dhizuku.api.Dhizuku.getOwnerComponent();
            if (owner == null) {
                error = "拿不到设备所有者组件";
                return false;
            }

            // 反射私有字段前先尝试解除隐藏 API 限制（API 28+ 才需要）
            exemptHiddenApi();

            Context c = host.createPackageContext(owner.getPackageName(),
                    Context.CONTEXT_IGNORE_SECURITY);
            DevicePolicyManager dpm =
                    (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm == null) {
                error = "取不到 DevicePolicyManager";
                return false;
            }

            Field f = dpm.getClass().getDeclaredField("mService");
            f.setAccessible(true);
            Object old = f.get(dpm);
            IBinder oldBinder;
            if (old instanceof IInterface) {
                oldBinder = ((IInterface) old).asBinder();
            } else if (old instanceof IBinder) {
                oldBinder = (IBinder) old;
            } else {
                error = "mService 类型不认识：" + (old == null ? "null" : old.getClass().getName());
                return false;
            }

            IBinder wrappedBinder = com.rosan.dhizuku.api.Dhizuku.binderWrapper(oldBinder);
            if (wrappedBinder == null) {
                error = "Dhizuku.binderWrapper 返回空";
                return false;
            }
            Object newInterface =
                    android.app.admin.IDevicePolicyManager.Stub.asInterface(wrappedBinder);
            f.set(dpm, newInterface);

            wrapped = dpm;
            dpContext = c;
            error = "";
            Log.i(TAG, "Dhizuku 直连通道就绪，owner=" + owner.flattenToShortString());
            return true;
        } catch (Throwable e) {
            error = e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : "：" + e.getMessage());
            Log.w(TAG, "Dhizuku 直连通道建立失败", e);
            wrapped = null;
            dpContext = null;
            return false;
        }
    }

    /**
     * 尝试解除隐藏 API 反射限制。
     * 只在 API 28~30 上可靠；高版本失败也不要紧，外层会捕获并降级。
     */
    private static void exemptHiddenApi() {
        if (android.os.Build.VERSION.SDK_INT < 28) {
            return;
        }
        try {
            org.lsposed.hiddenapibypass.HiddenApiBypass.setHiddenApiExemptions("");
            Log.i(TAG, "已用 HiddenApiBypass 解除限制");
            return;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> vmClass = Class.forName("dalvik.system.VMRuntime");
            Object vm = vmClass.getMethod("getRuntime").invoke(null);
            vmClass.getMethod("setHiddenApiExemptions", String[].class)
                    .invoke(vm, (Object) new String[]{"L"});
            Log.i(TAG, "已申请隐藏 API 豁免");
        } catch (Throwable e) {
            Log.i(TAG, "隐藏 API 豁免不可用（可忽略）：" + e);
        }
    }
}
