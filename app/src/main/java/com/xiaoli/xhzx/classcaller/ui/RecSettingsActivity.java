package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Rec;
import com.xiaoli.xhzx.classcaller.http.LocalHttp;

/**
 * 录制相关的设置子页：把三块功能拆成三个子菜单，避免全塞在设置页里。
 *
 * <ul>
 *   <li>录制：开关 / 码率 / 帧率 / 分段 / 存储估算</li>
 *   <li>事故录像：声响、画面突变、断电告警、灵敏度、保留天数、解除限制密码</li>
 *   <li>录播课：开始 / 结束 / 命名 / 查看归档</li>
 * </ul>
 */
public class RecSettingsActivity extends Activity {

    private static final String[] TABS = {"录制", "事故录像", "录播课"};

    private LinearLayout tabBar;
    private LinearLayout content;
    private int tab = 0;

    private TextView estView;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F6F7F9"));

        // 顶部返回 + 标题
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBackgroundColor(Color.parseColor("#1E293B"));
        head.setPadding(dp(12), dp(10), dp(12), dp(10));
        head.setGravity(Gravity.CENTER_VERTICAL);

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
        title.setText("  录制设置");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        head.addView(title);
        root.addView(head);

        // 子菜单（三块功能各一栏）
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(Color.WHITE);
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            Button t = new Button(this);
            t.setText(TABS[i]);
            t.setTextSize(15);
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tab = idx;
                    render();
                }
            });
            tabBar.addView(t);
        }
        root.addView(tabBar);

        ScrollView sc = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(16), dp(16), dp(16));
        sc.addView(content);
        root.addView(sc);

        setContentView(root);
        render();
    }

    private void render() {
        content.removeAllViews();
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            Button t = (Button) tabBar.getChildAt(i);
            boolean on = i == tab;
            t.setBackgroundColor(on ? Color.parseColor("#1D4ED8") : Color.WHITE);
            t.setTextColor(on ? Color.WHITE : Color.parseColor("#1F2430"));
        }
        if (tab == 0) {
            buildRecordTab();
        } else if (tab == 1) {
            buildIncidentTab();
        } else {
            buildLessonTab();
        }
    }

    // ------------------------------------------------------------ 录制
    private void buildRecordTab() {
        final Cfg c = Cfg.get(this);
        final Rec rec = Rec.get(this);

        content.addView(sectionTitle("录制开关"));
        final CheckBox on = check("开启录制（常开环形缓冲，只保留最近 3 分钟）", c.bool("rec_on"));
        on.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton v, boolean checked) {
                rec.setEnabled(checked);
                refreshEstimate();
            }
        });
        content.addView(on);

        content.addView(sectionTitle("视频码率（越高越清晰，越占空间）"));
        final TextView bpsLabel = new TextView(this);
        bpsLabel.setTextSize(14);
        content.addView(bpsLabel);
        final SeekBar bps = new SeekBar(this);
        bps.setMax(34);   // 600k ~ 4000k，步进 100k
        bps.setProgress(Math.max(0, Math.min(34, (c.num("rec_bps") / 100000) - 6)));
        final Runnable showBps = new Runnable() {
            @Override
            public void run() {
                int kbps = (bps.getProgress() + 6) * 100;
                bpsLabel.setText("当前：" + kbps + " kbps ≈ " + (kbps * 3600 / 8 / 1024) + " MB/小时");
            }
        };
        showBps.run();
        bps.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { showBps.run(); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) {
                put("rec_bps", (s.getProgress() + 6) * 100000);
                refreshEstimate();
            }
        });
        content.addView(bps);

        content.addView(sectionTitle("帧率 / 分段 / 连续录像"));

        content.addView(fieldLabel("录制帧率（1~30，默认 10）",
                "每秒录几帧。低帧率更省空间，10 帧足够看画面。"));
        final EditText fps = number("", c.num("rec_fps"));
        content.addView(fps);

        content.addView(fieldLabel("分段秒数（2~30，默认 5）",
                "每隔多少秒切一个文件。越短越抗断电，但文件数量更多。"));
        final EditText seg = number("", c.num("rec_seg_sec"));
        content.addView(seg);

        content.addView(fieldLabel("连续录像保留天数（0 = 关闭）",
                "0 表示只保留最近 3 分钟环形缓冲；填 1~30 会按天保留可回放的分段。"));
        final EditText cont = number("", c.num("rec_cont_days"));
        content.addView(cont);

        estView = new TextView(this);
        estView.setTextSize(13);
        estView.setTextColor(Color.parseColor("#6B7280"));
        estView.setPadding(0, dp(12), 0, dp(12));
        content.addView(estView);

        content.addView(primary("保存录制设置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                put("rec_fps", parseInt(fps, 10));
                put("rec_seg_sec", parseInt(seg, 5));
                put("rec_cont_days", parseInt(cont, 0));
                refreshEstimate();
                Ui.toast(RecSettingsActivity.this, "已保存");
            }
        }));
        content.addView(ghost("打开录制与回放网页", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWeb("rec");
            }
        }));
        refreshEstimate();
    }

    // ------------------------------------------------------------ 事故录像
    private void buildIncidentTab() {
        final Cfg c = Cfg.get(this);
        content.addView(sectionTitle("触发条件（全部不用 AI）"));
        final CheckBox sound = check("异常声响（能量突变）", c.bool("rec_sound_on"));
        final CheckBox motion = check("画面突变（帧差面积）", c.bool("rec_motion_on"));
        final CheckBox power = check("断电警报（拔掉充电线时语音提醒插回）", c.bool("rec_power_alarm"));
        final CheckBox audio = check("把声音录进录像（关闭则只有画面）", c.bool("rec_audio"));
        content.addView(sound);
        content.addView(motion);
        content.addView(power);
        content.addView(audio);

        content.addView(sectionTitle("灵敏度（0 保守 · 1 中等 · 2 灵敏）"));
        final SeekBar sens = new SeekBar(this);
        sens.setMax(2);
        sens.setProgress(Math.max(0, Math.min(2, c.num("rec_motion_sensitivity"))));
        content.addView(sens);

        content.addView(fieldLabel("事故片段保留天数（默认 30）",
                "每次事故生成的前后各 3 分钟片段，超过天数会自动删除。"));
        final EditText keep = number("", c.num("rec_event_keep_days"));
        content.addView(keep);

        content.addView(primary("保存事故录像设置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                put("rec_sound_on", sound.isChecked());
                put("rec_motion_on", motion.isChecked());
                put("rec_power_alarm", power.isChecked());
                put("rec_audio", audio.isChecked());
                put("rec_motion_sensitivity", sens.getProgress());
                put("rec_event_keep_days", parseInt(keep, 30));
                Ui.toast(RecSettingsActivity.this, "已保存");
            }
        }));

        // 解除限制密码
        content.addView(sectionTitle("管理密码（进入设置 / 解除限制共用）"));
        final TextView hint = new TextView(this);
        hint.setTextSize(12);
        hint.setTextColor(Color.parseColor("#6B7280"));
        content.addView(hint);
        updatePwdHint(hint);
        final EditText pwd = new EditText(this);
        pwd.setHint("4~6 位数字（留空 = 不设密码）");
        pwd.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        content.addView(pwd);
        content.addView(primary("保存密码", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String np = pwd.getText() == null ? "" : pwd.getText().toString().trim();
                Cfg.setAdminPwd(RecSettingsActivity.this, np);
                pwd.setText("");
                updatePwdHint(hint);
                Ui.toast(RecSettingsActivity.this, np.length() == 0
                        ? "已取消密码（解除限制时会静默录像）" : "密码已设置");
            }
        }));
        content.addView(danger("重置密码（不验旧密码，但会静默录一段）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Cfg.setAdminPwd(RecSettingsActivity.this, "");
                try {
                    Rec.get(RecSettingsActivity.this).trigger("unlock");
                } catch (Throwable ignored) {
                }
                updatePwdHint(hint);
                Ui.toast(RecSettingsActivity.this, "密码已重置");
            }
        }));
    }

    // ------------------------------------------------------------ 录播课
    private void buildLessonTab() {
        final Cfg c = Cfg.get(this);
        final Rec rec = Rec.get(this);
        content.addView(sectionTitle("录播课录制（相机画面 + 麦克风声音）"));
        final EditText name = new EditText(this);
        name.setHint("课程名称（可留空，自动用时间命名）");
        content.addView(name);

        final TextView state = new TextView(this);
        state.setTextSize(14);
        state.setPadding(0, dp(8), 0, dp(8));
        content.addView(state);

        final Button btn = primary(rec.lessonRunning() ? "结束录课" : "开始录课", null);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!rec.lessonRunning()) {
                    boolean ok = rec.lessonStart(name.getText() == null
                            ? "" : name.getText().toString().trim());
                    Ui.toast(RecSettingsActivity.this, ok ? "开始录课" : "无法开始（可能空间不足或已在录）");
                } else {
                    String f = rec.lessonStop();
                    Ui.toast(RecSettingsActivity.this, f.length() == 0 ? "录课结束（文件未生成）"
                            : ("已归档：" + f));
                }
                render();
            }
        });
        content.addView(btn);
        state.setText(rec.lessonRunning() ? "正在录课中…" : "当前未录课");

        content.addView(fieldLabel("录播课保留天数（0 = 不自动删除）",
                "录课的归档文件默认一直保留；填天数后超过期限自动清理。"));
        final EditText lkeep = number("", c.num("rec_lesson_keep_days"));
        content.addView(lkeep);
        content.addView(primary("保存保留策略", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                put("rec_lesson_keep_days", parseInt(lkeep, 0));
                Ui.toast(RecSettingsActivity.this, "已保存");
            }
        }));
        content.addView(ghost("打开录制与回放网页（看列表/下载）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWeb("rec");
            }
        }));
    }

    // ------------------------------------------------------------ 工具
    private void updatePwdHint(TextView tv) {
        String p = Cfg.adminPwd(this);
        boolean set = p != null && p.trim().length() > 0;
        tv.setText(set
                ? "当前：已设管理密码（进设置要输；输对才解除限制且不录像）"
                : "当前：无密码（进入设置不校验；解除限制时会静默录一段事故录像）");
    }

    private void refreshEstimate() {
        if (estView == null) {
            return;
        }
        try {
            Rec rec = Rec.get(this);
            org.json.JSONObject e = rec.estimate();
            long free = rec.freeBytes();
            estView.setText("存储估算：每小时 " + mb(e.optLong("bytes_per_hour"))
                    + "，24 小时 " + mb(e.optLong("bytes_per_day"))
                    + "\n剩余空间 " + mb(free)
                    + "，按当前设置可录约 " + e.optDouble("days_24h", 0) + " 天"
                    + (e.optBoolean("enough_2days") ? "" : "（不足 2 天，建议降码率）"));
        } catch (Throwable ignored) {
        }
    }

    private static String mb(long bytes) {
        if (bytes <= 0) {
            return "0 MB";
        }
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        return gb >= 1 ? String.format(java.util.Locale.US, "%.1f GB", gb)
                : String.format(java.util.Locale.US, "%.0f MB", bytes / 1024.0 / 1024.0);
    }

    private void openWeb(String page) {
        try {
            String ip = com.xiaoli.xhzx.classcaller.core.NetUtil.primaryIp();
            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("http://" + ip + ":" + LocalHttp.port() + "/" + page)));
        } catch (Throwable e) {
            Ui.toast(this, "打不开：" + e.getMessage());
        }
    }

    private void put(String k, Object v) {
        java.util.Map<String, Object> m = new java.util.HashMap<String, Object>();
        m.put(k, v);
        Cfg.get(this).update(m);
    }

    private int parseInt(EditText et, int def) {
        try {
            return Integer.parseInt(et.getText().toString().trim());
        } catch (Exception e) {
            return def;
        }
    }

    private TextView sectionTitle(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor("#1F2430"));
        tv.setPadding(0, dp(14), 0, dp(6));
        return tv;
    }

    /** 输入框上方的说明：标题 + 一行小字解释。 */
    private View fieldLabel(String title, String hint) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, 0);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14);
        t.setTextColor(Color.parseColor("#1F2430"));
        box.addView(t);
        TextView s = new TextView(this);
        s.setText(hint);
        s.setTextSize(12);
        s.setTextColor(Color.parseColor("#6B7280"));
        box.addView(s);
        return box;
    }

    private CheckBox check(String s, boolean checked) {
        CheckBox cb = new CheckBox(this);
        cb.setText(s);
        cb.setTextSize(14);
        cb.setChecked(checked);
        return cb;
    }

    private EditText number(String hint, int value) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(String.valueOf(value));
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        return et;
    }

    private Button primary(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setBackgroundColor(Color.parseColor("#1D4ED8"));
        b.setTextColor(Color.WHITE);
        if (l != null) {
            b.setOnClickListener(l);
        }
        return b;
    }

    private Button ghost(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        if (l != null) {
            b.setOnClickListener(l);
        }
        return b;
    }

    private Button danger(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setBackgroundColor(Color.parseColor("#B91C1C"));
        b.setTextColor(Color.WHITE);
        if (l != null) {
            b.setOnClickListener(l);
        }
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
