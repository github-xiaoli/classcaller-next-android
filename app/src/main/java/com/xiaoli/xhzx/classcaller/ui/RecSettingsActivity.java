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

    private static final String[] TABS = {"常规录制", "事故录制", "录课"};

    private LinearLayout tabBar;
    private LinearLayout content;
    private int tab = 0;

    private TextView estView;
    /** 当前编辑中的清晰度/小时数（改了立刻重算存储估算）。 */
    private android.widget.Spinner curProfile;
    private EditText curHours;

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

    // ------------------------------------------------------------ ① 常规录制
    private void buildRecordTab() {
        final Cfg c = Cfg.get(this);
        final Rec rec = Rec.get(this);

        content.addView(sectionTitle("常规录制开关"));
        final CheckBox on = check("开启常规录制（滚动保留，可随时回放）", c.bool("rec_on"));
        on.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton v, boolean checked) {
                rec.setEnabled(checked);
                refreshEstimate();
                // 列表是渲染时快照，开关变化后重绘一次
                content.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        render();
                    }
                }, 1200);
            }
        });
        content.addView(on);

        content.addView(sectionTitle("录制参数"));
        content.addView(fieldLabel("录制清晰度",
                "保持 4:3，不裁画面；480P 省空间，1080P 最清楚。"));
        final android.widget.Spinner prof = profileSpinner(c.str("rec_profile"));
        content.addView(prof);

        content.addView(fieldLabel("使用哪个摄像头",
                "后置对着教室，前置对着讲台；换摄像头会立刻重开预览。"));
        final android.widget.Spinner camSpinner = cameraSpinner(c.num("rec_camera"));
        content.addView(camSpinner);

        content.addView(fieldLabel("帧数（1~30）", "每秒录几帧，10 帧足够看画面。"));
        final EditText fps = number("", c.num("rec_fps"));
        content.addView(fps);

        content.addView(fieldLabel("保存小时数（1~2400）",
                "滚动保留最近 N 小时，满了自动覆盖最旧的。"));
        final EditText hours = number("", c.num("rec_keep_hours"));
        content.addView(hours);

        curProfile = prof;
        curHours = hours;
        hours.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) { refreshEstimate(); }
        });
        prof.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p1, View v, int pos, long id) {
                refreshEstimate();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p1) { }
        });

        estView = new TextView(this);
        estView.setTextSize(13);
        estView.setTextColor(Color.parseColor("#374151"));
        estView.setPadding(0, dp(12), 0, dp(12));
        content.addView(estView);
        refreshEstimate();

        content.addView(primary("保存并应用", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int f = parseInt(fps, 10);
                int h = parseInt(hours, 24);
                if (f < 1 || f > 30) {
                    Ui.toast(RecSettingsActivity.this, "帧数请填 1~30");
                    return;
                }
                if (h < 1 || h > 2400) {
                    Ui.toast(RecSettingsActivity.this, "保存小时数请填 1~2400");
                    return;
                }
                put("rec_profile", profileValue(prof));
                put("rec_camera", camSpinner.getSelectedItemPosition() == 0 ? 0 : 1);
                put("rec_fps", f);
                put("rec_keep_hours", h);
                rec.reloadParams();
                refreshEstimate();
                Ui.toast(RecSettingsActivity.this, "已保存并应用");
            }
        }));
        content.addView(sectionTitle("最近录像"));
        addFileList("ring", "还没有录像（打开上面的开关就会开始录）");

        content.addView(ghost("打开录制与回放网页（远程查看/下载）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWeb("rec");
            }
        }));
    }

    // ------------------------------------------------------------ ② 事故录制
    private void buildIncidentTab() {
        final Cfg c = Cfg.get(this);

        content.addView(sectionTitle("哪些情况算事故（自动录下来）"));
        final CheckBox reset = check("重置密码（有人重置管理密码时）", c.bool("rec_inc_reset_pwd"));
        final CheckBox power = check("恶意断电（断电时同时发警报）", c.bool("rec_inc_power"));
        final CheckBox bg = check("退到后台", c.bool("rec_inc_background"));
        final CheckBox motion = check("画面变化", c.bool("rec_inc_motion"));
        content.addView(reset);
        content.addView(power);
        content.addView(bg);
        content.addView(motion);

        content.addView(sectionTitle("录制窗口与保留"));
        content.addView(fieldLabel("事故前（分钟）",
                "靠自动缓存实现，即使常规录制关着也能录到这段。"));
        final EditText pre = number("", c.num("rec_pre_min"));
        content.addView(pre);

        content.addView(fieldLabel("事故后（分钟）", "事故发生后继续录多久。"));
        final EditText post = number("", c.num("rec_post_min"));
        content.addView(post);

        content.addView(fieldLabel("保存天数（1~360，默认 30）",
                "超过天数的事故录像会自动删除。"));
        final EditText keep = number("", c.num("rec_event_keep_days"));
        content.addView(keep);

        content.addView(primary("保存事故录制设置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                put("rec_inc_reset_pwd", reset.isChecked());
                put("rec_inc_power", power.isChecked());
                put("rec_inc_background", bg.isChecked());
                put("rec_inc_motion", motion.isChecked());
                put("rec_pre_min", Math.max(1, parseInt(pre, 3)));
                put("rec_post_min", Math.max(0, parseInt(post, 3)));
                put("rec_event_keep_days", Math.max(1, parseInt(keep, 30)));
                Ui.toast(RecSettingsActivity.this, "已保存");
            }
        }));
        content.addView(sectionTitle("事故录像"));
        addFileList("event", "还没有事故录像");

        content.addView(ghost("立即手动存一段（按事故前/后设置）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Rec.get(RecSettingsActivity.this).trigger("manual");
                Ui.toast(RecSettingsActivity.this, "已触发，稍后可在网页里看");
            }
        }));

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
        content.addView(danger("重置密码（不验旧密码，但会按事故录一段）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Cfg.setAdminPwd(RecSettingsActivity.this, "");
                try {
                    if (Cfg.get(RecSettingsActivity.this).bool("rec_inc_reset_pwd")) {
                        Rec.get(RecSettingsActivity.this).trigger("reset_pwd");
                    }
                } catch (Throwable ignored) {
                }
                updatePwdHint(hint);
                Ui.toast(RecSettingsActivity.this, "密码已重置");
            }
        }));
    }

    // ------------------------------------------------------------ ③ 录课
    private void buildLessonTab() {
        final Cfg c = Cfg.get(this);
        final Rec rec = Rec.get(this);

        content.addView(sectionTitle("新建课程"));
        final EditText name = new EditText(this);
        name.setHint("课程名称（必填）");
        content.addView(name);

        final EditText teacher = new EditText(this);
        teacher.setHint("授课教师（选填）");
        content.addView(teacher);

        content.addView(fieldLabel("录制清晰度", "录课可以用和常规录制不同的清晰度。"));
        final android.widget.Spinner prof = profileSpinner(c.str("rec_lesson_profile"));
        content.addView(prof);

        content.addView(fieldLabel("帧数（1~30）", ""));
        final EditText fps = number("", c.num("rec_lesson_fps"));
        content.addView(fps);

        final TextView state = new TextView(this);
        state.setTextSize(14);
        state.setPadding(0, dp(8), 0, dp(8));
        state.setText(rec.lessonRunning() ? "● 正在录课中…" : "当前未录课");
        content.addView(state);

        final Button btn = primary(rec.lessonRunning() ? "结束录课" : "开始录课", null);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!rec.lessonRunning()) {
                    String nm = name.getText() == null ? "" : name.getText().toString().trim();
                    if (nm.length() == 0) {
                        Ui.toast(RecSettingsActivity.this, "课程名称必填");
                        return;
                    }
                    boolean ok = rec.lessonStart(nm,
                            teacher.getText() == null ? "" : teacher.getText().toString().trim(),
                            profileValue(prof), parseInt(fps, 10));
                    Ui.toast(RecSettingsActivity.this, ok ? "已开始录课" : "无法开始（空间不足或已在录）");
                } else {
                    String f = rec.lessonStop();
                    Ui.toast(RecSettingsActivity.this,
                            f.length() == 0 ? "录课结束（文件未生成）" : ("已归档：" + f));
                }
                render();
            }
        });
        content.addView(btn);

        content.addView(primary("保存默认参数", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                put("rec_lesson_profile", profileValue(prof));
                put("rec_lesson_fps", Math.max(1, parseInt(fps, 10)));
                Ui.toast(RecSettingsActivity.this, "已保存");
            }
        }));
        content.addView(sectionTitle("课程录像"));
        addFileList("lesson", "还没有课程录像");

        content.addView(ghost("打开录制与回放网页（远程查看/下载）", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWeb("rec");
            }
        }));
    }

    /**
     * 录像列表：勾选可批量删，点"播放"弹窗播放。
     *
     * @param kind ring / event / lesson
     */
    private void addFileList(final String kind, String emptyText) {
        final Rec rec = Rec.get(this);
        final android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        content.addView(box);

        java.util.List<org.json.JSONObject> files = new java.util.ArrayList<org.json.JSONObject>();
        try {
            if ("ring".equals(kind)) {
                org.json.JSONArray a = rec.listSegments(200);
                for (int i = a.length() - 1; i >= 0; i--) {
                    files.add(a.getJSONObject(i));
                }
            } else {
                org.json.JSONArray a = rec.listFiles("lesson".equals(kind));
                for (int i = 0; i < a.length(); i++) {
                    files.add(a.getJSONObject(i));
                }
            }
        } catch (Throwable ignored) {
        }

        java.util.Collections.sort(files, new java.util.Comparator<org.json.JSONObject>() {
            @Override
            public int compare(org.json.JSONObject a, org.json.JSONObject b) {
                return b.optString("name").compareTo(a.optString("name"));
            }
        });

        if (files.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(emptyText);
            empty.setTextSize(13);
            empty.setTextColor(Color.parseColor("#6B7280"));
            empty.setPadding(0, dp(6), 0, dp(6));
            box.addView(empty);
            Button refresh0 = ghost("刷新", null);
            refresh0.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    render();
                }
            });
            box.addView(refresh0);
            return;
        }

        // 常规录像：按时间调取（输入 时:分 就跳到那一段）
        if ("ring".equals(kind)) {
            android.widget.LinearLayout jr = new android.widget.LinearLayout(this);
            jr.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            jr.setGravity(Gravity.CENTER_VERTICAL);
            final EditText jt = new EditText(this);
            jt.setHint("按时间调取，例如 18:30");
            jt.setSingleLine(true);
            jt.setTextSize(13);
            jt.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            jr.addView(jt);
            Button jb = ghost("调取", null);
            jb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String want = jt.getText().toString().trim();
                    if (want.length() < 4) {
                        Ui.toast(RecSettingsActivity.this, "请输入时间，例如 18:30");
                        return;
                    }
                    String[] hp = want.split(":");
                    String hh = pad2(hp.length > 0 ? hp[0].trim() : "0");
                    String mm = pad2(hp.length > 1 ? hp[1].trim() : "0");
                    String target = hh + ":" + mm;
                    for (org.json.JSONObject f : files) {
                        long at = f.optLong("at", 0);
                        java.util.Calendar cal = java.util.Calendar.getInstance();
                        cal.setTimeInMillis(at);
                        String hm = pad2(String.valueOf(cal.get(java.util.Calendar.HOUR_OF_DAY)))
                                + ":" + pad2(String.valueOf(cal.get(java.util.Calendar.MINUTE)));
                        if (hm.equals(target)) {
                            playFile("ring", f.optString("name"), at);
                            return;
                        }
                    }
                    Ui.toast(RecSettingsActivity.this, "这个时间没有录像：" + target);
                }
            });
            jr.addView(jb);
            content.addView(jr);
        }

        // 按文件名搜索
        final EditText search = new EditText(this);
        search.setHint("按文件名搜索…");
        search.setSingleLine(true);
        search.setTextSize(13);
        content.addView(search);

        // 全选 + 批量删除
        android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
        bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        final CheckBox all = new CheckBox(this);
        all.setText("全选（" + files.size() + " 个）");
        all.setTextSize(13);
        bar.addView(all);
        final java.util.List<CheckBox> picks = new java.util.ArrayList<CheckBox>();
        final java.util.List<android.view.View> rows = new java.util.ArrayList<android.view.View>();
        String lastHourKey = "";
        final java.util.List<String> names = new java.util.ArrayList<String>();
        Button batch = danger("删除选中", null);
        batch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int n = 0;
                for (int i = 0; i < picks.size(); i++) {
                    if (picks.get(i).isChecked()) {
                        String nm = (String) picks.get(i).getTag();
                        try {
                            deleteFile(kind, nm);
                            n++;
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (n == 0) {
                    Ui.toast(RecSettingsActivity.this, "先勾选要删除的");
                    return;
                }
                Ui.toast(RecSettingsActivity.this, "已删除 " + n + " 个");
                render();
            }
        });
        bar.addView(batch);
        Button refresh = ghost("刷新", null);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                render();
            }
        });
        bar.addView(refresh);
        box.addView(bar);

        for (final org.json.JSONObject f : files) {
            final String name = f.optString("name");
            android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(4), 0, dp(4));

            final CheckBox ck = new CheckBox(this);
            ck.setTag(name);
            ck.setOnCheckedChangeListener(null);
            picks.add(ck);
            row.addView(ck);

            TextView nm = new TextView(this);
            String label = name;
            String title = f.optString("title");
            if (title != null && title.length() > 0) {
                label = title + "（" + f.optString("teacher") + "）";
            } else if ("event".equals(kind)) {
                String lb2 = f.optString("label");
                if (lb2.length() > 0) {
                    label = "【" + lb2 + "】" + name;
                }
            }
            nm.setText(label);
            nm.setTextSize(13);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            android.widget.LinearLayout.LayoutParams lp =
                    new android.widget.LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nm.setLayoutParams(lp);
            row.addView(nm);

            Button play = ghost("播放", null);
            play.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    playFile(kind, name);
                }
            });
            row.addView(play);

            Button del = ghost("删除", null);
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    deleteFile(kind, name);
                    Ui.toast(RecSettingsActivity.this, "已删除：" + name);
                    render();
                }
            });
            row.addView(del);

            if ("ring".equals(kind)) {
                long atMs = f.optLong("at", 0);
                String hourKey = hourKeyOf(atMs);
                if (!hourKey.equals(lastHourKey)) {
                    lastHourKey = hourKey;
                    TextView hd = new TextView(this);
                    hd.setText(hourKey + ":00 – 下一个整点 · " + countInHour(files, hourKey) + " 段");
                    hd.setTextSize(13);
                    hd.setTextColor(Color.parseColor("#1D4ED8"));
                    hd.setPadding(0, dp(8), 0, dp(2));
                    box.addView(hd);
                }
            }
            box.addView(row);
            rows.add(row);
            names.add(name);
        }

        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s2, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s2, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e2) {
                String kw = e2 == null ? "" : e2.toString().trim().toLowerCase();
                for (int i = 0; i < rows.size(); i++) {
                    boolean hit = kw.length() == 0 || names.get(i).toLowerCase().contains(kw);
                    rows.get(i).setVisibility(hit ? View.VISIBLE : View.GONE);
                }
            }
        });

        all.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton v, boolean checked) {
                for (CheckBox c : picks) {
                    c.setChecked(checked);
                }
            }
        });
    }

    private static String pad2(String s) {
        return s.length() >= 2 ? s : ("0" + s);
    }

    /** 显示录制时的真实时钟（进度跟着播放位置走）。 */
    private String clockOf(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        return pad2(String.valueOf(c.get(java.util.Calendar.HOUR_OF_DAY))) + ":"
                + pad2(String.valueOf(c.get(java.util.Calendar.MINUTE))) + ":"
                + pad2(String.valueOf(c.get(java.util.Calendar.SECOND)));
    }

    private String hourKeyOf(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(java.util.Calendar.YEAR) + "-" + pad2(String.valueOf(c.get(java.util.Calendar.MONTH) + 1))
                + "-" + pad2(String.valueOf(c.get(java.util.Calendar.DAY_OF_MONTH)))
                + " " + pad2(String.valueOf(c.get(java.util.Calendar.HOUR_OF_DAY)));
    }

    private int countInHour(java.util.List<org.json.JSONObject> files, String hourKey) {
        int n = 0;
        for (org.json.JSONObject f : files) {
            if (hourKey.equals(hourKeyOf(f.optLong("at", 0)))) {
                n++;
            }
        }
        return n;
    }

    private java.io.File fileOf(String kind, String name) {
        Rec rec = Rec.get(this);
        if ("ring".equals(kind)) {
            return new java.io.File(rec.ringDir(), name);
        }
        if ("lesson".equals(kind)) {
            return new java.io.File(rec.lessonDir(), name);
        }
        return new java.io.File(rec.eventDir(), name);
    }

    private void deleteFile(String kind, String name) {
        Rec rec = Rec.get(this);
        java.io.File f = fileOf(kind, name);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        if ("ring".equals(kind)) {
            rec.forgetSegment(name);
        } else {
            rec.removeFromIndex(kind, name);
        }
    }

    private void playFile(String kind, String name) {
        playFile(kind, name, 0L);
    }

    /** 弹窗播放：VideoView 铺满弹窗，底下显示文件名与录制真实时间。 */
    private void playFile(String kind, String name, final long atMs) {
        java.io.File f = fileOf(kind, name);
        if (!f.exists()) {
            Ui.toast(this, "文件不在了");
            render();
            return;
        }
        android.app.Dialog d = new android.app.Dialog(this,
                android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.BLACK);

        android.widget.VideoView vv = new android.widget.VideoView(this);
        android.widget.MediaController mc = new android.widget.MediaController(this);
        mc.setAnchorView(vv);
        vv.setMediaController(mc);
        vv.setVideoPath(f.getAbsolutePath());
        box.addView(vv, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));

        TextView t = new TextView(this);
        t.setText(atMs > 0 ? (name + "  ·  录制时间 " + clockOf(atMs)) : name);
        t.setTextColor(Color.WHITE);
        t.setTextSize(12);
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        box.addView(t);

        d.setContentView(box);
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface di) {
                try {
                    vv.stopPlayback();
                } catch (Throwable ignored) {
                }
            }
        });
        d.show();
        vv.start();
    }

    /** 摄像头下拉：后置 / 前置。 */
    private android.widget.Spinner cameraSpinner(int cur) {
        android.widget.Spinner sp = new android.widget.Spinner(this);
        sp.setAdapter(new android.widget.ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"后置摄像头", "前置摄像头"}));
        sp.setSelection(cur == 1 ? 1 : 0);
        return sp;
    }

    /** 清晰度下拉：480P / 720P / 1080P。 */
    private android.widget.Spinner profileSpinner(String cur) {
        android.widget.Spinner s = new android.widget.Spinner(this);
        String[] labels = {"480P（省空间）", "720P（推荐）", "1080P（最清晰）"};
        String[] values = {"480p", "720p", "1080p"};
        s.setAdapter(new android.widget.ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_dropdown_item, labels));
        int idx = 1;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(cur)) {
                idx = i;
            }
        }
        s.setSelection(idx);
        return s;
    }

    private String profileValue(android.widget.Spinner s) {
        String[] values = {"480p", "720p", "1080p"};
        int i = s.getSelectedItemPosition();
        return values[Math.max(0, Math.min(values.length - 1, i))];
    }

    // ------------------------------------------------------------ 工具
    private void updatePwdHint(TextView tv) {
        String p = Cfg.adminPwd(this);
        boolean set = p != null && p.trim().length() > 0;
        tv.setText(set
                ? "当前：已设管理密码（进设置要输；输对才解除限制且不录像）"
                : "当前：无密码（进入设置不校验；解除限制时会静默录一段事故录像）");
    }

    /**
     * 存储估算：按当前清晰度与保存小时数，算"需要多少 / 设备剩多少 / 录完还剩多少"。
     *
     * <p>用列表上正在编辑的值（而不是已保存的配置），老师改数字立刻能看到结果。
     */
    private void refreshEstimate() {
        if (estView == null) {
            return;
        }
        try {
            Cfg c = Cfg.get(this);
            String prof = curProfile != null ? profileValue(curProfile) : c.str("rec_profile");
            int hours = curHours != null ? parseInt(curHours, 24) : c.num("rec_keep_hours");
            hours = Math.max(1, Math.min(2400, hours));
            long bps = Rec.bitrateFor(prof);
            long perHour = (long) (bps / 8.0) * 3600L;
            long need = perHour * hours;
            Rec rec = Rec.get(this);
            long free = rec.freeBytes();
            long after = free - need;
            StringBuilder sb = new StringBuilder();
            sb.append("所需存储：").append(mb(need))
                    .append("（每小时 ").append(mb(perHour)).append("）");
            sb.append("\n设备剩余：").append(mb(free));
            sb.append("\n录完之后剩余：").append(mb(after));
            if (after < 0) {
                sb.append("\n⚠ 空间不够：请降低清晰度或减少保存小时数");
            }
            estView.setText(sb.toString());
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
