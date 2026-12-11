package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 设置首页（一级菜单）：只放分类，点进去才是具体设置。
 *
 * <p>原来的设置页是一整条很长的滚动列表，老师要滑半天才能找到想改的东西；
 * 这里拆成"分类入口"，每一项再进二级页（{@link SettingsGroupActivity} / {@link RecSettingsActivity}）。
 */
public class SettingsMenuTab {

    private final Activity a;
    private final View root;

    public SettingsMenuTab(Activity a) {
        this.a = a;
        ScrollView sc = new ScrollView(a);
        sc.setBackgroundColor(Color.parseColor("#F6F7F9"));
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        sc.addView(box);

        box.addView(head("个性化与播报", "叫号播报话术、播放次数、提示音、音量", "personal"));
        box.addView(head("网络与连接", "局域网端口与 PIN、信令地址、开机自启", "network"));
        box.addView(head("设备保护（提权）", "禁止改音量/装应用、Kiosk、Dhizuku 授权", "priv"));
        box.addView(head("录制与事故录像", "环形缓冲、事故触发、断电警报、录播课", "rec"));
        box.addView(head("名条 / 监控 / 日志", "名条管理、本机预览监控、运行日志", "more"));
        box.addView(head("软件更新", "更新策略、检查更新、内测通道", "update"));
        box.addView(head("关于与本机信息", "版本号、一键自检、设备信息", "about"));
        box.addView(head("权限", "相机/麦克风/存储等权限状态", "perm"));

        // 开机回前台需要"悬浮窗"权限（Android 10+ 的系统限制）
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView t1 = new TextView(a);
        t1.setText("开机自动回到前台");
        t1.setTextSize(17);
        t1.setTextColor(Color.parseColor("#1F2430"));
        row.addView(t1);
        TextView t2 = new TextView(a);
        boolean ok = com.xiaoli.xhzx.classcaller.core.BootLaunch.canDrawOverlays(a);
        t2.setText(ok ? "悬浮窗权限：已授权 ✅ 开机后会自动把叫号界面拉回前台"
                : "悬浮窗权限：未授权 ⚠️ 点此授权（Android 10+ 不加这项，后台拉不起界面）");
        t2.setTextSize(12);
        t2.setTextColor(Color.parseColor(ok ? "#15803D" : "#B91C1C"));
        row.addView(t2);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                com.xiaoli.xhzx.classcaller.core.BootLaunch.requestOverlay(a);
            }
        });
        box.addView(row);

        this.root = sc;
    }

    public View view() {
        return root;
    }

    /* 一级菜单没有需要刷新的状态；保留同名方法，MainActivity 调用时不会报错。 */

    public void refresh() {
    }

    public void refreshPriv() {
    }

    public void refreshPermState() {
    }

    private View head(String title, String sub, final String group) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), Color.parseColor("#E3E6EA"));
        row.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(17);
        t.setTextColor(Color.parseColor("#1F2430"));
        texts.addView(t);
        TextView s = new TextView(a);
        s.setText(sub);
        s.setTextSize(12);
        s.setTextColor(Color.parseColor("#6B7280"));
        s.setPadding(0, dp(3), 0, 0);
        texts.addView(s);
        row.addView(texts);

        TextView arrow = new TextView(a);
        arrow.setText("›");
        arrow.setTextSize(22);
        arrow.setTextColor(Color.parseColor("#9CA3AF"));
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if ("rec".equals(group)) {
                    a.startActivity(new android.content.Intent(a, RecSettingsActivity.class));
                } else {
                    a.startActivity(SettingsGroupActivity.intent(a, group));
                }
            }
        });
        return row;
    }

    private int dp(int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density);
    }
}
