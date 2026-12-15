package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.core.PowerWatch;

/**
 * 断电告警界面：全屏红底、大字提示、一个「停止」按钮。
 *
 * <p>用户要求："切换到新界面，可点击停止按钮，播报 3 次"。
 * 界面自己不做播报，播报由 {@link PowerWatch} 负责（连手机主界面被切走也能继续）。
 */
public class AlarmActivity extends Activity {

    /** 当前正在显示的告警界面（插电后要被 PowerWatch 直接关掉）。 */
    public static volatile AlarmActivity CURRENT;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        CURRENT = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.parseColor("#7f1d1d"));
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#b91c1c"));
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(40), dp(40), dp(40), dp(40));

        TextView title = new TextView(this);
        title.setText("电源被断开");
        title.setTextColor(Color.WHITE);
        title.setTextSize(48);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("请插回电源线\n（插回后自动停止报警）");
        sub.setTextColor(Color.parseColor("#fee2e2"));
        sub.setTextSize(24);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(24), 0, dp(24));
        root.addView(sub);

        Button stop = new Button(this);
        stop.setText("停 止");
        stop.setTextSize(26);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PowerWatch.stopAlarm(AlarmActivity.this);
                finish();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(280), dp(88));
        lp.topMargin = dp(24);
        root.addView(stop, lp);

        setContentView(root);
    }

    @Override
    protected void onDestroy() {
        if (CURRENT == this) {
            CURRENT = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 插回电源后（用户可能自己插回去）自动关闭
        if (!PowerWatch.isAlarming()) {
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        // 不允许用返回键悄悄关掉，必须点「停止」
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
