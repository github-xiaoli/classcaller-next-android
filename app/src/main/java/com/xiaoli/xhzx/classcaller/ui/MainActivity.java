package com.xiaoli.xhzx.classcaller.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.Core;
import com.xiaoli.xhzx.classcaller.R;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Identity;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.net.RtcHost;
import com.xiaoli.xhzx.classcaller.priv.Priv;

import java.util.ArrayList;
import java.util.List;

/**
 * 主界面：五个页签（叫号 / 名条 / 监控 / 设置 / 日志），顶栏显示主机名与 PIN。
 *
 * <p>它同时是「主屏幕应用」的入口：声明了 CATEGORY_HOME，用户把它设成默认桌面后，
 * 开机、按 Home 键都会回到这里，等于实现了「开机自动打开软件」。
 */
public class MainActivity extends Activity {

    private static final int REQ_PERMS = 1001;

    private final List<TextView> tabs = new ArrayList<TextView>();
    private final List<View> panes = new ArrayList<View>();
    private final String[] tabNames = new String[]{"叫号", "名条", "监控", "设置", "日志"};

    private FrameLayout content;
    private TextView hdrSub;
    private TextView hdrPin;
    private TextView netWarn;
    private int current;

    private CallTab callTab;
    private RosterTab rosterTab;
    private MonitorTab monitorTab;
    private SettingsTab settingsTab;
    private LogsTab logsTab;

    private final Handler handler = new Handler();
    private final Runnable headerTick = new Runnable() {
        @Override
        public void run() {
            refreshHeader();
            handler.postDelayed(this, 5000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Core.ensure(this);
        setContentView(R.layout.activity_main);
        content = (FrameLayout) findViewById(R.id.content);
        hdrSub = (TextView) findViewById(R.id.hdr_sub);
        hdrPin = (TextView) findViewById(R.id.hdr_pin);
        netWarn = (TextView) findViewById(R.id.net_warn);

        buildTabs();
        requestPerms();
        Core.start(this);
        select(0);
        maybeKiosk();
    }

    /** 断网告警：没网时顶部出现红条，并说明「本机叫号仍可用」。 */
    private final com.xiaoli.xhzx.classcaller.core.NetWatch.Listener netListener =
            new com.xiaoli.xhzx.classcaller.core.NetWatch.Listener() {
                @Override
                public void onNet(boolean online, boolean wifi, String detail) {
                    if (netWarn == null) {
                        return;
                    }
                    if (online) {
                        netWarn.setVisibility(View.GONE);
                    } else {
                        netWarn.setText("⚠ 已断网（" + detail + "）：本机叫号、语音、记录照常可用，"
                                + "但浏览器现在连不上这台手机");
                        netWarn.setVisibility(View.VISIBLE);
                    }
                }
            };

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(headerTick);
        handler.post(headerTick);
        if (settingsTab != null) {
            settingsTab.refreshPriv();
        }
        try {
            com.xiaoli.xhzx.classcaller.core.NetWatch.get(this).addListener(netListener);
            com.xiaoli.xhzx.classcaller.core.NetWatch.get(this).poke();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            com.xiaoli.xhzx.classcaller.core.NetWatch.get(this).removeListener(netListener);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(headerTick);
    }

    @Override
    public void onBackPressed() {
        if (current != 0) {
            select(0);
            return;
        }
        moveTaskToBack(true);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (rosterTab != null) {
            rosterTab.onActivityResult(requestCode, resultCode, data);
        }
        if (settingsTab != null) {
            settingsTab.onActivityResult(requestCode, resultCode, data);
        }
    }

    // ---------------------------------------------------------------- 页签
    private void buildTabs() {
        LinearLayout bar = (LinearLayout) findViewById(R.id.tabs);
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            TextView tv = Ui.tabView(this, tabNames[i]);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    select(idx);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bar.addView(tv, lp);
            tabs.add(tv);
        }
    }

    private void ensurePanes() {
        if (!panes.isEmpty()) {
            return;
        }
        callTab = new CallTab(this);
        rosterTab = new RosterTab(this);
        monitorTab = new MonitorTab(this);
        settingsTab = new SettingsTab(this);
        logsTab = new LogsTab(this);
        addPane(callTab.view());
        addPane(rosterTab.view());
        addPane(monitorTab.view());
        addPane(settingsTab.view());
        addPane(logsTab.view());
    }

    private void addPane(View v) {
        panes.add(v);
        content.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.setVisibility(View.GONE);
    }

    public void select(int idx) {
        ensurePanes();
        if (idx < 0 || idx >= panes.size()) {
            idx = 0;
        }
        current = idx;
        // 离开监控页就停掉取帧，别在后台一直开摄像头
        if (monitorTab != null && idx != 2) {
            monitorTab.onHidden();
        }
        for (int i = 0; i < panes.size(); i++) {
            panes.get(i).setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < tabs.size(); i++) {
            boolean on = i == idx;
            tabs.get(i).setTextColor(on ? Color.parseColor("#2A5BD7") : Color.parseColor("#6B7688"));
            tabs.get(i).setBackgroundColor(on ? Color.parseColor("#EEF3FF") : Color.TRANSPARENT);
            tabs.get(i).getPaint().setFakeBoldText(on);
            tabs.get(i).invalidate();
        }
        // 进页面时刷新各自的数据
        if (idx == 0) {
            callTab.refresh();
        } else if (idx == 1) {
            rosterTab.refresh();
        } else if (idx == 3) {
            settingsTab.refresh();
            settingsTab.refreshPriv();
        } else if (idx == 4) {
            logsTab.refresh();
        } else if (idx == 2) {
            monitorTab.refreshCameras();
        }
    }

    private void refreshHeader() {
        try {
            Cfg cfg = Cfg.get(this);
            boolean p2p = RtcHost.get(this).isRunning();
            boolean chan = RtcHost.get(this).statusJson().optBoolean("connected");
            String hn = Identity.hostname(this);
            hdrSub.setText("主机名 " + hn + " · " + (p2p ? (chan ? "手机已接入" : "等待手机接入") : "P2P 未启用"));
            boolean local = true;
            hdrPin.setText("PIN " + (local ? Pin.get(this).plain() : "—"));
            hdrPin.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Ui.input(MainActivity.this, "修改 PIN（6 位数字）", "留空表示不改",
                            "", new Ui.Str() {
                                @Override
                                public void on(String value) {
                                    if (value == null || value.trim().length() == 0) {
                                        return;
                                    }
                                    try {
                                        String pin = Pin.get(MainActivity.this).setPin(value);
                                        Ui.toast(MainActivity.this, "PIN 已更新：" + pin);
                                        refreshHeader();
                                    } catch (Exception e) {
                                        Ui.toast(MainActivity.this, "改 PIN 失败：" + e.getMessage());
                                    }
                                }
                            });
                }
            });
            if (!p2p && cfg.bool("p2p_enabled")) {
                hdrSub.setText("主机名 " + hn + " · P2P 启动中…");
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 权限 / Kiosk
    private void requestPerms() {
        if (Build.VERSION.SDK_INT < 23) {
            return;
        }
        List<String> want = new ArrayList<String>();
        String[] need = new String[]{Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO};
        for (String p : need) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                want.add(p);
            }
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            want.add("android.permission.POST_NOTIFICATIONS");
        }
        if (!want.isEmpty()) {
            requestPermissions(want.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_PERMS) {
            boolean cam = checkSelfPermission(Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED;
            boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
            if (!cam || !mic) {
                Ui.toast(this, "摄像头/麦克风权限被拒绝：叫号照常用，监控与对讲不可用");
            }
        }
    }

    /** 如果开了 Kiosk 且已经有设备所有者权限，进入锁定任务模式。 */
    private void maybeKiosk() {
        try {
            if (!Cfg.get(this).bool("kiosk_enabled")) {
                return;
            }
            String kind = Priv.kind(this);
            if ("none".equals(kind)) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 21) {
                startLockTask();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 打开「默认应用 → 主屏幕」让用户把本 App 设成桌面。 */
    public void openHomeSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                new AlertDialog.Builder(this).setTitle("设为主屏幕应用")
                        .setMessage("系统设置里没有直接的「主屏幕」入口，请到：\n"
                                + "设置 → 应用 → 默认应用 → 主屏幕应用，选「班级叫号器」。")
                        .setPositiveButton("知道了", null).show();
            } catch (Exception ignored) {
                Ui.toast(this, "打不开系统设置，请手动设置默认桌面");
            }
        }
    }
}
