package com.xiaoli.xhzx.classcaller.priv;

import android.content.ComponentName;
import android.content.Context;
import android.os.Parcel;
import android.os.IBinder;
import android.os.RemoteException;

/**
 * Dhizuku 用户服务：**这段代码跑在 Dhizuku 的设备所有者进程里**。
 *
 * <p>Dhizuku 会用 {@code createPackageContext(CONTEXT_INCLUDE_CODE)} 把本类加载进它自己的进程
 * （uid 就是设备所有者），所以这里 {@code getSystemService(DEVICE_POLICY_SERVICE)} 拿到的
 * DevicePolicyManager 天然拥有设备所有者权限——这就是「通过 Dhizuku 拿设备所有者能力」的正路。
 *
 * <p>不使用 AIDL 生成代码：直接继承 {@link android.os.Binder} 并自定义事务号，
 * 这样既不会被 Dhizuku 内部的 create/destroy 事务号（+1/+2）撞车，也少一层构建依赖。
 */
public class CcUserService extends android.os.Binder {

    static final String DESCRIPTOR = "com.xiaoli.xhzx.classcaller.priv.ICcUserService";

    /** 事务号从 100 开始，避开系统与 Dhizuku 自用的低位事务号。 */
    static final int TX_STATE = 100;
    static final int TX_APPLY = 101;
    static final int TX_CLEAR = 102;
    /** 静默安装 APK（参数：apk 路径 + 是否需要恢复「禁装应用」限制）。 */
    static final int TX_INSTALL = 103;

    private final Context context;

    public CcUserService(Context context) {
        this.context = context;
    }

    public CcUserService() {
        this(null);
    }

    @Override
    public String getInterfaceDescriptor() {
        return DESCRIPTOR;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        try {
            if (code == TX_STATE || code == TX_APPLY || code == TX_CLEAR || code == TX_INSTALL) {
                if (data != null) {
                    data.enforceInterface(DESCRIPTOR);
                }
            }
            if (code == TX_STATE) {
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeString(Protect.stateJson(context));
                }
                return true;
            }
            if (code == TX_APPLY) {
                String options = data == null ? "{}" : data.readString();
                String result = Protect.apply(context, options);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeString(result);
                }
                return true;
            }
            if (code == TX_INSTALL) {
                // 传文件描述符而不是路径：跨进程读不到对方的私有目录
                android.os.ParcelFileDescriptor pfd = data == null ? null
                        : data.readFileDescriptor();
                boolean restore = data != null && data.readInt() != 0;
                String result = Protect.installApk(context, pfd, restore);
                try {
                    if (pfd != null) {
                        pfd.close();
                    }
                } catch (Throwable ignored) {
                }
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeString(result);
                }
                return true;
            }
            if (code == TX_CLEAR) {
                String result = Protect.clear(context);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeString(result);
                }
                return true;
            }
        } catch (Throwable e) {
            if (reply != null) {
                try {
                    reply.writeException(new RuntimeException(e));
                } catch (Exception ignored) {
                }
            }
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    // ================================================================== 客户端
    /** 客户端封装：把跨进程调用收成两个方法。 */
    static final class Client {
        private final IBinder binder;

        Client(IBinder binder) {
            this.binder = binder;
        }

        String state() {
            return call(TX_STATE, null);
        }

        String apply(String optionsJson) {
            return call(TX_APPLY, optionsJson);
        }

        String clear() {
            return call(TX_CLEAR, null);
        }

        String installApk(java.io.File apk, boolean restoreInstallBlock) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            android.os.ParcelFileDescriptor pfd = null;
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                pfd = android.os.ParcelFileDescriptor.open(apk,
                        android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                data.writeFileDescriptor(pfd.getFileDescriptor());
                data.writeInt(restoreInstallBlock ? 1 : 0);
                binder.transact(TX_INSTALL, data, reply, 0);
                reply.readException();
                return reply.readString();
            } catch (Throwable e) {
                return "{\"ok\":false,\"error\":\"" + String.valueOf(e.getMessage()).replace("\"", "'") + "\"}";
            } finally {
                data.recycle();
                reply.recycle();
                try {
                    if (pfd != null) {
                        pfd.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private String call(int code, String arg) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                if (code == TX_APPLY) {
                    data.writeString(arg == null ? "{}" : arg);
                }
                binder.transact(code, data, reply, 0);
                reply.readException();
                return reply.readString();
            } catch (Throwable e) {
                return "{\"ok\":false,\"error\":\"" + String.valueOf(e.getMessage()).replace("\"", "'") + "\"}";
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    }

    static ComponentName ownerAdmin(Context ctx) {
        try {
            android.app.admin.DevicePolicyManager dpm =
                    (android.app.admin.DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm == null) {
                return null;
            }
            java.util.List<ComponentName> admins = dpm.getActiveAdmins();
            if (admins == null) {
                return null;
            }
            for (ComponentName c : admins) {
                if (dpm.isDeviceOwnerApp(c.getPackageName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
