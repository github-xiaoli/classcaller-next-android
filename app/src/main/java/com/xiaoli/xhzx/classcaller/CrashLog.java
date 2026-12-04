package com.xiaoli.xhzx.classcaller;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃日志：教室设备没人看着，出事必须有据可查。
 * 只写本机私有目录（files/crash.log），不外传。
 */
public final class CrashLog {

    public static final String TAG = "ClassCaller";
    private static final String FILE_NAME = "crash.log";

    private CrashLog() {
    }

    public static void install(final Context ctx) {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    write(ctx, t, e);
                } catch (Throwable ignored) {
                    // 走到这里说明已经没救了，别在崩溃处理里再崩
                }
                if (prev != null) {
                    prev.uncaughtException(t, e);
                }
            }
        });
    }

    public static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    public static String read(Context ctx) {
        File f = file(ctx);
        if (!f.exists()) {
            return "";
        }
        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new java.io.FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            r.close();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static void clear(Context ctx) {
        try {
            File f = file(ctx);
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    public static void e(String tag, String msg, Throwable e) {
        Log.e(tag, msg, e);
        Context ctx = App.get();
        if (ctx != null && e != null) {
            append(ctx, tag + " " + msg + " " + Log.getStackTraceString(e));
        }
    }

    private static void write(Context ctx, Thread t, Throwable e) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println("时间: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date()));
        pw.println("线程: " + (t == null ? "?" : t.getName()));
        pw.println("设备: " + Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")");
        pw.println("版本: " + Core.VERSION_NAME);
        pw.println();
        e.printStackTrace(pw);
        pw.flush();
        append(ctx, sw.toString());
    }

    private static synchronized void append(Context ctx, String text) {
        try {
            File f = file(ctx);
            if (f.exists() && f.length() > 256 * 1024) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            Writer w = new FileWriter(f, true);
            w.write(text);
            w.write("\n----------------------------------------\n");
            w.close();
        } catch (Exception ignored) {
        }
    }
}
