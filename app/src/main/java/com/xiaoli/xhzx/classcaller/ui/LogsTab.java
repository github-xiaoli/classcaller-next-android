package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.CrashLog;
import com.xiaoli.xhzx.classcaller.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 运行日志页：本机事件留痕 + 崩溃记录（排障用）。 */
public class LogsTab {

    private final Activity a;
    private final View root;
    private final ListView list;
    private final Ui.Rows rows;
    private final TextView crash;

    public LogsTab(Activity a) {
        this.a = a;
        root = LayoutInflater.from(a).inflate(R.layout.tab_logs, null, false);
        list = (ListView) root.findViewById(R.id.logs_list);
        crash = (TextView) root.findViewById(R.id.logs_crash);
        rows = new Ui.Rows(a);
        list.setAdapter(rows);

        ((Button) root.findViewById(R.id.logs_refresh)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        refresh();
                    }
                });
        ((Button) root.findViewById(R.id.logs_clear)).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Ui.confirm(a, "清空日志", "确定清空运行日志吗？", new Runnable() {
                            @Override
                            public void run() {
                                ApiTask.fire(a, "logs.clear", null, "日志已清空");
                                CrashLog.clear(a);
                                refresh();
                            }
                        });
                    }
                });
    }

    public View view() {
        return root;
    }

    public void refresh() {
        JSONObject p = new JSONObject();
        try {
            p.put("limit", 300);
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "logs.list", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                List<String[]> out = new ArrayList<String[]>();
                JSONArray arr = data.optJSONArray("logs");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) {
                            continue;
                        }
                        String ts = o.optString("ts");
                        String time = ts.length() > 19 ? ts.substring(11, 19) : ts;
                        out.add(new String[]{o.optString("kind") + "  " + time,
                                o.optString("detail")});
                    }
                }
                rows.set(out);
            }
        });
        String c = CrashLog.read(a);
        if (c != null && c.length() > 0) {
            int cut = Math.max(0, c.length() - 800);
            crash.setText("最近一次崩溃记录（末尾）：\n" + c.substring(cut));
        } else {
            crash.setText("");
        }
    }
}
