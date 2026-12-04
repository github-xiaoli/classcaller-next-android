package com.xiaoli.xhzx.classcaller.ui;

import android.content.Context;

import com.xiaoli.xhzx.classcaller.Core;
import com.xiaoli.xhzx.classcaller.core.ApiError;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 把「后台线程调命令 + 回主线程更新界面」这套模板收成一个方法。
 *
 * <p>所有界面操作都走 {@link Core#api} 的同一张命令表，和浏览器端拿到的数据完全一致。
 */
public final class ApiTask {

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);

    private ApiTask() {
    }

    public interface Ok {
        void on(JSONObject data);
    }

    public interface Err {
        void on(String code, String message);
    }

    public static void run(final Context ctx, final String cmd, final JSONObject payload,
                           final Ok ok, final Err err) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject data = Core.api(ctx).dispatch(cmd, payload, true);
                    if (ok != null) {
                        Ui.run(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    ok.on(data);
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                    }
                } catch (final ApiError e) {
                    if (err != null) {
                        Ui.run(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    err.on(e.code, e.getMessage());
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                    } else {
                        Ui.toast(ctx, e.getMessage());
                    }
                } catch (final Throwable e) {
                    if (err != null) {
                        Ui.run(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    err.on("internal", String.valueOf(e.getMessage()));
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                    } else {
                        Ui.toast(ctx, "出错了：" + e.getMessage());
                    }
                }
            }
        });
    }

    public static void run(final Context ctx, final String cmd, final Ok ok) {
        run(ctx, cmd, null, ok, null);
    }

    /** 带参数、不关心错误细节（错误直接 toast）。 */
    public static void run(final Context ctx, final String cmd, final JSONObject payload,
                           final Ok ok) {
        run(ctx, cmd, payload, ok, null);
    }

    /** 只关心成败的调用。 */
    public static void fire(final Context ctx, final String cmd, final JSONObject payload,
                            final String okToast) {
        run(ctx, cmd, payload, new Ok() {
            @Override
            public void on(JSONObject data) {
                if (okToast != null) {
                    Ui.toast(ctx, okToast);
                }
            }
        }, null);
    }
}
