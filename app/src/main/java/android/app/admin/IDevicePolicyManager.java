package android.app.admin;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;

/**
 * 编译期占位类。
 *
 * <p>作用：让我们的代码能写 {@code IDevicePolicyManager.Stub.asInterface(binder)}。
 * {@code android.app.admin} 属于 boot classpath，运行时**框架真类优先命中**，
 * 所以这里的 {@code asInterface} 永远不会被执行——它会抛 UnsupportedOperationException。
 *
 * <p>好处：Parcel 编组和 transaction code 全部由设备自身的 framework 生成，
 * 天然跟随 Android 版本，不需要维护任何「版本 → 事务号」对照表。
 */
public interface IDevicePolicyManager extends IInterface {

    abstract class Stub extends Binder implements IDevicePolicyManager {

        public static IDevicePolicyManager asInterface(IBinder obj) {
            // 运行时走不到这里（被 boot classpath 的同名真类覆盖）
            throw new UnsupportedOperationException("compile-time stub only");
        }
    }
}
