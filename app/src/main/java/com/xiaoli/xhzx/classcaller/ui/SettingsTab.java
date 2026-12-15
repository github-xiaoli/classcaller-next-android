package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.Core;
import com.xiaoli.xhzx.classcaller.R;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Identity;
import com.xiaoli.xhzx.classcaller.core.NetUtil;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.priv.Priv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 设置页：个性化（叫号语音）+ 网络设置 + 设备保护（提权）。 */
public class SettingsTab {

    private static final int REQ_AUDIO = 3002;

    private final Activity a;
    private final View root;

    private final EditText phrase;
    private final TextView phrasePreview;
    private final EditText playCount;
    private final EditText ttsRate;
    private final Spinner dup;
    private final Spinner engine;
    private final Spinner voice;
    private final CheckBox promptEnabled;
    private final Spinner promptSound;
    private final TextView soundName;
    private final CheckBox volumeEnabled;
    private final EditText volume;

    private final TextView netLan;
    private final TextView netPin;
    private final TextView netCode;
    private final TextView netHostname;
    private final EditText netSignal;
    private final EditText netRemoteUrl;
    private final EditText netPort;
    private final EditText netHostnameEdit;
    private final CheckBox netPinRequired;
    private final CheckBox netP2p;
    private final CheckBox netAutostart;

    private final TextView privState;
    private final CheckBox privKiosk;
    private final TextView privDetail;
    private final TextView aboutVersion;

    private final TextView updateState;
    private final android.widget.RadioGroup updatePolicy;
    private final CheckBox updateBeta;
    private final android.widget.Button btnUpdateCheck;
    private final android.widget.Button btnUpdateBeta;
    private final android.widget.Button btnUpdateInstall;
    private final android.widget.ProgressBar updateProgress;

    private final List<String> voiceIds = new ArrayList<String>();
    private boolean loading;

    public SettingsTab(Activity a) {
        this.a = a;
        root = LayoutInflater.from(a).inflate(R.layout.tab_settings, null, false);

        phrase = (EditText) root.findViewById(R.id.set_phrase);
        phrasePreview = (TextView) root.findViewById(R.id.set_phrase_preview);
        playCount = (EditText) root.findViewById(R.id.set_play_count);
        ttsRate = (EditText) root.findViewById(R.id.set_tts_rate);
        dup = (Spinner) root.findViewById(R.id.set_dup);
        engine = (Spinner) root.findViewById(R.id.set_engine);
        voice = (Spinner) root.findViewById(R.id.set_voice);
        promptEnabled = (CheckBox) root.findViewById(R.id.set_prompt_enabled);
        promptSound = (Spinner) root.findViewById(R.id.set_prompt_sound);
        soundName = (TextView) root.findViewById(R.id.set_sound_name);
        volumeEnabled = (CheckBox) root.findViewById(R.id.set_volume_enabled);
        volume = (EditText) root.findViewById(R.id.set_volume);

        netLan = (TextView) root.findViewById(R.id.net_lan);
        netPin = (TextView) root.findViewById(R.id.net_pin);
        netCode = (TextView) root.findViewById(R.id.net_code);
        netHostname = (TextView) root.findViewById(R.id.net_hostname);
        netSignal = (EditText) root.findViewById(R.id.net_signal);
        netRemoteUrl = (EditText) root.findViewById(R.id.net_remote_url);
        netPort = (EditText) root.findViewById(R.id.net_port);
        netHostnameEdit = (EditText) root.findViewById(R.id.net_hostname_edit);
        netPinRequired = (CheckBox) root.findViewById(R.id.net_pin_required);
        netP2p = (CheckBox) root.findViewById(R.id.net_p2p);
        netAutostart = (CheckBox) root.findViewById(R.id.net_autostart);

        privState = (TextView) root.findViewById(R.id.priv_state);
        privKiosk = (CheckBox) root.findViewById(R.id.priv_kiosk);
        privDetail = (TextView) root.findViewById(R.id.priv_detail);
        aboutVersion = (TextView) root.findViewById(R.id.about_version);

        // ---- 软件更新 ----
        updateState = (TextView) root.findViewById(R.id.update_state);
        updatePolicy = (android.widget.RadioGroup) root.findViewById(R.id.update_policy);
        updateBeta = (CheckBox) root.findViewById(R.id.update_beta);
        btnUpdateCheck = (android.widget.Button) root.findViewById(R.id.btn_update_check);
        btnUpdateBeta = (android.widget.Button) root.findViewById(R.id.btn_update_beta);
        btnUpdateInstall = (android.widget.Button) root.findViewById(R.id.btn_update_install);
        updateProgress = (android.widget.ProgressBar) root.findViewById(R.id.update_progress);

        // 下拉框内容
        List<String> dupOpts = new ArrayList<String>();
        dupOpts.add("不提醒");
        dupOpts.add("5 分钟内算重复（推荐）");
        dupOpts.add("10 分钟内算重复");
        dupOpts.add("30 分钟内算重复");
        dup.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, dupOpts));

        List<String> engines = new ArrayList<String>();
        engines.add("自动（推荐）：有网用在线自然语音，没网用系统语音");
        engines.add("在线自然语音（微软晓晓，需联网）");
        engines.add("只用系统语音（离线）");
        engine.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, engines));

        List<String> sounds = new ArrayList<String>();
        sounds.add("系统「叮」声");
        sounds.add("不播放");
        sounds.add("自定义音频");
        promptSound.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, sounds));

        phrase.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int af) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                updatePreview();
            }
        });

        ((Button) root.findViewById(R.id.set_save_personal)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        savePersonal();
                    }
                });
        ((Button) root.findViewById(R.id.set_sound_upload)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pickAudio();
                    }
                });
        ((Button) root.findViewById(R.id.net_save)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveNetwork();
            }
        });
        ((Button) root.findViewById(R.id.net_reclaim)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                netHostname.setText("主机名：申领中…");
                ApiTask.run(a, "device.reclaim", null, new ApiTask.Ok() {
                    @Override
                    public void on(JSONObject data) {
                        netHostname.setText("主机名：" + data.optString("hostname")
                                + (data.optBoolean("claimed") ? "（已登记）"
                                : "（未登记：" + data.optString("error") + "）"));
                        netHostnameEdit.setText(data.optString("hostname"));
                        Ui.toast(a, data.optBoolean("claimed") ? "主机名已申领" : "申领失败");
                    }
                });
            }
        });
        ((Button) root.findViewById(R.id.net_regen_pin)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Ui.confirm(a, "换一个 PIN", "换完后已登录的手机要重新输 PIN，继续吗？",
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        ApiTask.run(a, "pin.regen", null, new ApiTask.Ok() {
                                            @Override
                                            public void on(JSONObject data) {
                                                String p = data.optString("pin");
                                                netPin.setText("PIN：" + p);
                                                Ui.toast(a, "新 PIN：" + p);
                                            }
                                        });
                                    }
                                });
                    }
                });
        ((Button) root.findViewById(R.id.priv_apply)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        applyProtection();
                    }
                });
        ((Button) root.findViewById(R.id.priv_clear)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        clearProtection();
                    }
                });
        ((Button) root.findViewById(R.id.priv_home)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        // 先用设备所有者强制设为默认桌面（EMUI 拦得住 adb，拦不住 DO）
                        JSONObject hp = new JSONObject();
                        try {
                            hp.put("setHome", true);
                        } catch (Exception ignored) {
                        }
                        fireUpdate("priv.apply", hp, new ApiTask.Ok() {
                            @Override
                            public void on(JSONObject hd) {
                                boolean ok = hd != null && hd.optBoolean("ok", false);
                                if (ok) {
                                    toastOn(a, "已设为本机默认桌面");
                                } else if (a instanceof MainActivity) {
                                    toastOn(a, "没有设备所有者权限，改为打开系统桌面设置");
                                    { MainActivity m = main(); if (m != null) m.openHomeSettings(); }
                                }
                            }
                        });
                    }
                });
        ((Button) root.findViewById(R.id.priv_org_save)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        saveOrgName();
                    }
                });
        ((Button) root.findViewById(R.id.priv_unlock_once)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (a instanceof com.xiaoli.xhzx.classcaller.ui.MainActivity) {
                            ((com.xiaoli.xhzx.classcaller.ui.MainActivity) a).exitKioskOnce();
                        }
                    }
                });
        // 刷新一次设备所有者状态（决定能否静默安装）
        fireUpdate("update.info", new JSONObject(), new ApiTask.Ok() {
            @Override
            public void on(JSONObject d) {
                if (d == null) {
                    return;
                }
                boolean doReady = d.optBoolean("device_owner", false);
                updateState.setText("当前版本：" + d.optString("version", "?")
                        + " · " + (doReady ? "可静默安装" : "无设备所有者权限，更新时需手动点安装"));
            }
        });

        wireUpdate(a);

        ((Button) root.findViewById(R.id.btn_test_tts)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        testTts();
                    }
                });
        ((Button) root.findViewById(R.id.btn_perms)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (a instanceof MainActivity) {
                            { MainActivity m = main(); if (m != null) m.requestPermsManually(); }
                        }
                    }
                });
        ((Button) root.findViewById(R.id.btn_home)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (a instanceof MainActivity) {
                            { MainActivity m = main(); if (m != null) m.openHomeSettings(); }
                        }
                    }
                });
        ((Button) root.findViewById(R.id.btn_goto_roster)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (a instanceof MainActivity) {
                            { MainActivity m = main(); if (m != null) m.gotoSecondary("roster"); else Ui.toast(a, "请在主界面操作"); }
                        }
                    }
                });
        ((Button) root.findViewById(R.id.btn_goto_monitor)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (a instanceof MainActivity) {
                            { MainActivity m = main(); if (m != null) m.gotoSecondary("monitor"); else Ui.toast(a, "请在主界面操作"); }
                        }
                    }
                });
        ((Button) root.findViewById(R.id.btn_goto_logs)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (a instanceof MainActivity) {
                            { MainActivity m = main(); if (m != null) m.gotoSecondary("logs"); else Ui.toast(a, "请在主界面操作"); }
                        }
                    }
                });
        ((Button) root.findViewById(R.id.btn_diag)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        runDiag();
                    }
                });
        ((Button) root.findViewById(R.id.priv_dhizuku)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestDhizuku();
                    }
                });
    }

    /**
     * 宿主不一定是 MainActivity（二级设置页是 SettingsGroupActivity）。
     * 统一走这个安全访问器，避免 ClassCastException 让按钮全部失效。
     */
    private MainActivity main() {
        return (a instanceof MainActivity) ? (MainActivity) a : null;
    }

    public View view() {
        return root;
    }

    // ---------------------------------------------------------------- 载入
    public void refresh() {
        ApiTask.run(a, "settings.get", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                loading = true;
                JSONObject cfg = data.optJSONObject("config");
                if (cfg == null) {
                    cfg = new JSONObject();
                }
                phrase.setText(cfg.optString("phrase"));
                playCount.setText(String.valueOf(cfg.optInt("play_count", 1)));
                ttsRate.setText(String.valueOf(cfg.optInt("tts_rate", 0)));
                int dm = cfg.optInt("duplicate_minutes", 5);
                dup.setSelection(dm == 0 ? 0 : (dm == 10 ? 2 : (dm == 30 ? 3 : 1)));
                String eng = cfg.optString("tts_engine", "auto");
                engine.setSelection("edge".equals(eng) ? 1 : ("system".equals(eng) ? 2 : 0));
                promptEnabled.setChecked(cfg.optBoolean("prompt_enabled", true));
                String ps = cfg.optString("prompt_sound", "beep");
                promptSound.setSelection("none".equals(ps) ? 1 : ("custom".equals(ps) ? 2 : 0));
                String sf = cfg.optString("sound_file");
                soundName.setText(sf == null || sf.length() == 0
                        ? "未选择自定义音频（支持 wav / mp3 / ogg / m4a）"
                        : "当前自定义音频：" + sf);
                volumeEnabled.setChecked(cfg.optBoolean("volume_enabled", false));
                volume.setText(String.valueOf(cfg.optInt("volume", 100)));

                // ---- 软件更新 ----
                String pol = cfg.optString("update_policy", "notify");
                if ("none".equals(pol)) {
                    updatePolicy.check(R.id.update_policy_none);
                } else if ("auto".equals(pol)) {
                    updatePolicy.check(R.id.update_policy_auto);
                } else {
                    updatePolicy.check(R.id.update_policy_notify);
                }
                boolean beta = cfg.optBoolean("beta_channel", false);
                updateBeta.setChecked(beta);
                btnUpdateBeta.setVisibility(beta ? View.VISIBLE : View.GONE);
                updateState.setText("当前版本：" + com.xiaoli.xhzx.classcaller.Core.VERSION_NAME);

                // 发音人列表
                voiceIds.clear();
                List<String> names = new ArrayList<String>();
                JSONArray vs = data.optJSONArray("voices");
                if (vs != null) {
                    for (int i = 0; i < vs.length(); i++) {
                        JSONObject v = vs.optJSONObject(i);
                        if (v == null) {
                            continue;
                        }
                        voiceIds.add(v.optString("id"));
                        names.add(v.optString("name"));
                    }
                }
                if (names.isEmpty()) {
                    names.add("（没有可用发音人）");
                }
                voice.setAdapter(new ArrayAdapter<String>(a,
                        android.R.layout.simple_spinner_dropdown_item, names));
                String cur = cfg.optString("tts_voice");
                int sel = 0;
                for (int i = 0; i < voiceIds.size(); i++) {
                    if (voiceIds.get(i).equals(cur)) {
                        sel = i;
                        break;
                    }
                }
                voice.setSelection(sel);

                netSignal.setText(cfg.optString("signal_url"));
                netRemoteUrl.setText(cfg.optString("remote_url"));
                netPort.setText(String.valueOf(cfg.optInt("port", 8848)));
                netHostnameEdit.setText(Identity.hostname(a));
                netPinRequired.setChecked(cfg.optBoolean("pin_required_lan", true));
                netP2p.setChecked(cfg.optBoolean("p2p_enabled", true));
                netAutostart.setChecked(cfg.optBoolean("autostart", true));

                boolean netOn = com.xiaoli.xhzx.classcaller.core.NetWatch.get(a).online();
                StringBuilder sb = new StringBuilder();
                sb.append(netOn ? "网络：已联网" : "网络：已断网（叫号仍可用，浏览器连不上）")
                        .append("\n局域网地址：");
                List<String> ips = NetUtil.lanIps();
                if (ips.isEmpty()) {
                    sb.append("没有检测到（可能没连 WiFi）");
                } else {
                    int port = com.xiaoli.xhzx.classcaller.http.LocalHttp.port();
                    for (String ip : ips) {
                        sb.append("\n  http://").append(ip).append(':').append(port).append('/');
                    }
                }
                netLan.setText(sb.toString());
                netPin.setText("PIN：" + Pin.get(a).plain());
                netCode.setText("设备识别码：" + Identity.machineCode(a));
                netHostname.setText("主机名：" + Identity.hostname(a)
                        + (cfg.optBoolean("device_registered") ? "（云端已登记）" : "（云端未登记）"));
                aboutVersion.setText("版本 " + Core.VERSION_NAME + " · Android "
                        + android.os.Build.VERSION.RELEASE + "（API "
                        + android.os.Build.VERSION.SDK_INT + "）");
                privKiosk.setChecked(cfg.optBoolean("kiosk_enabled", false));
                        loading = false;
                updatePreview();
            }
        });
    }

    private void updatePreview() {
        try {
            String tpl = phrase.getText() == null ? "" : phrase.getText().toString();
            if (tpl.length() == 0) {
                tpl = "请%number%号%name%到%teacher%办公室%note%";
            }
            String teacher = Cfg.get(a).str("teacher");
            if (teacher == null || teacher.length() == 0) {
                teacher = "王老师";
            }
            String text = tpl.replace("%number%", "12").replace("%name%", "张三")
                    .replace("%note%", "，带上作业").replace("%teacher%", teacher);
            phrasePreview.setText("预览：" + text);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- 保存
    private String engineValue() {
        int p = engine.getSelectedItemPosition();
        return p == 1 ? "edge" : (p == 2 ? "system" : "auto");
    }

    private String promptSoundValue() {
        int p = promptSound.getSelectedItemPosition();
        return p == 1 ? "none" : (p == 2 ? "custom" : "beep");
    }

    private int dupValue() {
        int p = dup.getSelectedItemPosition();
        return p == 0 ? 0 : (p == 2 ? 10 : (p == 3 ? 30 : 5));
    }

    private void savePersonal() {
        JSONObject p = new JSONObject();
        try {
            p.put("phrase", phrase.getText() == null ? "" : phrase.getText().toString());
            p.put("play_count", parseInt(playCount.getText() == null ? "1"
                    : playCount.getText().toString(), 1));
            p.put("tts_rate", parseInt(ttsRate.getText() == null ? "0"
                    : ttsRate.getText().toString(), 0));
            p.put("duplicate_minutes", dupValue());
            p.put("tts_engine", engineValue());
            int vi = voice.getSelectedItemPosition();
            if (vi >= 0 && vi < voiceIds.size()) {
                p.put("tts_voice", voiceIds.get(vi));
            }
            p.put("prompt_enabled", promptEnabled.isChecked());
            p.put("prompt_sound", promptSoundValue());
            p.put("volume_enabled", volumeEnabled.isChecked());
            p.put("volume", parseInt(volume.getText() == null ? "100"
                    : volume.getText().toString(), 100));
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "settings.set", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                Ui.toast(a, "个性化设置已保存");
                refresh();
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                Ui.toast(a, "保存失败：" + message);
            }
        });
    }

    private void saveNetwork() {
        String host = Identity.normalizeHostname(netHostnameEdit.getText() == null ? ""
                : netHostnameEdit.getText().toString());
        if (!Identity.validHostname(host)) {
            Ui.toast(a, "主机名要 4~24 位小写字母/数字/连字符");
            return;
        }
        JSONObject p = new JSONObject();
        try {
            p.put("signal_url", netSignal.getText() == null ? "" : netSignal.getText().toString().trim());
            p.put("remote_url", netRemoteUrl.getText() == null ? ""
                    : netRemoteUrl.getText().toString().trim());
            p.put("port", parseInt(netPort.getText() == null ? "8848"
                    : netPort.getText().toString(), 8848));
            p.put("hostname", host);
            p.put("pin_required_lan", netPinRequired.isChecked());
            p.put("p2p_enabled", netP2p.isChecked());
            p.put("autostart", netAutostart.isChecked());
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "settings.set", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                Identity.invalidateCache();
                Ui.toast(a, "已保存，正在重启网络服务…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Core.restartServices(a);
                        Ui.run(new Runnable() {
                            @Override
                            public void run() {
                                refresh();
                            }
                        });
                    }
                }).start();
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                Ui.toast(a, "保存失败：" + message);
            }
        });
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    // ------------------------------------------------------------ 自定义提示音
    private void pickAudio() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("audio/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            a.startActivityForResult(Intent.createChooser(i, "选择提示音"), REQ_AUDIO);
        } catch (Exception e) {
            Ui.toast(a, "打不开文件选择器：" + e.getMessage());
        }
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_AUDIO || resultCode != Activity.RESULT_OK || data == null) {
            return;
        }
        final Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in = a.getContentResolver().openInputStream(uri);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    in.close();
                    byte[] raw = bos.toByteArray();
                    String name = "custom-" + System.currentTimeMillis()
                            + guessExt(a.getContentResolver().getType(uri));
                    JSONObject p = new JSONObject();
                    p.put("name", name);
                    p.put("data", Base64.encodeToString(raw, Base64.NO_WRAP));
                    ApiTask.run(a, "sound.upload", p, new ApiTask.Ok() {
                        @Override
                        public void on(JSONObject d) {
                            Ui.toast(a, "提示音已上传并启用");
                            refresh();
                        }
                    });
                } catch (final Exception e) {
                    Ui.run(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(a, "上传失败：" + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private static String guessExt(String mime) {
        if (mime == null) {
            return ".mp3";
        }
        if (mime.contains("wav") || mime.contains("x-wav")) {
            return ".wav";
        }
        if (mime.contains("ogg")) {
            return ".ogg";
        }
        if (mime.contains("mp4") || mime.contains("m4a")) {
            return ".m4a";
        }
        return ".mp3";
    }

    // ---------------------------------------------------------------- 提权
    public void refreshPriv() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final JSONObject st = Priv.stateJson(a);
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        String kind = st.optString("kind");
                        String label;
                        if ("dhizuku".equals(kind)) {
                            label = "已通过 Dhizuku 获得设备所有者权限";
                        } else {
                            label = "未提权：只能做普通应用能做的事（叫号/监控/局域网都正常）";
                        }
                        privState.setText(label);
                        StringBuilder sb = new StringBuilder();
                        JSONObject protect = st.optJSONObject("protect");
                        if (protect != null) {
                            sb.append("已生效的限制：");
                            JSONObject rs = protect.optJSONObject("restrictions");
                            int n = 0;
                            if (rs != null) {
                                java.util.Iterator<String> it = rs.keys();
                                while (it.hasNext()) {
                                    String k = it.next();
                                    if (rs.optBoolean(k)) {
                                        if (n > 0) {
                                            sb.append("、");
                                        }
                                        sb.append(k);
                                        n++;
                                    }
                                }
                            }
                            if (n == 0) {
                                sb.append("（还没应用）");
                            }
                            sb.append("\n锁定任务白名单：")
                                    .append(protect.optString("lockTaskPackages", ""));
                        }
                        String help = st.optString("help");
                        if (help != null && help.length() > 0) {
                            sb.append("\n").append(help);
                        }
                        privDetail.setText(sb.toString());
                    }
                });
            }
        }).start();
    }



    private Runnable progressPoll;
    private final android.os.Handler uiHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /** 下载/安装期间每隔 400ms 拉一次进度，更新进度条。 */
    private void startProgressPoll() {
        updateProgress.setVisibility(View.VISIBLE);
        updateProgress.setIndeterminate(true);
        updateProgress.setProgress(0);
        if (progressPoll != null) {
            return;
        }
        progressPoll = new Runnable() {
            @Override
            public void run() {
                fireUpdate("update.progress", new JSONObject(), new ApiTask.Ok() {
                    @Override
                    public void on(JSONObject p) {
                        if (p == null) {
                            return;
                        }
                        String st = p.optString("state", "idle");
                        int pct = p.optInt("percent", 0);
                        if ("downloading".equals(st)) {
                            updateProgress.setIndeterminate(pct <= 0);
                            if (pct > 0) {
                                updateProgress.setProgress(pct);
                            }
                            long done = p.optLong("done", 0);
                            long total = p.optLong("total", 0);
                            String mb = String.format("%.1f", done / 1048576.0)
                                    + (total > 0 ? " / " + String.format("%.1f", total / 1048576.0) : "")
                                    + " MB";
                            updateState.setText("正在下载 " + pct + "%（" + mb + "）");
                        } else if ("done".equals(st)) {
                            stopProgressPoll();
                            updateProgress.setVisibility(View.GONE);
                            updateState.setText("已下载完成，点「安装已下载的更新包」才会安装");
                            btnUpdateInstall.setVisibility(View.VISIBLE);
                        } else if ("installing".equals(st) || "install_submitted".equals(st)) {
                            updateProgress.setIndeterminate(true);
                            updateState.setText("正在安装…完成后 App 会自动重启");
                        } else if ("error".equals(st)) {
                            updateProgress.setVisibility(View.GONE);
                        }
                    }
                });
                if (progressPoll != null) {
                    uiHandler.postDelayed(this, 400);
                }
            }
        };
        uiHandler.post(progressPoll);
    }

    private void stopProgressPoll() {
        progressPoll = null;
    }

    /** 跑一条需要结果的命令（ApiTask.fire 的第 4 个参数是提示文案，不是回调）。 */
    private void fireUpdate(String cmd, JSONObject payload, ApiTask.Ok ok) {
        ApiTask.run(a, cmd, payload, ok, null);
    }

    private static void toastOn(android.content.Context c, String m) {
        try {
            android.widget.Toast.makeText(c, m, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    /** 软件更新：策略单选、内测开关、检查、安装。 */
    private void wireUpdate(final android.app.Activity a) {
        updatePolicy.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.RadioGroup g, int checkedId) {
                // refresh() 会 check() 一次来显示当前策略，这不是用户操作，别写配置也别弹提示
                if (loading) {
                    return;
                }

                String pol = checkedId == R.id.update_policy_none ? "none"
                        : (checkedId == R.id.update_policy_auto ? "auto" : "notify");
                JSONObject patch = new JSONObject();
                try {
                    patch.put("update_policy", pol);
                } catch (Exception ignored) {
                }
                ApiTask.fire(a, "settings.set", patch, null);
                Ui.toast(a, "更新策略已保存：" + ("none".equals(pol) ? "不提示"
                        : ("auto".equals(pol) ? "自动下载安装" : "有更新时网页提示")));
            }
        });

        updateBeta.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton v, boolean checked) {
                JSONObject patch = new JSONObject();
                try {
                    patch.put("beta_channel", checked);
                } catch (Exception ignored) {
                }
                ApiTask.fire(a, "settings.set", patch, null);
                btnUpdateBeta.setVisibility(checked ? View.VISIBLE : View.GONE);
            }
        });

        btnUpdateCheck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkUpdate(false);
            }
        });
        btnUpdateBeta.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkUpdate(true);
            }
        });
        btnUpdateInstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                updateState.setText("正在安装…");
                fireUpdate("update.install", new JSONObject(), new ApiTask.Ok() {
                    @Override
                    public void on(JSONObject d) {
                        if (d != null && d.optBoolean("ok")) {
                            boolean silent = d.optBoolean("silent");
                            updateState.setText(silent ? "已提交安装，App 会自动重启"
                                    : d.optString("detail", "已打开系统安装界面"));
                        } else {
                            updateState.setText("安装失败：" + (d == null ? "无响应" : d.optString("error")));
                        }
                    }
                });
            }
        });
    }

    /** 检查更新；beta=true 时连内测版一起看。 */
    private void checkUpdate(final boolean beta) {
        updateState.setText(beta ? "正在检查最新内测版…" : "正在检查更新…");
        JSONObject p = new JSONObject();
        try {
            p.put("beta", beta);
            // 手动点的检查一定拿最新结果，不用 6 小时缓存
            p.put("force", true);
        } catch (Exception ignored) {
        }
        fireUpdate("update.check", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject d) {
                if (d == null || !d.optBoolean("ok", false)) {
                    updateState.setText("检查失败：" + (d == null ? "无响应" : d.optString("error")));
                    return;
                }
                if (!d.optBoolean("has_update", false)) {
                    updateState.setText("已是最新版本（" + d.optString("current") + "）"
                            + (beta ? " · 含内测通道" : ""));
                    btnUpdateInstall.setVisibility(View.GONE);
                    return;
                }
                String latest = d.optString("latest");
                updateState.setText("发现新版本 " + latest + "（当前 " + d.optString("current") + "）"
                        + "，正在下载…");
                JSONObject dp = new JSONObject();
                try {
                    dp.put("url", d.optString("url"));
                } catch (Exception ignored) {
                }
                startProgressPoll();
                fireUpdate("update.download", dp, new ApiTask.Ok() {
                    @Override
                    public void on(JSONObject dd) {
                        // 后台下载：结果由进度轮询给出，这里不要停
                        if (dd != null && dd.optBoolean("async", false)) {
                            return;
                        }
                        stopProgressPoll();
                        if (dd != null && dd.optBoolean("ok")) {
                            // 下完就停住：装不装由你点，绝不自动装
                            updateProgress.setVisibility(View.GONE);
                            updateState.setText("已下载完成，点「安装已下载的更新包」才会安装");
                            btnUpdateInstall.setVisibility(View.VISIBLE);
                        } else {
                            updateState.setText("下载失败："
                                    + (dd == null ? "无响应" : dd.optString("error")));
                        }
                    }
                });
            }
        });
    }

    private void applyProtection() {
        JSONObject opt = new JSONObject();
        try {
            opt.put("restrictions", true);
            // 「禁止锁屏 / 禁状态栏 / Kiosk」是三件独立的事：
            // 以前把前两个挂在 Kiosk 勾选框上，不勾 Kiosk 就等于不锁屏 —— 现在拆开了。
            android.widget.CheckBox noLock = (android.widget.CheckBox) root.findViewById(R.id.priv_no_lock);
            opt.put("statusBar", privKiosk.isChecked());
            opt.put("keyguard", noLock != null ? noLock.isChecked() : true);
            opt.put("screenOn", noLock != null ? noLock.isChecked() : true);
            opt.put("kiosk", privKiosk.isChecked());
            // 音量开关就只有「个性化 → 叫号时切换系统音量」这一处（设备保护里那个重复项已删除）
            opt.put("volumeLock", volumeEnabled.isChecked());
            opt.put("airplaneOff", false);
            android.widget.CheckBox dl = (android.widget.CheckBox) root.findViewById(R.id.priv_debug_lock);
            opt.put("debugLock", dl != null && dl.isChecked());
            opt.put("self_pkg", a.getPackageName());   // 锁定任务白名单要用真正的本 App 包名
            android.widget.CheckBox sb = (android.widget.CheckBox) root.findViewById(R.id.priv_status_block);
            opt.put("statusBarBlock", sb != null && sb.isChecked());
            android.widget.CheckBox kd = (android.widget.CheckBox) root.findViewById(R.id.priv_kiosk_device);
            opt.put("kioskDevice", kd != null && kd.isChecked());
            // 禁止修改 Wi-Fi（防断网）——API 28 上唯一能挡住"改网络"的官方限制
            android.widget.CheckBox rw = (android.widget.CheckBox) root.findViewById(R.id.priv_restrict_wifi);
            opt.put("restrictWifi", rw != null && rw.isChecked());
            // 长时间没人操作 → 自动回到叫号器（L1 空闲回落）
            android.widget.CheckBox ir = (android.widget.CheckBox) root.findViewById(R.id.priv_idle_return);
            if (ir != null) {
                try {
                    java.util.Map<String, Object> p2 =
                            new java.util.HashMap<String, Object>();
                    p2.put("idle_return", ir.isChecked());
                    Cfg.get(a).update(p2);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        JSONObject cfgPatch = new JSONObject();
        try {
            cfgPatch.put("kiosk_enabled", privKiosk.isChecked());
            // 记住「专用设备模式」的勾选状态：启动时据此决定要不要自动解除安装限制
            android.widget.CheckBox kd2 =
                    (android.widget.CheckBox) root.findViewById(R.id.priv_kiosk_device);
            cfgPatch.put("kiosk_device", kd2 != null && kd2.isChecked());
            // 注意：**不要**在这里写 volume_enabled。
            // 「叫号时是否切换音量」是「个性化」里的设置，以前这里用设备保护卡片上那个
            // 重复的勾选框回写，结果用户明明没勾，点一次「立即应用保护」就被打开 ——
            // 表现为「我没设置叫号切换音量，音量还是被改了」。
        } catch (Exception ignored) {
        }
        ApiTask.fire(a, "settings.set", cfgPatch, null);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final JSONObject r = Priv.apply(a, opt);
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        if (r.optBoolean("ok")) {
                            try {
                                Cfg.get(a).update(kvOne("rec_unlocked", false));
                            } catch (Throwable ignored) {
                            }
                            Ui.toast(a, "保护已应用");
                            try {
                                if (privKiosk.isChecked() && android.os.Build.VERSION.SDK_INT >= 21
                                        && !"none".equals(Priv.kind(a))) {
                                    { MainActivity m = main(); if (m != null) m.startLockTask(); }
                                }
                            } catch (Throwable ignored) {
                            }
                        } else {
                            String err = r.optString("error");
                            new AlertDialog.Builder(a)
                                    .setTitle("提权不可用")
                                    .setMessage(err == null || err.length() == 0
                                            ? "没有设备所有者权限，无法应用这些限制。" : err)
                                    .setPositiveButton("知道了", null)
                                    .show();
                        }
                        refreshPriv();
                    }
                });
            }
        }).start();
    }

    /**
     * 「解除限制」。
     *
     * <p>规则（产品要求）：
     * <ul>
     *   <li>没设密码 → 可以解除，但<b>静默录一段事故录像</b>（界面不提示"正在录像"）；</li>
     *   <li>设了密码 → 输对密码才解除，<b>不录像</b>；</li>
     *   <li>解除后<b>真退出</b> App，不会自动回来，需要老师手动重新打开并重新应用保护。</li>
     * </ul>
     */
    private void clearProtection() {
        String pwd = "";
        try {
            pwd = Cfg.adminPwd(a);
        } catch (Throwable ignored) {
        }
        if (pwd == null || pwd.trim().length() == 0) {
            Ui.confirm(a, "撤销限制",
                    "撤销后会恢复成普通手机（可改音量、可装应用等）。继续？",
                    new Runnable() {
                        @Override
                        public void run() {
                            doRevoke(true);
                        }
                    });
        } else {
            askPassword(pwd);
        }
    }

    /** 设置了密码时的校验框。 */
    private void askPassword(final String expect) {
        final android.widget.EditText et = new android.widget.EditText(a);
        et.setHint("输入解除密码");
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(a)
                .setTitle("需要密码")
                .setMessage("输入解除限制的密码")
                .setView(et)
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String input = et.getText() == null ? "" : et.getText().toString().trim();
                        if (expect.equals(input)) {
                            doRevoke(false);   // 密码正确：不录像
                        } else {
                            Ui.toast(a, "密码不正确");
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 真正执行撤销。
     *
     * @param record true = 静默录一段事故录像（无密码路径）
     */
    private void doRevoke(final boolean record) {
        if (record) {
            try {
                com.xiaoli.xhzx.classcaller.core.Rec.get(a).trigger("unlock");
            } catch (Throwable ignored) {
            }
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 这是我们自己主动退出，先写一条"干净心跳"，
                // 免得下次开机把它误判成"异常退出"（解除限制本身已单独记一条事件）
                try {
                    com.xiaoli.xhzx.classcaller.core.Rec.get(a).writeHeartbeat(true);
                } catch (Throwable ignored) {
                }
                final JSONObject r = Priv.clear(a);
                try {
                    Cfg.get(a).update(new java.util.HashMap<String, Object>() {{
                        put("rec_unlocked", true);
                        // Priv.clear() 会把锁定任务白名单清空（setLockTaskPackages 传空数组），
                        // 解除限制后信息亭其实已经不锁了，开关必须跟着变 false，
                        // 否则界面还勾着「信息亭」但实际不锁也不报错（=信息亭模式失效）。
                        put("kiosk_enabled", false);
                    }});
                } catch (Throwable ignored) {
                }
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(a, r.optBoolean("ok") ? "限制已撤销"
                                : ("撤销失败：" + r.optString("error")));
                        try {
                            if (android.os.Build.VERSION.SDK_INT >= 21) {
                                { MainActivity m = main(); if (m != null) m.stopLockTask(); }
                            }
                        } catch (Throwable ignored) {
                        }
                        // 真退出：关掉所有界面并结束进程（不会自动拉起，需手动重开）
                        try {
                            a.finishAffinity();
                        } catch (Throwable ignored) {
                        }
                        android.os.Handler h = new android.os.Handler(
                                android.os.Looper.getMainLooper());
                        h.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                android.os.Process.killProcess(android.os.Process.myPid());
                            }
                        }, 600);
                    }
                });
            }
        }).start();
    }

    /** 权限状态：设置页顶部那行字。 */
    public void refreshPermState() {
        android.widget.TextView tv = (android.widget.TextView) root.findViewById(R.id.perm_state);
        if (tv == null) {
            return;
        }
        if (android.os.Build.VERSION.SDK_INT < 23) {
            tv.setText("系统是 Android 5.x/6.x 之前的版本：权限在安装时就给全了，无需申请。");
            return;
        }
        boolean cam = a.checkSelfPermission(android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean mic = a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        StringBuilder sb = new StringBuilder();
        sb.append("摄像头：").append(cam ? "已授权" : "未授权");
        sb.append("　麦克风：").append(mic ? "已授权" : "未授权");
        if (!cam || !mic) {
            sb.append("\n没授权时叫号照常可用，只是浏览器看不到画面、听不到声音。");
        }
        tv.setText(sb.toString());
    }

    /** 把「组织名称」写进系统的设备组织名（锁屏「此设备由 XXX 管理」）。 */
    private void saveOrgName() {
        final EditText et = (EditText) root.findViewById(R.id.set_org_name);
        if (et == null) {
            return;
        }
        final String name = et.getText().toString().trim();
        Ui.toast(a, "正在设置组织名称…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    org.json.JSONObject opt = new org.json.JSONObject();
                    opt.put("org_name", name);
                    // 1) 写进配置（App 自己随时能用）
                    try {
                        com.xiaoli.xhzx.classcaller.core.Cfg.get(a).update(
                                java.util.Collections.<String, Object>singletonMap("org_name", name));
                    } catch (Throwable ignored) {
                    }
                    // 2) 再写进系统（锁屏上「此设备由 XXX 管理」）
                    org.json.JSONObject r = com.xiaoli.xhzx.classcaller.priv.Priv.apply(a, opt);
                    boolean ok = r.optBoolean("ok", false);
                    String detail = r.optString("error", "");
                    if (!ok) {
                        detail = r.optString("message", detail);
                    }
                    msg = ok ? ("已设置：锁屏上会显示「此设备由 " + name + " 管理」")
                            : ("设置失败：" + detail);
                } catch (Throwable e) {
                    msg = "设置失败：" + e.getMessage();
                }
                final String out = msg;
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(a, out);
                    }
                });
            }
        }).start();
    }

    /** 试听：走一遍和叫号完全相同的语音链路，把每一环的结果说清楚。 */
    private void testTts() {
        Ui.toast(a, "正在合成并播放…（在线语音需要几秒）");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final StringBuilder sb = new StringBuilder();
                try {
                    org.json.JSONObject r = com.xiaoli.xhzx.classcaller.Core.api(a)
                            .dispatch("diag.tts", new org.json.JSONObject()
                                    .put("play", true)
                                    .put("text", "请12号张三到王老师办公室"), true);
                    sb.append("在线语音：").append(r.optBoolean("edge_ok") ? "成功" : "失败")
                            .append("（").append(r.optLong("edge_ms")).append(" ms，")
                            .append(r.optLong("edge_bytes") / 1024).append(" KB）\n");
                    boolean sys = r.optBoolean("system_tts_ready");
                    sb.append("系统语音引擎：").append(sys ? "可用" : "不可用");
                    String err = r.optString("system_error");
                    if (!sys && err.length() > 0) {
                        sb.append("\n  ").append(err);
                    }
                    if (!r.optBoolean("edge_ok") && !sys) {
                        sb.append("\n\n结论：这台设备既没有系统语音引擎、在线语音也没成功，"
                                + "所以只有画面没有声音。\n办法：① 让设备能上网（在线语音）；"
                                + "② 或安装任意一个中文语音合成引擎（如「讯飞语记」「Google 文字转语音」）。");
                    }
                } catch (Throwable e) {
                    sb.append("自测失败：").append(e.getMessage());
                }
                final String msg = sb.toString();
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        Ui.alert(a, "语音自测", msg);
                    }
                });
            }
        }).start();
    }

    // ---------------------------------------------------------------- 一键自检
    private void runDiag() {
        Ui.toast(a, "正在自检，大约 5~10 秒…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final org.json.JSONObject r;
                try {
                    r = com.xiaoli.xhzx.classcaller.core.Diagnose.run(a);
                } catch (Throwable e) {
                    final String msg = String.valueOf(e.getMessage());
                    Ui.run(new Runnable() {
                        @Override
                        public void run() {
                            Ui.alert(a, "自检失败", msg);
                        }
                    });
                    return;
                }
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        showDiag(r);
                    }
                });
            }
        }).start();
    }

    private void showDiag(org.json.JSONObject r) {
        final StringBuilder sb = new StringBuilder();
        org.json.JSONArray items = r.optJSONArray("items");
        int bad = 0;
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                org.json.JSONObject o = items.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                boolean ok = o.optBoolean("ok");
                if (!ok) {
                    bad++;
                }
                sb.append(ok ? "✅ " : "❌ ").append(o.optString("name")).append('\n');
                String d = o.optString("detail");
                if (d != null && d.length() > 0) {
                    sb.append("      ").append(d).append('\n');
                }
            }
        }
        sb.append('\n').append(bad == 0 ? "全部通过，可以上教室用了。"
                : ("有 " + bad + " 项不正常，见上面的 ❌；排查顺序：先看网络与云端登记，再看摄像头。"));

        android.widget.TextView tv = new android.widget.TextView(a);
        tv.setText(sb.toString());
        tv.setTextSize(13);
        tv.setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 8));
        tv.setTextIsSelectable(true);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(tv);
        new AlertDialog.Builder(a)
                .setTitle(r.optBoolean("ok") ? "自检：全部通过" : "自检结果")
                .setView(sv)
                .setPositiveButton("知道了", null)
                .setNeutralButton("复制结果", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        try {
                            android.content.ClipboardManager cm =
                                    (android.content.ClipboardManager) a.getSystemService(
                                            android.content.Context.CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                    "自检结果", sb.toString()));
                            Ui.toast(a, "已复制，可直接粘出来排查");
                        } catch (Exception ignored) {
                        }
                    }
                })
                .show();
    }

    private void requestDhizuku() {
        Ui.run(new Runnable() {
            @Override
            public void run() {
                new AlertDialog.Builder(a)
                        .setTitle("通过 Dhizuku 提权")
                        .setMessage("步骤：\n"
                                + "1) 手机上安装 Dhizuku 并按它的说明把它激活为「设备所有者」"
                                + "（支持 Android 6.0 以上）；\n"
                                + "2) 回到这里点「确定」，Dhizuku 会弹出授权框，允许本应用使用它的设备所有者权限；\n"
                                + "3) 授权后「立即应用保护」就能生效。\n\n"
                                + "提权只有这一条路：本 App 自己不会去当设备所有者。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("去授权", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                Priv.requestDhizuku(a, new Runnable() {
                                    @Override
                                    public void run() {
                                        refreshPriv();
                                    }
                                });
                            }
                        })
                        .show();
            }
        });
    }

    // ---------------------------------------------------------------- 录制设置区

    /** 用代码拼出「录制与事故录像」设置区（不动 XML 布局，避免破坏原有排版）。 */
    private android.view.View buildRecSection(final Activity a) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(a);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);
        box.setBackgroundColor(0xFFF8FAFC);

        android.widget.TextView title = new android.widget.TextView(a);
        title.setText("录制与事故录像");
        title.setTextSize(17);
        title.setTextColor(0xFF1F2430);
        box.addView(title);

        final android.widget.CheckBox on = check(a, "开启录制（常开环形缓冲，只留最近 3 分钟）",
                Cfg.get(a).bool("rec_on"));
        final android.widget.CheckBox powerAlarm = check(a, "断电警报（拔掉充电线时语音提醒插回）",
                Cfg.get(a).bool("rec_power_alarm"));
        final android.widget.CheckBox soundOn = check(a, "异常声响触发录像",
                Cfg.get(a).bool("rec_sound_on"));
        final android.widget.CheckBox motionOn = check(a, "画面突变触发录像",
                Cfg.get(a).bool("rec_motion_on"));
        box.addView(on);
        box.addView(powerAlarm);
        box.addView(soundOn);
        box.addView(motionOn);

        android.widget.TextView sensLabel = new android.widget.TextView(a);
        sensLabel.setText("触发灵敏度：0 保守 · 1 中等 · 2 灵敏");
        sensLabel.setTextSize(13);
        sensLabel.setPadding(0, dp(10), 0, 0);
        box.addView(sensLabel);
        final android.widget.SeekBar sens = new android.widget.SeekBar(a);
        sens.setMax(2);
        sens.setProgress(Math.max(0, Math.min(2, Cfg.get(a).num("rec_motion_sensitivity"))));
        box.addView(sens);

        final android.widget.EditText keep = new android.widget.EditText(a);
        keep.setHint("事故片段保留天数");
        keep.setText(String.valueOf(Cfg.get(a).num("rec_event_keep_days")));
        keep.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        box.addView(keep);

        final android.widget.EditText cont = new android.widget.EditText(a);
        cont.setHint("连续录像保留天数（0 = 只保留 3 分钟环形）");
        cont.setText(String.valueOf(Cfg.get(a).num("rec_cont_days")));
        cont.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        box.addView(cont);

        final android.widget.TextView est = new android.widget.TextView(a);
        est.setTextSize(13);
        est.setTextColor(0xFF6B7280);
        est.setPadding(0, dp(8), 0, dp(8));
        est.setText("存储估算：--");
        box.addView(est);

        android.widget.Button save = new android.widget.Button(a);
        save.setText("保存录制设置");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                java.util.Map<String, Object> m = new java.util.HashMap<String, Object>();
                m.put("rec_power_alarm", powerAlarm.isChecked());
                m.put("rec_sound_on", soundOn.isChecked());
                m.put("rec_motion_on", motionOn.isChecked());
                m.put("rec_motion_sensitivity", sens.getProgress());
                try {
                    m.put("rec_event_keep_days",
                            Integer.parseInt(keep.getText().toString().trim()));
                } catch (Exception ignored) {
                }
                try {
                    m.put("rec_cont_days",
                            Integer.parseInt(cont.getText().toString().trim()));
                } catch (Exception ignored) {
                }
                Cfg.get(a).update(m);
                com.xiaoli.xhzx.classcaller.core.Rec.get(a).setEnabled(on.isChecked());
                Ui.toast(a, "录制设置已保存");
                refreshEstimate(est);
            }
        });
        box.addView(save);

        // ---- 解除限制密码 ----
        android.widget.TextView pwdTitle = new android.widget.TextView(a);
        pwdTitle.setText("解除限制密码");
        pwdTitle.setTextSize(15);
        pwdTitle.setPadding(0, dp(16), 0, dp(4));
        box.addView(pwdTitle);

        final android.widget.TextView pwdHint = new android.widget.TextView(a);
        pwdHint.setTextSize(12);
        pwdHint.setTextColor(0xFF6B7280);
        box.addView(pwdHint);
        updatePwdHint(pwdHint, a);

        final android.widget.EditText pwd = new android.widget.EditText(a);
        pwd.setHint("4~6 位数字（留空表示不设密码）");
        pwd.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        box.addView(pwd);

        android.widget.Button pwdSave = new android.widget.Button(a);
        pwdSave.setText("保存密码");
        pwdSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String np = pwd.getText() == null ? "" : pwd.getText().toString().trim();
                Cfg.get(a).update(kvOne("rec_unlock_pwd", np));
                pwd.setText("");
                updatePwdHint(pwdHint, a);
                Ui.toast(a, np.length() == 0 ? "已取消密码（解除时会静默录像）"
                        : "密码已设置（输对密码解除不录像）");
            }
        });
        box.addView(pwdSave);

        android.widget.Button pwdReset = new android.widget.Button(a);
        pwdReset.setText("重置密码（不需旧密码，但会静默录一段）");
        pwdReset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Cfg.get(a).update(kvOne("rec_unlock_pwd", ""));
                try {
                    com.xiaoli.xhzx.classcaller.core.Rec.get(a).trigger("unlock");
                } catch (Throwable ignored) {
                }
                updatePwdHint(pwdHint, a);
                Ui.toast(a, "密码已重置");
            }
        });
        box.addView(pwdReset);

        android.widget.Button open = new android.widget.Button(a);
        open.setText("打开录制与回放页面");
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    String ip = com.xiaoli.xhzx.classcaller.core.NetUtil.primaryIp();
                    android.content.Intent i = new android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("http://" + ip + ":" + com.xiaoli.xhzx.classcaller.http.LocalHttp.port() + "/rec"));
                    a.startActivity(i);
                } catch (Throwable e) {
                    Ui.toast(a, "打不开：" + e.getMessage());
                }
            }
        });
        box.addView(open);

        refreshEstimate(est);
        return box;
    }

    private void updatePwdHint(android.widget.TextView tv, Activity a) {
        String p = Cfg.get(a).str("rec_unlock_pwd");
        boolean set = p != null && p.trim().length() > 0;
        tv.setText(set ? "当前：已设密码（输对密码解除限制，不录像）"
                : "当前：无密码（任何人可解除，但会静默录一段事故录像）");
    }

    private void refreshEstimate(final android.widget.TextView tv) {
        try {
            org.json.JSONObject e = com.xiaoli.xhzx.classcaller.core.Rec.get(a).estimate();
            long perHour = e.optLong("bytes_per_hour");
            long perDay = e.optLong("bytes_per_day");
            long free = com.xiaoli.xhzx.classcaller.core.Rec.get(a).freeBytes();
            tv.setText("存储估算：每小时 " + mb(perHour) + "，24 小时 " + mb(perDay)
                    + "；剩余空间 " + mb(free)
                    + "；按当前设置可录约 " + e.optDouble("days_24h", 0) + " 天"
                    + (e.optBoolean("enough_2days") ? "" : "（不足 2 天，建议降码率）"));
        } catch (Throwable ignored) {
        }
    }

    private static String mb(long bytes) {
        if (bytes <= 0) {
            return "0 MB";
        }
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        if (gb >= 1) {
            return String.format(java.util.Locale.US, "%.1f GB", gb);
        }
        return String.format(java.util.Locale.US, "%.0f MB", bytes / 1024.0 / 1024.0);
    }

    private android.widget.CheckBox check(Activity a, String text, boolean checked) {
        android.widget.CheckBox c = new android.widget.CheckBox(a);
        c.setText(text);
        c.setTextSize(14);
        c.setChecked(checked);
        return c;
    }

    private int dp(int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density);
    }

    private java.util.Map<String, Object> kvOne(String k, Object v) {
        java.util.Map<String, Object> m = new java.util.HashMap<String, Object>();
        m.put(k, v);
        return m;
    }
}
