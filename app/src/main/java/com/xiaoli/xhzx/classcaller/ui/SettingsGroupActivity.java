package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.R;

/**
 * 二级设置页：复用 {@link SettingsTab} 的全部控件与逻辑，但只显示其中一组。
 *
 * <p>做法是把整套设置 inflate 出来，然后把不属于本组的分块 {@code GONE} 掉——
 * 这样每个分类都是独立一页，又不用把 1200 行的设置有逻辑拆成七份。
 */
public class SettingsGroupActivity extends Activity {

    public static final String EXTRA_GROUP = "group";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String group = getIntent() == null ? "" : getIntent().getStringExtra(EXTRA_GROUP);
        if (group == null) {
            group = "";
        }

        SettingsTab tab = new SettingsTab(this);
        View settingsView = tab.view();

        // 【关键】必须把配置绑定到控件上，否则输入框/下拉全是空的，
        // 看起来能点、其实一保存就把空值写回去 —— 这就是"设置全不能用"的原因。
        try {
            tab.refresh();
            tab.refreshPriv();
            tab.refreshPermState();
        } catch (Throwable e) {
            android.util.Log.w("SettingsGroup", "绑定设置数据失败", e);
        }

        int probe = probeId(group);
        hideOthers(settingsView, probe);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F6F7F9"));

        // 顶部返回栏
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(Color.parseColor("#1E293B"));
        head.setPadding(dp(12), dp(8), dp(12), dp(8));
        Button back = new Button(this);
        back.setText("← 返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        head.addView(back);
        TextView title = new TextView(this);
        title.setText("  " + titleOf(group));
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        head.addView(title);
        root.addView(head);

        root.addView(settingsView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private String titleOf(String group) {
        switch (group) {
            case "personal": return "个性化与播报";
            case "network": return "网络与连接";
            case "priv": return "设备保护（提权）";
            case "more": return "名条 / 监控 / 日志";
            case "about": return "关于与本机信息";
            case "update": return "软件更新";
            case "perm": return "权限";
            default: return "设置";
        }
    }

    /** 用每个分组里必然存在的控件 id 作为“探针”，决定这一块要不要显示。 */
    private int probeId(String group) {
        switch (group) {
            case "personal": return R.id.set_phrase;
            case "network": return R.id.net_lan;
            case "priv": return R.id.priv_state;
            case "more": return R.id.btn_goto_roster;
            case "about": return R.id.about_version;
            case "update": return R.id.update_state;
            case "perm": return R.id.perm_state;
            default: return 0;
        }
    }

    /** 把不含探针 id 的分块全部隐藏。 */
    private void hideOthers(View settingsView, int probe) {
        if (probe == 0 || !(settingsView instanceof ViewGroup)) {
            return;
        }
        ViewGroup scroll = (ViewGroup) settingsView;
        if (scroll.getChildCount() == 0 || !(scroll.getChildAt(0) instanceof ViewGroup)) {
            return;
        }
        ViewGroup inner = (ViewGroup) scroll.getChildAt(0);
        for (int i = 0; i < inner.getChildCount(); i++) {
            View child = inner.getChildAt(i);
            boolean keep = child.findViewById(probe) != null;
            child.setVisibility(keep ? View.VISIBLE : View.GONE);
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** 供菜单页调用。 */
    public static Intent intent(Activity from, String group) {
        Intent i = new Intent(from, SettingsGroupActivity.class);
        i.putExtra(EXTRA_GROUP, group);
        return i;
    }
}
