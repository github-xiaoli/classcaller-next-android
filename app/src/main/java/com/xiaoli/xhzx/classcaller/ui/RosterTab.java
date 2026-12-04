package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 名条管理：增删、搜索、CSV 导入、清空。 */
public class RosterTab {

    private static final int REQ_CSV = 3001;

    private final Activity a;
    private final View root;
    private final ListView list;
    private final Ui.Rows rows;
    private final TextView count;
    private final EditText search;

    private final List<String[]> all = new ArrayList<String[]>();

    public RosterTab(Activity a) {
        this.a = a;
        root = LayoutInflater.from(a).inflate(R.layout.tab_roster, null, false);
        list = (ListView) root.findViewById(R.id.roster_list);
        count = (TextView) root.findViewById(R.id.roster_count);
        search = (EditText) root.findViewById(R.id.roster_search);
        rows = new Ui.Rows(a);
        list.setAdapter(rows);

        final EditText newNumber = (EditText) root.findViewById(R.id.roster_new_number);
        final EditText newName = (EditText) root.findViewById(R.id.roster_new_name);

        ((Button) root.findViewById(R.id.roster_add)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String n = newNumber.getText() == null ? "" : newNumber.getText().toString().trim();
                String m = newName.getText() == null ? "" : newName.getText().toString().trim();
                if (n.length() == 0 || m.length() == 0) {
                    Ui.toast(a, "学号和姓名都要填");
                    return;
                }
                JSONObject p = new JSONObject();
                try {
                    p.put("number", n);
                    p.put("name", m);
                } catch (Exception ignored) {
                }
                ApiTask.run(a, "roster.add", p, new ApiTask.Ok() {
                    @Override
                    public void on(JSONObject data) {
                        newNumber.setText("");
                        newName.setText("");
                        Ui.toast(a, "已保存");
                        refresh();
                    }
                });
            }
        });

        ((Button) root.findViewById(R.id.roster_clear)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Ui.confirm(a, "清空名条", "确定清空全部名条吗？（叫号记录不受影响）", new Runnable() {
                    @Override
                    public void run() {
                        ApiTask.fire(a, "roster.clear", null, "名条已清空");
                        refresh();
                    }
                });
            }
        });

        ((Button) root.findViewById(R.id.roster_import)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickCsv();
            }
        });

        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                String[] r = rows.get(position);
                if (r == null) {
                    return false;
                }
                final String number = r[0];
                Ui.confirm(a, "删除名条", "删除 " + number + " " + (r.length > 1 ? r[1] : "") + "？",
                        new Runnable() {
                            @Override
                            public void run() {
                                JSONObject p = new JSONObject();
                                try {
                                    p.put("number", number);
                                } catch (Exception ignored) {
                                }
                                ApiTask.fire(a, "roster.delete", p, "已删除");
                                refresh();
                            }
                        });
                return true;
            }
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int af) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });
    }

    public View view() {
        return root;
    }

    // ---------------------------------------------------------------- 数据
    public void refresh() {
        ApiTask.run(a, "roster.list", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                all.clear();
                JSONArray arr = data.optJSONArray("roster");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) {
                            all.add(new String[]{o.optString("number"), o.optString("name")});
                        }
                    }
                }
                count.setText("共 " + all.size() + " 人（长按可删除）");
                applyFilter();
            }
        });
    }

    private void applyFilter() {
        String kw = search.getText() == null ? "" : search.getText().toString().trim().toLowerCase();
        List<String[]> show = new ArrayList<String[]>();
        for (String[] r : all) {
            if (kw.length() == 0
                    || (r[0] != null && r[0].toLowerCase().contains(kw))
                    || (r[1] != null && r[1].toLowerCase().contains(kw))) {
                show.add(new String[]{r[0] + " 号", r[1]});
            }
        }
        rows.set(show);
    }

    // ------------------------------------------------------------- CSV 导入
    private void pickCsv() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            a.startActivityForResult(Intent.createChooser(i, "选择 CSV 文件"), REQ_CSV);
        } catch (Exception e) {
            Ui.toast(a, "打不开文件选择器：" + e.getMessage());
        }
    }

    /** 由 MainActivity 转发。 */
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_CSV || resultCode != Activity.RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        String text;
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
            text = new String(raw, "UTF-8");
            if (text.indexOf('\ufffd') >= 0) {
                // 大概率是 Excel 导出的 GBK
                text = new String(raw, "GBK");
            }
        } catch (Exception e) {
            Ui.toast(a, "读取文件失败：" + e.getMessage());
            return;
        }
        previewAndImport(text);
    }

    private void previewAndImport(final String text) {
        JSONObject p = new JSONObject();
        try {
            p.put("text", text);
            p.put("has_header", true);
        } catch (Exception ignored) {
        }
        ApiTask.run(a, "roster.preview", p, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                showPicker(text, data);
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                Ui.toast(a, "解析失败：" + message);
            }
        });
    }

    private void showPicker(final String text, JSONObject preview) {
        JSONArray cols = preview.optJSONArray("columns");
        List<String> names = new ArrayList<String>();
        if (cols != null) {
            for (int i = 0; i < cols.length(); i++) {
                names.add(cols.optString(i));
            }
        }
        if (names.isEmpty()) {
            names.add("第1列");
            names.add("第2列");
        }
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 18), Ui.dp(a, 8), Ui.dp(a, 18), 0);

        TextView t1 = new TextView(a);
        t1.setText("共读到 " + preview.optInt("total_rows") + " 行，选一下哪列是学号 / 姓名：");
        t1.setTextSize(13);
        box.addView(t1);

        final Spinner spNum = new Spinner(a);
        spNum.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, names));
        final Spinner spName = new Spinner(a);
        spName.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, names));
        if (names.size() > 1) {
            spName.setSelection(1);
        }
        TextView l1 = new TextView(a);
        l1.setText("学号列");
        l1.setTextSize(12);
        TextView l2 = new TextView(a);
        l2.setText("姓名列");
        l2.setTextSize(12);
        box.addView(l1);
        box.addView(spNum);
        box.addView(l2);
        box.addView(spName);

        final Spinner spMode = new Spinner(a);
        List<String> modes = new ArrayList<String>();
        modes.add("追加到现有名条");
        modes.add("覆盖（先清空）");
        spMode.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, modes));
        TextView l3 = new TextView(a);
        l3.setText("导入方式");
        l3.setTextSize(12);
        box.addView(l3);
        box.addView(spMode);

        new AlertDialog.Builder(a)
                .setTitle("导入名条")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("导入", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        JSONObject p = new JSONObject();
                        try {
                            p.put("text", text);
                            p.put("has_header", true);
                            p.put("number_col", spNum.getSelectedItemPosition());
                            p.put("name_col", spName.getSelectedItemPosition());
                            p.put("mode", spMode.getSelectedItemPosition() == 1 ? "replace" : "append");
                        } catch (Exception ignored) {
                        }
                        ApiTask.run(a, "roster.import", p, new ApiTask.Ok() {
                            @Override
                            public void on(JSONObject data) {
                                Ui.toast(a, "导入成功：" + data.optInt("imported")
                                        + " 条，现在共 " + data.optInt("count") + " 人");
                                refresh();
                            }
                        }, new ApiTask.Err() {
                            @Override
                            public void on(String code, String message) {
                                Ui.toast(a, "导入失败：" + message);
                            }
                        });
                    }
                })
                .show();
    }
}
