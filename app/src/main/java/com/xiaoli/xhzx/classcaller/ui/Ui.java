package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** 界面小工具：toast、线程切换、简易双行列表适配器、输入框对话框。 */
public final class Ui {

    private Ui() {
    }

    public interface Str {
        void on(String value);
    }

    public static void toast(final Context ctx, final String msg) {
        if (ctx == null || msg == null) {
            return;
        }
        run(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
                } catch (Exception ignored) {
                }
            }
        });
    }

    public static void run(Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    public static int dp(Context ctx, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }

    public static void alert(Context ctx, String title, String msg) {
        try {
            new AlertDialog.Builder(ctx)
                    .setTitle(title)
                    .setMessage(msg)
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Exception e) {
            toast(ctx, title + "：" + msg);
        }
    }

    public static void confirm(Context ctx, String title, String msg, final Runnable ok) {
        try {
            new AlertDialog.Builder(ctx)
                    .setTitle(title)
                    .setMessage(msg)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            if (ok != null) {
                                ok.run();
                            }
                        }
                    })
                    .show();
        } catch (Exception ignored) {
        }
    }

    public static void input(final Context ctx, String title, String hint, String def,
                             final Str cb) {
        try {
            final EditText et = new EditText(ctx);
            et.setHint(hint == null ? "" : hint);
            if (def != null) {
                et.setText(def);
            }
            et.setInputType(InputType.TYPE_CLASS_TEXT);
            LinearLayout box = new LinearLayout(ctx);
            box.setPadding(dp(ctx, 18), dp(ctx, 8), dp(ctx, 18), 0);
            box.addView(et, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            new AlertDialog.Builder(ctx)
                    .setTitle(title)
                    .setView(box)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            if (cb != null) {
                                cb.on(et.getText() == null ? "" : et.getText().toString());
                            }
                        }
                    })
                    .show();
        } catch (Exception ignored) {
        }
    }

    /** 双行列表：第一行主文本加粗，第二行灰色小字。 */
    public static final class Rows extends BaseAdapter {

        private final Context ctx;
        private final List<String[]> rows = new ArrayList<String[]>();

        public Rows(Context ctx) {
            this.ctx = ctx;
        }

        public void set(List<String[]> data) {
            rows.clear();
            if (data != null) {
                rows.addAll(data);
            }
            notifyDataSetChanged();
        }

        public String[] get(int i) {
            return rows.get(i);
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout root;
            TextView t1;
            TextView t2;
            if (convertView == null) {
                root = new LinearLayout(ctx);
                root.setOrientation(LinearLayout.VERTICAL);
                root.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
                t1 = new TextView(ctx);
                t1.setTextSize(15);
                t1.setTextColor(Color.parseColor("#1B2233"));
                t2 = new TextView(ctx);
                t2.setTextSize(12);
                t2.setTextColor(Color.parseColor("#6B7688"));
                root.addView(t1);
                root.addView(t2);
                root.setTag(new TextView[]{t1, t2});
            } else {
                root = (LinearLayout) convertView;
                TextView[] tags = (TextView[]) root.getTag();
                t1 = tags[0];
                t2 = tags[1];
            }
            String[] r = rows.get(position);
            t1.setText(r.length > 0 && r[0] != null ? r[0] : "");
            if (r.length > 1 && r[1] != null && r[1].length() > 0) {
                t2.setVisibility(View.VISIBLE);
                t2.setText(r[1]);
            } else {
                t2.setVisibility(View.GONE);
            }
            return root;
        }
    }

    public static TextView tabView(Activity activity, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12));
        return tv;
    }
}
