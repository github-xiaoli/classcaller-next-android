package com.xiaoli.xhzx.classcaller.ui;


import com.xiaoli.xhzx.classcaller.core.Speaker;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.Core;
import com.xiaoli.xhzx.classcaller.R;
import com.xiaoli.xhzx.classcaller.core.Api;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Store;
import com.xiaoli.xhzx.classcaller.core.Identity;
import com.xiaoli.xhzx.classcaller.core.NetWatch;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.http.LocalHttp;
import com.xiaoli.xhzx.classcaller.net.RtcHost;
import com.xiaoli.xhzx.classcaller.priv.Priv;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 主界面：**极简**，手机这一端只做「显示」和「设置」。
 *
 * <p>整屏只显示**最新的一条**：叫号语（按设置里的模板生成）或老师发来的文本消息，
 * 谁新显示谁；其中「姓名」和「老师名称」用绿色大字突出。
 * 底部一行小字 `IP:… 主机名:… PIN:…`，右上角只有「设置」。
 *
 * <p>三态：启动页（「科技改变生活」+「班级叫号器正在启动」+ 转圈 + 进度小字）
 * → 主界面 → 二级页（设置 / 名条 / 监控 / 日志）。
 *
 * <p>兼容性：只用 API 21 就有的接口；系统主题色在 {@link Skin} 里按版本判断。
 */
public class MainActivity extends Activity {

    private static final int REQ_PERMS = 1001;

    /** 姓名/老师名的强调色（绿色，按需求「绿色大字体」）。 */
    private static final int NAME_GREEN = 0xFF12A150;
    private static final float NAME_SCALE = 1.28f;

    /** 启动进度小字：只描述在做什么，不显示百分比。 */
    private static final String[] STEPS = {
            "正在读取配置…",
            "正在准备名册与叫号记录…",
            "正在准备语音引擎…",
            "正在检查权限…",
            "正在向云端登记本机…",
            "正在连接信令服务器…",
            "正在启动局域网服务…",
            "准备就绪",
    };

    private View screenSplash;
    private View screenMain;
    private View screenSecondary;
    private TextView splashText;
    private TextView mainText;
    private SevenSegView mainSeven;

    /** 学号区上叠加的绿色滚动消息（文本消息播 1 分钟）。 */
    private TextView mainMsgMarquee;
    /** 消息滚动到什么时候结束（毫秒时间戳）。0 表示当前没有滚动消息。 */
    private long marqueeUntilMs = 0L;
    /** 正在跑的滚动动画。 */
    private android.animation.ObjectAnimator marqueeAnim;
    /** 最后一次有新内容的时间（毫秒），用来判断 10 分钟没叫号。 */
    private long lastDisplayAtMs = 0L;
    /** 每 0.5 秒跑一次的 ticker。 */
    private android.os.Handler uiTick;
    /** 学号区当前显示的是不是空闲时钟。 */
    private boolean showingIdleClock = false;
    /** 正在滚动的消息标识（消息时间戳），避免重复启动动画。 */
    private String marqueeKey = "";
    private TextView mainCallTime;
    private TextView mainOrg;
    private TextView mainBottom;
    private TextView netWarn;
    private TextView secondaryTitle;
    private FrameLayout secondaryContent;

    private SettingsMenuTab settingsTab;
    private RosterTab rosterTab;
    private MonitorTab monitorTab;
    private LogsTab logsTab;

    private final Handler handler = new Handler();

    /**
     * 高频叫号时的显示队列。
     *
     * <p>需求：**语音播报完，才显示下一个数字**。所以收到新叫号先入队，
     * 屏幕显示队首那条；等 Speaker 回调「播完了」（tag=call:&lt;id&gt;）再出队，
     * 队首换人，屏幕才跳到下一个学号。
     */
    private final java.util.ArrayDeque<JSONObject> callQueue = new java.util.ArrayDeque<JSONObject>();
    private long lastQueuedCallId = 0;
    private boolean queuePrimed;
    /** 正在播报的叫号 id：>0 时屏幕锁定显示它，等它播完再换。 */
    private volatile long speakingCallId = 0;
    /** 上一次显示的学号：变了才记一条日志，方便核对「播完才换数字」。 */
    private String lastShownNumber = "";
    /**
     * 开播回调：语音一开始播某条叫号，屏幕就切到那一条。
     *
     * <p>这样就实现了「高频叫号时，语音播报完再显示下一个数字」：
     * 下一条语音没开始播之前，屏幕上一直是正在念的那一个学号。
     */
    private final Speaker.Started speakerStarted = new Speaker.Started() {
        @Override
        public void onStart(final String tag) {
            if (tag == null || !tag.startsWith("call:")) {
                return;
            }
            final long id;
            try {
                id = Long.parseLong(tag.substring(5));
            } catch (Exception e) {
                return;
            }
            speakingCallId = id;
            Ui.run(new Runnable() {
                @Override
                public void run() {
                    showCallById(id);
                }
            });
        }
    };

    private final Speaker.Done speakerDone = new Speaker.Done() {
        @Override
        public void onDone(String tag) {
            if (tag == null || !tag.startsWith("call:")) {
                return;
            }
            long id;
            try {
                id = Long.parseLong(tag.substring(5));
            } catch (Exception e) {
                return;
            }
            speakingCallId = 0;
            boolean popped = false;
            synchronized (callQueue) {
                JSONObject head = callQueue.peekFirst();
                if (head != null && head.optLong("id") == id) {
                    callQueue.pollFirst();
                    popped = true;
                }
            }
            if (!popped) {
                return;
            }
            Ui.run(new Runnable() {
                @Override
                public void run() {
                    refreshMain();
                }
            });
        }
    };
    /** 每个进程只跑一次启动流程（横竖屏切换会重建 Activity，不能重放启动页）。 */
    private static boolean sStarted;

    /** 网页请求「重启软件」时用这个广播通知界面自己重建。 */
    public static final String ACTION_RESTART_UI =
            "com.xiaoli.xhzx.classcaller.RESTART_UI";

    private android.content.BroadcastReceiver restartReceiver;
    /** 这一次运行里是否被「临时解锁」过：解锁后不再自动重新锁定，重启 App 才恢复。 */
    private static boolean sKioskPaused;
    /** 文字自适应的布局监听只挂一次。 */
    private boolean sFitHooked;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refreshMain();
            handler.postDelayed(this, 1500);
        }
    };

    // ================================================================ 生命周期
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Core.ensure(this);
        setContentView(R.layout.activity_main);
        forceLandscape();
        keepScreenOn();

        screenSplash = findViewById(R.id.screen_splash);
        screenMain = findViewById(R.id.screen_main);
        screenSecondary = findViewById(R.id.screen_secondary);
        splashText = (TextView) findViewById(R.id.splash_text);
        mainText = (TextView) findViewById(R.id.main_text);
        mainSeven = (SevenSegView) findViewById(R.id.main_seven);
        mainMsgMarquee = (TextView) findViewById(R.id.main_msg_marquee);
        mainCallTime = (TextView) findViewById(R.id.main_call_time);
        mainOrg = (TextView) findViewById(R.id.main_org);
        mainBottom = (TextView) findViewById(R.id.main_bottom_line);
        netWarn = (TextView) findViewById(R.id.net_warn);
        secondaryTitle = (TextView) findViewById(R.id.secondary_title);
        secondaryContent = (FrameLayout) findViewById(R.id.secondary_content);

        // 0.5 秒 ticker：冒号闪烁 + 10 分钟空闲时钟
        startUiTicker();

        ((TextView) findViewById(R.id.main_settings_btn)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        askSettingsPassword();
                    }
                });
        View restartBtn = findViewById(R.id.main_restart_btn);
        if (restartBtn != null) {
            restartBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askRestart();
                }
            });
        }
        ((TextView) findViewById(R.id.secondary_back)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showMain();
                    }
                });

        // 白底 + 系统主题色（按钮、状态栏）
        Skin.apply(this,
                new int[]{R.id.main_settings_btn, R.id.main_restart_btn, R.id.secondary_back},
                new int[]{R.id.main_bottom_line});
        // 学号统一红色（SevenSegView 默认就是红色，这里不再跟主题色走）
        View sp = findViewById(R.id.splash_spinner);
        if (sp instanceof SpinnerView) {
            ((SpinnerView) sp).setColor(0xFFFFFFFF);        // 启动页转圈：白色
        }
        // 启动页背景、二级页顶栏也跟随系统主题色
        Skin.tintBackgrounds(this, R.id.screen_splash, R.id.secondary_topbar);

        Speaker.addStartListener(speakerStarted);
        Speaker.addDoneListener(speakerDone);
        try {
        } catch (Throwable ignored) {
        }
        showSplash();
        startUp();
    }

    @Override
    protected void onStart() {
        super.onStart();
        com.xiaoli.xhzx.classcaller.core.IdleReturn.onForeground();
    }

    @Override
    protected void onStop() {
        super.onStop();
        com.xiaoli.xhzx.classcaller.core.IdleReturn.onBackground();
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerRestartReceiver();
        forceLandscape();
        dismissKeyguard();
        handler.removeCallbacks(poll);
        handler.post(poll);
        try {
            NetWatch.get(this).addListener(netListener);
            NetWatch.get(this).poke();
        } catch (Throwable ignored) {
        }
        if (settingsTab != null) {
            settingsTab.refreshPermState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poll);
    }

    @Override
    protected void onDestroy() {
        try {
            if (restartReceiver != null) {
                unregisterReceiver(restartReceiver);
                restartReceiver = null;
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
        Speaker.removeStartListener(speakerStarted);
        Speaker.removeDoneListener(speakerDone);
        try {
            NetWatch.get(this).removeListener(netListener);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (screenSecondary != null && screenSecondary.getVisibility() == View.VISIBLE) {
            showMain();
            return;
        }
        moveTaskToBack(true);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_PERMS && settingsTab != null) {
            settingsTab.refreshPermState();
        }
    }

    // ============================================================== 启动进度页
    private void showSplash() {
        screenSplash.setVisibility(View.VISIBLE);
        screenMain.setVisibility(View.GONE);
        screenSecondary.setVisibility(View.GONE);
    }

    private void startUp() {
        if (sStarted) {
            showMain();
            return;
        }
        sStarted = true;
        final long t0 = System.currentTimeMillis();

        // 1) 本地准备（不联网，很快）→ 立刻进主界面，别让「登记主机名」把启动页拖住
        new Thread(new Runnable() {
            @Override
            public void run() {
                step(STEPS[0]);
                sleep(100);
                try {
                    Cfg.get(MainActivity.this).asMap();
                } catch (Throwable ignored) {
                }
                step(STEPS[1]);
                sleep(100);
                try {
                    com.xiaoli.xhzx.classcaller.core.Store.get(MainActivity.this).rosterCount();
                    Pin.get(MainActivity.this).plain();
                } catch (Throwable ignored) {
                }
                step(STEPS[2]);
                sleep(120);
                try {
                    com.xiaoli.xhzx.classcaller.core.Speaker.get(MainActivity.this);
                } catch (Throwable ignored) {
                }
                step(STEPS[3]);
                try {
                    LocalHttp.get(MainActivity.this).start();     // 局域网服务是本地活，先起
                } catch (Throwable ignored) {
                }
                long spent = System.currentTimeMillis() - t0;
                if (spent < 1100) {
                    sleep(1100 - spent);                          // 启动页至少露一下
                }
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        showMain();
                        requestPerms(false);
                        maybeKiosk();
                        startBurnInShift();
                    }
                });

                // 2) 联网相关的放后台：云端登记 → P2P 信令；失败了慢慢重试，界面不受影响
                step(STEPS[4]);
                boolean claimed = false;
                for (int i = 0; i < 3 && !claimed; i++) {
                    try {
                        claimed = Identity.reclaim(MainActivity.this, true).optBoolean("claimed");
                    } catch (Throwable ignored) {
                    }
                    if (!claimed) {
                        sleep(8000);
                    }
                }
                step(STEPS[5]);
                try {
                    if (Cfg.get(MainActivity.this).bool("p2p_enabled")) {
                        RtcHost.get(MainActivity.this).start();
                    }
                } catch (Throwable ignored) {
                }
                step(STEPS[7]);
                Ui.run(new Runnable() {
                    @Override
                    public void run() {
                        refreshMain();
                    }
                });
            }
        }, "startup").start();
    }

    private void step(final String text) {
        Ui.run(new Runnable() {
            @Override
            public void run() {
                if (splashText != null) {
                    splashText.setText(text);
                }
            }
        });
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 注册「网页请求重启软件」的广播（界面自己重建，不靠后台拉起）。 */
    private void registerRestartReceiver() {
        try {
            if (restartReceiver != null) {
                return;
            }
            restartReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, Intent i) {
                    com.xiaoli.xhzx.classcaller.core.Store.get(MainActivity.this)
                            .log("restart", "网页请求重启软件 → 重建界面");
                    doRestartUi();
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter(ACTION_RESTART_UI);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(restartReceiver, f, android.content.Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(restartReceiver, f);
            }
        } catch (Throwable ignored) {
        }
    }

    // ================================================================== 重启
    /**
     * 「重启」按钮：① 先问重启设备还是重启软件；② 再滑动确认一次才真执行。
     *
     * <p>为什么要两道：设备挂在教室墙上/讲台上，误触很常见，
     * 一旦误重启（尤其整机）会打断上课。滑动那一步单点不会触发。
     */
    /**
     * 进入设置前的密码校验。
     *
     * <p>规则：没设密码 → 直接进；设了密码 → 必须输对。
     * 对话框下方提供「重置密码」：点了会**清空密码并按事故录像处理**（静默录一段），然后放行。
     */
    private void askSettingsPassword() {
        String pwd = "";
        try {
            pwd = Cfg.adminPwd(this);
        } catch (Throwable ignored) {
        }
        if (pwd == null || pwd.trim().length() == 0) {
            // 按需求：只有「重置密码」算事故；无密码直接进设置不算
            showScreen("settings");
            return;
        }
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("请输入设置密码");
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle("需要密码")
                .setMessage("进入设置需要密码")
                .setView(et)
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String input = et.getText() == null ? "" : et.getText().toString().trim();
                        String expect = Cfg.adminPwd(MainActivity.this);
                        if (expect != null && expect.equals(input)) {
                            showScreen("settings");
                        } else {
                            Ui.toast(MainActivity.this, "密码不正确");
                        }
                    }
                })
                .setNeutralButton("重置密码", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            Cfg.setAdminPwd(MainActivity.this, "");
                        } catch (Throwable ignored) {
                        }
                        // 重置密码按事故处理：静默录一段
                        try {
                            if (Cfg.get(MainActivity.this).bool("rec_inc_reset_pwd")) {
                                com.xiaoli.xhzx.classcaller.core.Rec.get(MainActivity.this)
                                        .trigger("reset_pwd");
                            }
                        } catch (Throwable ignored) {
                        }
                        Ui.toast(MainActivity.this, "密码已重置");
                        showScreen("settings");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askRestart() {
        final String[] items = {"重启软件（只重新启动叫号器）", "重启设备（整台平板重启）"};
        try {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("重启")
                    .setItems(items, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int which) {
                            if (which == 0) {
                                confirmSlide("确认重启软件？", "按住圆点，向右滑到底",
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                restartApp();
                                            }
                                        });
                            } else {
                                confirmSlide("确认重启设备？", "按住圆点，向右滑到底",
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                restartDevice();
                                            }
                                        });
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable e) {
            toast("打不开重启菜单：" + e.getMessage());
        }
    }

    /**
     * 第二步确认：滑动条。
     */
    private void confirmSlide(String title, String hint, final Runnable action) {
        try {
            SlideToConfirmView slide = new SlideToConfirmView(this);
            slide.setHint(hint);
            try {
                slide.setFillColor(Skin.accent(this));
            } catch (Throwable ignored) {
            }

            int pad = (int) (20 * getResources().getDisplayMetrics().density);
            android.widget.LinearLayout box = new android.widget.LinearLayout(this);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setPadding(pad, pad, pad, pad);

            TextView t = new TextView(this);
            t.setText(title);
            t.setTextSize(16f);
            t.setPadding(0, 0, 0, (int) (14 * getResources().getDisplayMetrics().density));
            box.addView(t);
            box.addView(slide, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (int) (56 * getResources()
                    .getDisplayMetrics().density)));

            final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                    .setView(box)
                    .setNegativeButton("取消", null)
                    .create();
            slide.setOnConfirmed(new SlideToConfirmView.OnConfirmed() {
                @Override
                public void onConfirmed() {
                    try {
                        dlg.dismiss();
                    } catch (Throwable ignored) {
                    }
                    action.run();
                }
            });
            dlg.show();
        } catch (Throwable e) {
            toast("打不开确认框：" + e.getMessage());
        }
    }

    /**
     * 重启软件。
     *
     * <p>做法：停服务 → 清启动标记 → {@code recreate()}，即界面自己重建一遍
     * （重新走启动页、重新初始化服务）。用户看到的就是「软件重启了」。
     *
     * <p>为什么不用「新开一个界面 / 杀进程」：Android 10+ 限制后台启动界面，
     * 从网页触发时 {@code startActivity} 常常被静默拦掉，结果是「点了没反应」；
     * 而杀进程后如果本 App 不是主屏幕应用就再也回不来。
     */
    private void restartApp() {
        try {
            toast("正在重启软件…");
            com.xiaoli.xhzx.classcaller.core.Store.get(this).log("restart", "用户点「重启软件」");
            doRestartUi();
        } catch (Throwable e) {
            toast("重启软件失败：" + e.getMessage());
        }
    }

    /** 停服务 + 重建界面（设备本机按钮和网页请求共用）。 */
    private void doRestartUi() {
        try {
            com.xiaoli.xhzx.classcaller.Core.stopAll(this);
        } catch (Throwable ignored) {
        }
        sStarted = false;
        try {
            recreate();
        } catch (Throwable e) {
            toast("界面重建失败：" + e.getMessage());
        }
    }

    /** 重启设备：要设备所有者权限（Dhizuku）。 */
    private void restartDevice() {
        toast("正在请求重启设备…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final org.json.JSONObject r =
                        com.xiaoli.xhzx.classcaller.priv.Priv.reboot(MainActivity.this);
                final boolean ok = r != null && r.optBoolean("ok");
                final String msg = r == null ? "没有响应"
                        : (ok ? "设备正在重启…" : r.optString("error", "重启失败"));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast(msg);
                    }
                });
                if (ok) {
                    com.xiaoli.xhzx.classcaller.core.Store.get(MainActivity.this).log("restart", "用户点「重启设备」");
                }
            }
        }).start();
    }

    private void toast(String msg) {
        try {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    // ================================================================== 主界面
    private void showMain() {
        screenSplash.setVisibility(View.GONE);
        screenSecondary.setVisibility(View.GONE);
        screenMain.setVisibility(View.VISIBLE);
        refreshMain();
    }

    private void showScreen(String name) {
        View content;
        String title;
        if ("roster".equals(name)) {
            if (rosterTab == null) {
                rosterTab = new RosterTab(this);
            }
            content = rosterTab.view();
            rosterTab.refresh();
            title = "名条管理";
        } else if ("monitor".equals(name)) {
            if (monitorTab == null) {
                monitorTab = new MonitorTab(this);
            }
            content = monitorTab.view();
            monitorTab.refreshCameras();
            title = "监控预览";
        } else if ("logs".equals(name)) {
            if (logsTab == null) {
                logsTab = new LogsTab(this);
            }
            content = logsTab.view();
            logsTab.refresh();
            title = "运行日志";
        } else {
            if (settingsTab == null) {
                settingsTab = new SettingsMenuTab(this);
            }
            content = settingsTab.view();
            settingsTab.refresh();
            settingsTab.refreshPriv();
            settingsTab.refreshPermState();
            title = "设置";
        }
        if (monitorTab != null && !"monitor".equals(name)) {
            monitorTab.onHidden();                 // 离开就停掉取帧
        }
        secondaryContent.removeAllViews();
        secondaryContent.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        Skin.tintButtons(this, content);        // 设置页/名条页里的按钮也跟随主题色
        Skin.tintBackgrounds(this, R.id.secondary_topbar);
        secondaryTitle.setText(title);
        screenMain.setVisibility(View.GONE);
        screenSecondary.setVisibility(View.VISIBLE);
    }

    /** 设置页里的入口按钮调这个。 */
    public void gotoSecondary(String name) {
        showScreen(name);
    }

    // ===================== 学号区：绿色滚动消息 + 空闲时钟 =====================

    /** 多久没叫号就显示当前时间（默认 10 分钟，配置项 idle_clock_sec）。 */
    private long idleClockMs() {
        int sec = 600;
        try {
            sec = com.xiaoli.xhzx.classcaller.core.Cfg.get(this).num("idle_clock_sec");
        } catch (Throwable ignored) {
        }
        return (sec <= 0 ? 600 : sec) * 1000L;
    }

    /** 文本消息在学号区滚动多久（默认 1 分钟，配置项 msg_marquee_sec）。 */
    private long msgMarqueeMs() {
        int sec = 60;
        try {
            sec = com.xiaoli.xhzx.classcaller.core.Cfg.get(this).num("msg_marquee_sec");
        } catch (Throwable ignored) {
        }
        return (sec <= 0 ? 60 : sec) * 1000L;
    }

    /** 文本消息：在学号区从右往左滚（绿色），到点自动让回学号。 */
    private void showMsgMarquee(String text) {
        if (mainMsgMarquee == null) {
            return;
        }
        String t = text == null ? "" : text.trim();
        if (t.length() == 0) {
            hideMsgMarquee();
            return;
        }
        marqueeUntilMs = System.currentTimeMillis() + msgMarqueeMs();
        if (mainSeven != null) {
            mainSeven.setVisibility(View.GONE);
        }
        mainMsgMarquee.setVisibility(View.VISIBLE);
        // singleLine=true 会给 END 省略号（长消息被截成「…」）——这里显式关掉，
        // 并按完整文本宽度测量，保证整条消息都能滚出来。
        mainMsgMarquee.setSingleLine(false);
        mainMsgMarquee.setEllipsize(null);
        mainMsgMarquee.setHorizontallyScrolling(true);
        mainMsgMarquee.setMaxLines(1);
        mainMsgMarquee.setText(t);
        mainMsgMarquee.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int fullW = Math.max(mainMsgMarquee.getMeasuredWidth(),
                (int) Math.ceil(mainMsgMarquee.getPaint().measureText(t)) + 8);
        // 关键：不能用 setWidth（父 FrameLayout 用 AT_MOST 测量会把它夹回屏幕宽度，
        // 于是尾部永远滚不出来 = 看起来"被截断"）。直接给一个超出父容器的宽度。
        android.widget.FrameLayout.LayoutParams mlp =
                new android.widget.FrameLayout.LayoutParams(fullW,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.gravity = android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.LEFT;
        mainMsgMarquee.setLayoutParams(mlp);
        startMarqueeAnim();
    }

    private void startMarqueeAnim() {
        stopMarqueeAnim();
        final TextView tv = mainMsgMarquee;
        if (tv == null) {
            return;
        }
        tv.post(new Runnable() {
            @Override
            public void run() {
                if (tv.getWidth() == 0) {
                    return;
                }
                float pw = getResources().getDisplayMetrics().widthPixels;
                float tw = tv.getPaint().measureText(String.valueOf(tv.getText()));
                float from = pw;
                float to = -tw;
                tv.setTranslationX(from);
                // 约 0.55px/毫秒（≈550px/秒），最短 3 秒一轮
                long dur = (long) Math.max(3000, (from - to) / 0.55f);
                marqueeAnim = android.animation.ObjectAnimator.ofFloat(tv, "translationX", from, to);
                marqueeAnim.setDuration(dur);
                marqueeAnim.setInterpolator(new android.view.animation.LinearInterpolator());
                marqueeAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                marqueeAnim.start();
            }
        });
    }

    private void stopMarqueeAnim() {
        if (marqueeAnim != null) {
            try {
                marqueeAnim.cancel();
            } catch (Throwable ignored) {
            }
            marqueeAnim = null;
        }
    }

    private void hideMsgMarquee() {
        marqueeUntilMs = 0L;
        marqueeKey = "";
        stopMarqueeAnim();
        if (mainMsgMarquee != null) {
            mainMsgMarquee.setVisibility(View.GONE);
            mainMsgMarquee.setTranslationX(0f);
        }
        if (mainSeven != null && mainSeven.getVisibility() != View.VISIBLE) {
            mainSeven.setVisibility(View.VISIBLE);
        }
    }

    /** 每 0.5 秒跑一次：冒号闪烁 + 判断要不要显示空闲时钟。 */
    private int p2pWatchdogTicks = 0;

    /**
     * 确保 P2P 主机在跑。
     *
     * <p>以前只有启动流程里调一次 start()，一旦那次失败（或被系统杀掉后重建进程），
     * 主机就一直停着 —— 表现就是「软件开着但浏览器连不上，重启软件才好」。
     */
    private void ensureP2pRunning() {
        try {
            if (!Cfg.get(this).bool("p2p_enabled")) {
                return;
            }
            RtcHost host = RtcHost.get(this);
            JSONObject st = host.statusJson();
            if (st != null && st.optBoolean("enabled")) {
                return;
            }
            Store.get(this).log("p2p.watchdog", "检测到 P2P 主机未运行，自动拉起");
            host.start();
        } catch (Throwable e) {
            android.util.Log.w("CcMain", "P2P 看门狗失败", e);
        }
    }

    private void startUiTicker() {
        if (uiTick != null) {
            return;
        }
        uiTick = new android.os.Handler();
        uiTick.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    tickHalfSecond();
                } catch (Throwable ignored) {
                }
                // P2P 看门狗：每 30 秒确认主机还在跑（重启/异常退出后自动拉起）
                try {
                    p2pWatchdogTicks++;
                    if (p2pWatchdogTicks >= 60) {
                        p2pWatchdogTicks = 0;
                        ensureP2pRunning();
                    }
                } catch (Throwable ignored) {
                }
                if (uiTick != null) {
                    uiTick.postDelayed(this, 500);
                }
            }
        }, 500);
    }

    private void tickHalfSecond() {
        if (screenMain == null || screenMain.getVisibility() != View.VISIBLE) {
            return;
        }
        if (marqueeUntilMs > 0L && System.currentTimeMillis() >= marqueeUntilMs) {
            hideMsgMarquee();
            refreshMain();
            return;
        }
        boolean idle = lastDisplayAtMs > 0L
                && (System.currentTimeMillis() - lastDisplayAtMs) >= idleClockMs()
                && marqueeUntilMs == 0L
                && speakingCallId <= 0;
        if (idle) {
            showIdleClock();
        } else if (showingIdleClock) {
            showingIdleClock = false;
            refreshMain();
        }
    }

    /** 学号区显示当前时间 MM:SS（红色数码管），冒号 0.5 秒亮 / 0.5 秒灭。 */
    private void showIdleClock() {
        if (mainSeven == null) {
            return;
        }
        java.util.Calendar c = java.util.Calendar.getInstance();
        String hm = String.format(java.util.Locale.US, "%02d:%02d",
                c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE));
        if (!showingIdleClock) {
            showingIdleClock = true;
            if (mainSeven.getVisibility() != View.VISIBLE) {
                mainSeven.setVisibility(View.VISIBLE);
            }
            // 显示时钟时，下面那行字也回到「首次打开」的状态
            setMainText("等待叫号…", null);
        }
        if (!hm.equals(mainSeven.getText())) {
            mainSeven.setText(hm);
        }
        mainSeven.setColonOn((System.currentTimeMillis() / 500L) % 2L == 0L);
    }

    /** 把 yyyy-MM-dd HH:mm:ss 解析成毫秒；解析不了返回 0。 */
    private long parseTs(String s) {
        if (s == null || s.length() < 19) {
            return 0L;
        }
        try {
            java.text.SimpleDateFormat f =
                    new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
            java.util.Date d = f.parse(s.substring(0, 19));
            return d == null ? 0L : d.getTime();
        } catch (Throwable e) {
            return 0L;
        }
    }

    /** 主界面刷新：显示「最新的一条」——叫号语或文本消息，谁新显示谁。 */
    private void refreshMain() {
        if (screenMain == null || screenMain.getVisibility() != View.VISIBLE) {
            return;
        }
        ApiTask.run(this, "status", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject s) {
                // 先同步「显示队列」（高频叫号时按播报顺序显示）
                syncCallQueue();
                // 底部小字：IP / 主机名 / PIN
                int port = s.optInt("http_port", 0);
                org.json.JSONArray ips = s.optJSONArray("lan_ips");
                String ip = ips != null && ips.length() > 0 ? ips.optString(0) : "";
                StringBuilder bottom = new StringBuilder();
                bottom.append("IP:").append(ip.length() == 0 ? "—" : ip)
                        .append("   ").append(port > 0 ? ("端口:" + port + "   ") : "")
                        .append("主机名:").append(s.optString("hostname", "—"))
                        .append("   PIN:").append(Pin.get(MainActivity.this).plain());
                mainBottom.setText(bottom.toString());
                if (mainOrg != null) {
                    // 显示系统里真正的设备组织名（锁屏「此设备由 XXX 管理」那个）
                    String sysOrg = s.optString("org_name_system", "");
                    String cfgOrg = s.optString("org_name", "");
                    mainOrg.setText(sysOrg.length() > 0 ? sysOrg : cfgOrg);
                }

                // 主区域：最新一条
                JSONObject call = s.optJSONObject("last_call");
                // 高频叫号：屏幕显示「队首那条」，等语音播完（Speaker 回调）才出队换下一个
                // 高频叫号时，屏幕显示的是「正在播的那一条」：
                // 由 Speaker 的开播回调 showCallById() 负责，这里不抢。
                if (speakingCallId > 0) {
                    return;
                }
                JSONObject msg = s.optJSONObject("last_message");
                if (mainSeven != null && speakingCallId <= 0
                        && !showingIdleClock && marqueeUntilMs == 0L) {
                    // 数码管固定 3 位，不足补 0：15 → 015、7 → 007
                    // （正在播报时不动，交给开播回调 renderCall，避免两个来源抢写）
                    String shownNum = call == null ? "" : pad3(call.optString("number"));
                    mainSeven.setText(shownNum);
                    if (!shownNum.equals(lastShownNumber)) {
                        lastShownNumber = shownNum;
                        try {
                            com.xiaoli.xhzx.classcaller.core.Store.get(MainActivity.this)
                                    .log("display", "屏幕显示学号 " + (shownNum.length() == 0 ? "—" : shownNum));
                        } catch (Throwable ignored) {
                        }
                    }
                }
                // 叫号时间（消息更新时显示消息时间）
                if (mainCallTime != null) {
                    String callTime = call == null ? "" : call.optString("ts");
                    String msgTime = msg == null ? "" : msg.optString("ts");
                    boolean showMsg = msg != null && msgTime.compareTo(callTime) >= 0;
                    String use = showMsg ? msgTime : callTime;
                    if (use.length() > 16) {
                        mainCallTime.setText((showMsg ? "消息 " : "叫号 ") + use.substring(11, 16));
                    } else {
                        mainCallTime.setText("");
                    }
                }
                String callTs = call == null ? "" : call.optString("ts");
                String msgTs = msg == null ? "" : msg.optString("ts");

                // 记录最后一次有新内容的时间
                long callMs = parseTs(callTs);
                long msgMs = parseTs(msgTs);
                long newestMs = Math.max(callMs, msgMs);
                if (newestMs > 0L) {
                    lastDisplayAtMs = newestMs;
                }
                // 文本消息：学号区绿色滚动（按消息时间戳判断，刷新不会重复触发）
                boolean msgFresh = msg != null && msgMs >= callMs
                        && (System.currentTimeMillis() - msgMs) < msgMarqueeMs();
                if (msgFresh) {
                    if (!msgTs.equals(marqueeKey)) {
                        marqueeKey = msgTs;
                        showMsgMarquee(msg.optString("text", ""));
                    }
                } else if (marqueeUntilMs > 0L) {
                    hideMsgMarquee();
                }

                if (call == null && msg == null) {
                    setMainText("等待叫号…", null);
                    return;
                }
                // 空闲时钟期间，下面那行固定显示「等待叫号…」，不被旧的叫号/消息覆盖
                if (showingIdleClock) {
                    setMainText("等待叫号…", null);
                    return;
                }
                // yyyy-MM-dd HH:mm:ss 的字符串可以直接比大小
                if (msg != null && msgTs.compareTo(callTs) >= 0) {
                    setMainText(msg.optString("text"),
                            new String[]{msg.optString("teacher")});
                    return;
                }
                String phrase = call.optString("phrase");
                if (phrase == null || phrase.length() == 0) {
                    phrase = Api.composePhrase(Cfg.get(MainActivity.this).str("phrase"),
                            call.optString("number"), call.optString("name"),
                            call.optString("teacher"), call.optString("note"));
                }
                setMainText(phrase,
                        new String[]{call.optString("name"), call.optString("teacher")});
            }
        });
    }

    /**
     * 屏幕永不熄灭 + 越过锁屏显示。
     *
     * <p>教室平板的典型用法是插着电、常亮摆一整天，所以：
     * <ul>
     *   <li>{@code FLAG_KEEP_SCREEN_ON}：本窗口常亮，不会因为系统超时息屏（不需要提权）；</li>
     *   <li>{@code setShowWhenLocked/setTurnScreenOn}（8.1+）或旧的两个 flag：
     *       就算被锁屏了，本页也会顶上来亮屏显示。</li>
     * </ul>
     * 想彻底禁止锁屏（连推电源键都不回锁屏），要靠设备所有者里的
     * {@code setKeyguardDisabled + setMaximumTimeToLock(0)}，见 docs/提权与设备保护.md。
     */
    /**
     * 叫号屏固定横屏。
     *
     * <p>光靠 {@code sensorLandscape} 不够：设备本身竖着的时候，系统会把固定横屏的 App
     * 「信箱化」成上面一条 + 下面全黑。所以还要把**系统方向**锁成横向——
     * 这需要「修改系统设置」权限（`WRITE_SETTINGS`，设置里点一次即可，不需要提权）。
     */
    private void forceLandscape() {
        try {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } catch (Throwable ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!android.provider.Settings.System.canWrite(MainActivity.this)) {
                        askWriteSettingsOnce();
                        return;
                    }
                    android.provider.Settings.System.putInt(getContentResolver(),
                            android.provider.Settings.System.ACCELEROMETER_ROTATION, 0);
                    android.provider.Settings.System.putInt(getContentResolver(),
                            android.provider.Settings.System.USER_ROTATION, 1);
                } catch (Throwable ignored) {
                }
            }
        }, "rotate-lock").start();
    }

    /** 只弹一次「修改系统设置」的授权页，别每次启动都跳。 */
    private void askWriteSettingsOnce() {
        try {
            if (Cfg.get(this).bool("write_settings_asked")) {
                return;
            }
            Cfg.get(this).update(java.util.Collections.<String, Object>singletonMap(
                    "write_settings_asked", true));
            Ui.run(new Runnable() {
                @Override
                public void run() {
                    try {
                        Ui.toast(MainActivity.this, "给一次「修改系统设置」权限，叫号屏才能锁横屏");
                        startActivity(new Intent(
                                android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                android.net.Uri.parse("package:" + getPackageName()))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void keepScreenOn() {
        try {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            // FLAG_DISMISS_KEYGUARD 对「滑动解锁」这种**非安全**锁屏有效：本页一显示就把锁屏顶掉。
            // （设了 PIN/图案的安全锁屏它顶不掉，那种只能靠设备所有者 setKeyguardDisabled。）
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | android.view.WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
            if (Build.VERSION.SDK_INT >= 27) {
                setShowWhenLocked(true);
                setTurnScreenOn(true);
            }
            dismissKeyguard();
        } catch (Throwable ignored) {
        }
    }

    /** 8.0+ 用官方接口再请求一次「把锁屏收起来」（非安全锁屏会直接消失）。 */
    private void dismissKeyguard() {
        try {
            if (Build.VERSION.SDK_INT < 26) {
                return;
            }
            android.app.KeyguardManager km =
                    (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                km.requestDismissKeyguard(this, null);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 防烧屏：每隔一段时间把整屏内容**轻轻挪几个像素**。
     *
     * <p>教室屏一整天显示同一个大红学号和同一句话，长时间静止确实会留残影
     * （LCD 是「图像残留」，OLED 是不可逆「烧屏」）。像素漂移是最省事、零成本的缓解办法：
     * 肉眼看不出，但让每个像素的负担轮流分担。
     */
    private void startBurnInShift() {
        final View target = findViewById(R.id.screen_main);
        if (target == null) {
            return;
        }
        final java.util.Random rnd = new java.util.Random();
        final float dp = getResources().getDisplayMetrics().density;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    target.setTranslationX((rnd.nextInt(9) - 4) * dp);
                    target.setTranslationY((rnd.nextInt(7) - 3) * dp);
                } catch (Throwable ignored) {
                }
                handler.postDelayed(this, 90000);      // 90 秒挪一次
            }
        }, 90000);
    }

    /** 学号补成 3 位（超过 3 位就原样显示）。 */
    private static String pad3(String num) {
        String n = num == null ? "" : num.trim();
        if (n.length() == 0) {
            return "";
        }
        if (n.length() >= 3) {
            return n;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = n.length(); i < 3; i++) {
            sb.append('0');
        }
        return sb.append(n).toString();
    }

    /**
     * 把最近几次叫号同步到显示队列里。
     *
     * <p>第一次同步只「对齐游标 + 把最新那条放进队」，避免把历史记录一条条重放。
     */
    private void syncCallQueue() {
        JSONObject p = new JSONObject();
        try {
            p.put("limit", 10);
        } catch (Exception ignored) {
        }
        ApiTask.run(this, "calls.list", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject res) {
                org.json.JSONArray arr = res.optJSONArray("calls");
                if (arr == null || arr.length() == 0) {
                    return;
                }
                java.util.List<JSONObject> list = new java.util.ArrayList<JSONObject>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.optJSONObject(i);
                    if (c != null) {
                        list.add(c);
                    }
                }
                java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
                    @Override
                    public int compare(JSONObject a, JSONObject b) {
                        return Long.compare(a.optLong("id"), b.optLong("id"));
                    }
                });
                boolean added = false;
                synchronized (callQueue) {
                    if (!queuePrimed) {
                        queuePrimed = true;
                        JSONObject newest = list.get(list.size() - 1);
                        lastQueuedCallId = newest.optLong("id");
                        callQueue.addLast(newest);
                        added = true;
                    } else {
                        for (JSONObject c : list) {
                            if (c.optLong("id") > lastQueuedCallId) {
                                callQueue.addLast(c);
                                lastQueuedCallId = c.optLong("id");
                                added = true;
                            }
                        }
                    }
                }
                if (added) {
                    refreshMain();
                }
            }
        });
    }


    /**
     * 按记录 id 显示某一次叫号（开播时用）。
     *
     * <p>找不到就退回显示最新一条。
     */
    private void showCallById(final long id) {
        JSONObject p = new JSONObject();
        try {
            p.put("limit", 30);
        } catch (Exception ignored) {
        }
        ApiTask.run(this, "calls.list", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject res) {
                org.json.JSONArray arr = res.optJSONArray("calls");
                if (arr == null) {
                    return;
                }
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.optJSONObject(i);
                    if (c != null && c.optLong("id") == id) {
                        renderCall(c);
                        return;
                    }
                }
            }
        });
    }

    /** 把一条叫号记录画到屏幕上（数码管 + 叫号语 + 时间）。 */
    private void renderCall(JSONObject call) {
        if (call == null) {
            return;
        }
        if (mainSeven != null) {
            String shownNum = pad3(call.optString("number"));
            mainSeven.setText(shownNum);
            if (!shownNum.equals(lastShownNumber)) {
                lastShownNumber = shownNum;
                try {
                    com.xiaoli.xhzx.classcaller.core.Store.get(MainActivity.this)
                            .log("display", "屏幕显示学号 " + (shownNum.length() == 0 ? "-" : shownNum));
                } catch (Throwable ignored) {
                }
            }
        }
        if (mainCallTime != null) {
            String ts = call.optString("ts");
            if (ts.length() > 16) {
                mainCallTime.setText("叫号 " + ts.substring(11, 16));
            }
        }
        String phrase = call.optString("phrase");
        if (phrase == null || phrase.length() == 0) {
            phrase = Api.composePhrase(Cfg.get(MainActivity.this).str("phrase"),
                    call.optString("number"), call.optString("name"),
                    call.optString("teacher"), call.optString("note"));
        }
        setMainText(phrase, new String[]{call.optString("name"), call.optString("teacher")});
    }

    /** 白底主区域写一段文字，把 greenWords（姓名、老师名）放大并染绿。 */
    private void setMainText(String text, String[] greenWords) {
        if (mainText == null) {
            return;
        }
        String t = text == null ? "" : text;
        if (t.length() == 0) {
            t = "等待叫号…";
        }
        SpannableStringBuilder sb = new SpannableStringBuilder(t);
        if (greenWords != null) {
            for (String w : greenWords) {
                if (w == null) {
                    continue;
                }
                String word = w.trim();
                if (word.length() == 0) {
                    continue;
                }
                int from = 0;
                while (true) {
                    int at = t.indexOf(word, from);
                    if (at < 0) {
                        break;
                    }
                    sb.setSpan(new ForegroundColorSpan(NAME_GREEN), at, at + word.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new RelativeSizeSpan(NAME_SCALE), at, at + word.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    from = at + word.length();
                }
            }
        }
        mainText.setTypeface(Typeface.DEFAULT_BOLD);
        mainText.setText(sb);
        fitTextToView();
        if (!sFitHooked) {
            sFitHooked = true;
            mainText.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t2, int r, int b,
                                           int ol, int ot, int or, int ob) {
                    if (b - t2 != ob - ot) {
                        fitTextToView();       // 尺寸变了（旋转/改字号）重新适配一次
                    }
                }
            });
        }
    }

    /**
     * 让这段字**尽可能大地铺满屏幕**：二分找最大字号，塞得下就再大一点。
     *
     * <p>用 {@link android.text.StaticLayout} 实测换行后的总高度，
     * 所以长句子会自动折成两三行、并且每行都用满宽度 —— 不用猜字号。
     */
    private void fitTextToView() {
        final TextView tv = mainText;
        if (tv == null) {
            return;
        }
        tv.post(new Runnable() {
            @Override
            public void run() {
                try {
                    int w = tv.getWidth() - tv.getPaddingLeft() - tv.getPaddingRight();
                    // 高度再留 4% 余量：粗体中文的行高比理论值略高，不留会被切掉最后一笔
                    int h = (int) ((tv.getHeight() - tv.getPaddingTop()
                            - tv.getPaddingBottom()) * 0.96f);
                    CharSequence cs = tv.getText();
                    if (w <= 0 || h <= 0 || cs == null || cs.length() == 0) {
                        return;
                    }
                    float sd = tv.getResources().getDisplayMetrics().scaledDensity;
                    float extra = tv.getLineSpacingExtra();
                    android.text.TextPaint paint = new android.text.TextPaint(tv.getPaint());
                    paint.setTypeface(tv.getTypeface());
                    float lo = 14f;
                    float hi = 220f;
                    float best = lo;
                    for (int i = 0; i < 16; i++) {
                        float mid = (lo + hi) / 2f;
                        paint.setTextSize(mid * sd);
                        android.text.StaticLayout sl = new android.text.StaticLayout(
                                cs, paint, w, android.text.Layout.Alignment.ALIGN_NORMAL,
                                1.0f, extra, false);
                        if (sl.getHeight() <= h) {
                            best = mid;
                            lo = mid;
                        } else {
                            hi = mid;
                        }
                    }
                    // 上限 64sp：叫号语再长也别压过上面的大号学号
                    tv.setTextSize(Math.min(best, 64f));
                } catch (Throwable ignored) {
                }
            }
        });
    }

    // ================================================================ 断网告警
    private final NetWatch.Listener netListener = new NetWatch.Listener() {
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

    // ==================================================================== 权限
    public void requestPermsManually() {
        requestPerms(true);
    }

    private void requestPerms(boolean force) {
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
        if (want.isEmpty()) {
            if (force) {
                Ui.toast(this, "权限都齐了");
            }
            return;
        }
        requestPermissions(want.toArray(new String[0]), REQ_PERMS);
    }

    /** 「设为主屏幕应用」：能直达就直达，不能就教用户点哪。 */
    public void openHomeSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        } catch (Exception ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            new AlertDialog.Builder(this)
                    .setTitle("设为主屏幕应用")
                    .setMessage("系统设置里没有「主屏幕」直达入口，请手动走：\n\n"
                            + "设置 → 应用（应用管理）→ 默认应用 → 主屏幕应用\n"
                            + "→ 选「班级叫号器」\n\n"
                            + "设好后：开机、按 Home 都会回到叫号界面。")
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Exception e) {
            Ui.toast(this, "打不开系统设置，请手动设置默认桌面");
        }
    }

    /**
     * 进入 Kiosk（锁定任务）。
     *
     * <p>关键：如果本 App **没有**被设备所有者列入锁定任务白名单，
     * `startLockTask()` 会退化成系统的「屏幕固定」，每次启动都弹一个
     * 「应用已固定 / 此屏幕会固定显示…」的对话框糊在脸上。
     * 所以必须先问 {@link android.app.admin.DevicePolicyManager#isLockTaskPermitted}，
     * 只有确实被允许时才锁。
     */
    /**
     * 临时解锁一次：退出 Kiosk / 屏幕固定，让用户能回桌面、改设置。
     *
     * <p>只对「本次运行」有效 —— 下次打开 App 会重新锁上，
     * 免得学生随手一点就永久解除保护。
     */
    public void exitKioskOnce() {
        sKioskPaused = true;
        boolean ok = false;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            int state = am == null ? 0 : am.getLockTaskModeState();
            if (state != android.app.ActivityManager.LOCK_TASK_MODE_NONE) {
                stopLockTask();
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        Ui.toast(this, ok ? "已临时解锁（下次打开 App 会重新锁定）"
                : "当前没有处于锁定状态");
        refreshMain();
    }

    private void maybeKiosk() {
        try {
            if (sKioskPaused) {
                return;                     // 用户刚点过「临时解锁一次」
            }
            if (!Cfg.get(this).bool("kiosk_enabled")) {
                return;
            }
            if ("none".equals(Priv.kind(this))) {
                return;
            }
            if (Build.VERSION.SDK_INT < 21) {
                return;
            }
            android.app.admin.DevicePolicyManager dpm =
                    (android.app.admin.DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
            if (dpm != null && !dpm.isLockTaskPermitted(getPackageName())) {
                // 白名单丢了（典型：「解除限制」把 setLockTaskPackages 清空了，但开关还开着）。
                // 以前这里直接 return —— 静默不锁，看起来就是「信息亭模式失效」。
                // 现在按配置重新 apply 一遍把白名单补回来，补完再锁。
                try {
                    com.xiaoli.xhzx.classcaller.core.Store.get(this).log("kiosk",
                            "信息亭开着但锁定任务白名单是空的，自动补写");
                } catch (Throwable ignored) {
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            com.xiaoli.xhzx.classcaller.priv.Priv.applyFromCfg(MainActivity.this);
                        } catch (Throwable ignored) {
                        }
                        Ui.run(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    android.app.admin.DevicePolicyManager d2 =
                                            (android.app.admin.DevicePolicyManager)
                                                    getSystemService(DEVICE_POLICY_SERVICE);
                                    if (d2 != null && d2.isLockTaskPermitted(getPackageName())
                                            && !sKioskPaused) {
                                        startLockTask();
                                        try {
                                            com.xiaoli.xhzx.classcaller.core.Store.get(MainActivity.this)
                                                    .log("kiosk", "白名单已补写，信息亭重新锁定");
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                    }
                }, "kiosk-heal").start();
                return;
            }
            if (dpm == null) {
                return;
            }
            startLockTask();
        } catch (Throwable ignored) {
        }
    }
}
