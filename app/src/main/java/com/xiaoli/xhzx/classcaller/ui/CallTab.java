package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 叫号页：小键盘 / 备注 / 叫号 / 文本消息 / 叫号记录。 */
public class CallTab {

    private final Activity a;
    private final View root;

    private final TextView banner;
    private final TextView display;
    private final TextView selNumber;
    private final TextView selName;
    private final EditText note;
    private final EditText msgText;
    private final TextView total;
    private final ListView callList;
    private final Ui.Rows callRows;

    private final StringBuilder digits = new StringBuilder();
    private final List<String[]> roster = new ArrayList<String[]>();

    public CallTab(Activity a) {
        this.a = a;
        root = LayoutInflater.from(a).inflate(R.layout.tab_call, null, false);
        banner = (TextView) root.findViewById(R.id.call_banner);
        display = (TextView) root.findViewById(R.id.call_display);
        selNumber = (TextView) root.findViewById(R.id.call_sel_number);
        selName = (TextView) root.findViewById(R.id.call_sel_name);
        note = (EditText) root.findViewById(R.id.call_note);
        msgText = (EditText) root.findViewById(R.id.msg_text);
        total = (TextView) root.findViewById(R.id.call_total);
        callList = (ListView) root.findViewById(R.id.call_list);
        callRows = new Ui.Rows(a);
        callList.setAdapter(callRows);

        buildNumpad();

        ((Button) root.findViewById(R.id.call_go)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doCall(false);
            }
        });
        ((Button) root.findViewById(R.id.msg_send)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendMessage();
            }
        });
        ((Button) root.findViewById(R.id.call_clear)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Ui.confirm(a, "清空叫号记录", "确定清空全部叫号记录吗？", new Runnable() {
                    @Override
                    public void run() {
                        ApiTask.run(a, "calls.clear", null, new ApiTask.Ok() {
                            @Override
                            public void on(JSONObject data) {
                                Ui.toast(a, "叫号记录已清空");
                                refresh();
                            }
                        });
                    }
                });
            }
        });
    }

    public View view() {
        return root;
    }

    // -------------------------------------------------------------- 小键盘
    private void buildNumpad() {
        GridLayout g = (GridLayout) root.findViewById(R.id.numpad);
        String[] keys = new String[]{"1", "2", "3", "4", "5", "6", "7", "8", "9",
                "C", "0", "⌫"};
        for (String k : keys) {
            Button b = new Button(a);
            b.setText(k);
            b.setTextSize(20);
            b.setGravity(Gravity.CENTER);
            b.setBackgroundResource(R.drawable.bg_btn_ghost);
            b.setTextColor(Color.parseColor("#1B2233"));
            b.setPadding(0, 0, 0, 0);
            b.setMinHeight(0);
            b.setMinWidth(0);
            b.setStateListAnimator(null);
            if ("C".equals(k) || "⌫".equals(k)) {
                b.setTextColor(Color.parseColor("#6B7688"));
            }
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.height = Ui.dp(a, 54);
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.setMargins(Ui.dp(a, 3), Ui.dp(a, 3), Ui.dp(a, 3), Ui.dp(a, 3));
            b.setLayoutParams(lp);
            final String key = k;
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    press(key);
                }
            });
            g.addView(b);
        }
        // 键盘输入也能用（外接键盘/扫码枪）
        root.post(new Runnable() {
            @Override
            public void run() {
                root.setFocusableInTouchMode(true);
            }
        });
    }

    private void press(String key) {
        if ("C".equals(key)) {
            digits.setLength(0);
        } else if ("⌫".equals(key)) {
            if (digits.length() > 0) {
                digits.setLength(digits.length() - 1);
            }
        } else if (digits.length() < 12) {
            digits.append(key);
        }
        updateSelected();
    }

    private void updateSelected() {
        String num = digits.toString();
        display.setText(num);
        selNumber.setText(num.length() == 0 ? "—" : num);
        String name = "";
        for (String[] r : roster) {
            if (r[0] != null && r[0].equals(num)) {
                name = r[1] == null ? "" : r[1];
                break;
            }
        }
        if (num.length() == 0) {
            selName.setText("—");
        } else if (name.length() == 0) {
            selName.setText("（名条里没有这个学号，可在备注里写姓名）");
        } else {
            selName.setText(name);
        }
    }

    private void resetDraft() {
        digits.setLength(0);
        display.setText("");
        selNumber.setText("—");
        selName.setText("—");
        note.setText("");
    }

    // ---------------------------------------------------------------- 叫号
    private void doCall(final boolean force) {
        final String number = digits.toString().trim();
        if (number.length() == 0) {
            Ui.toast(a, "请输入或选择学号");
            return;
        }
        JSONObject p = new JSONObject();
        try {
            p.put("number", number);
            p.put("note", note.getText() == null ? "" : note.getText().toString().trim());
            p.put("force", force);
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "call", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject d) {
                String phrase = d.optString("phrase");
                banner.setText(phrase);
                Ui.toast(a, "已叫号：" + d.optString("name"));
                resetDraft();
                loadCalls();
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                if ("duplicate".equals(code) && !force) {
                    Ui.confirm(a, "重复叫号提醒", message + "\n\n点「确定」继续叫号。", new Runnable() {
                        @Override
                        public void run() {
                            doCall(true);
                        }
                    });
                } else {
                    Ui.toast(a, message);
                }
            }
        });
    }

    private void sendMessage() {
        final String text = msgText.getText() == null ? "" : msgText.getText().toString().trim();
        if (text.length() == 0) {
            Ui.toast(a, "请输入消息内容");
            return;
        }
        msgText.setText("");
        JSONObject p = new JSONObject();
        try {
            p.put("text", text);
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "message.send", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                Ui.toast(a, "消息已发送，本机将语音读出");
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                msgText.setText(text);
                Ui.toast(a, "发送失败：" + message);
            }
        });
    }

    // ---------------------------------------------------------------- 刷新
    public void refresh() {
        ApiTask.run(a, "roster.list", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                roster.clear();
                JSONArray arr = data.optJSONArray("roster");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) {
                            roster.add(new String[]{o.optString("number"), o.optString("name")});
                        }
                    }
                }
                updateSelected();
            }
        });
        loadCalls();
    }

    private void loadCalls() {
        JSONObject p = new JSONObject();
        try {
            p.put("limit", 200);
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "calls.list", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                total.setText(String.valueOf(data.optInt("total")));
                List<String[]> rows = new ArrayList<String[]>();
                JSONArray arr = data.optJSONArray("calls");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) {
                            continue;
                        }
                        String ts = o.optString("ts");
                        String time = ts.length() > 16 ? ts.substring(11, 16) : ts;
                        StringBuilder tail = new StringBuilder();
                        String[] parts = new String[]{o.optString("name"), o.optString("note"),
                                o.optString("teacher")};
                        for (String s : parts) {
                            if (s != null && s.length() > 0) {
                                if (tail.length() > 0) {
                                    tail.append(" · ");
                                }
                                tail.append(s);
                            }
                        }
                        rows.add(new String[]{time + "   " + o.optString("number") + " 号",
                                tail.toString()});
                    }
                }
                callRows.set(rows);
                if (rows.isEmpty()) {
                    total.setText("0");
                }
            }
        });
        ApiTask.run(a, "status", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                String teacher = data.optString("teacher");
                if (teacher != null && teacher.length() > 0) {
                    root.setTag(teacher);
                }
            }
        });
    }

    public View viewForFocus() {
        return root;
    }
}
