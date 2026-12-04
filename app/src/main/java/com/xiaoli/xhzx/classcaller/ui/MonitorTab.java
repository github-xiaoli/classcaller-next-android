package com.xiaoli.xhzx.classcaller.ui;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;

import com.xiaoli.xhzx.classcaller.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 监控页：本机预览同一路摄像头画面（浏览器端 /monitor 拿的是同一路 camera.snapshot）。 */
public class MonitorTab {

    private final Activity a;
    private final View root;

    private final Spinner cam;
    private final Spinner quality;
    private final Spinner fps;
    private final CheckBox mic;
    private final CheckBox talk;
    private final ImageView image;
    private final TextView hint;
    private final TextView status;
    private final Button start;
    private final Button stop;

    private final List<Integer> camIndexes = new ArrayList<Integer>();
    private volatile boolean running;
    private boolean loading;

    public MonitorTab(Activity a) {
        this.a = a;
        root = LayoutInflater.from(a).inflate(R.layout.tab_monitor, null, false);
        cam = (Spinner) root.findViewById(R.id.mon_cam);
        quality = (Spinner) root.findViewById(R.id.mon_quality);
        fps = (Spinner) root.findViewById(R.id.mon_fps);
        mic = (CheckBox) root.findViewById(R.id.mon_mic);
        talk = (CheckBox) root.findViewById(R.id.mon_talk);
        image = (ImageView) root.findViewById(R.id.mon_image);
        hint = (TextView) root.findViewById(R.id.mon_hint);
        status = (TextView) root.findViewById(R.id.mon_status);
        start = (Button) root.findViewById(R.id.mon_start);
        stop = (Button) root.findViewById(R.id.mon_stop);

        List<String> qs = new ArrayList<String>();
        qs.add("流畅（省流量）");
        qs.add("标准（推荐）");
        qs.add("高清");
        quality.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, qs));

        List<String> fs = new ArrayList<String>();
        for (String v : new String[]{"5", "8", "10", "15", "20"}) {
            fs.add(v + " fps");
        }
        fps.setAdapter(new ArrayAdapter<String>(a,
                android.R.layout.simple_spinner_dropdown_item, fs));

        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPreview();
            }
        });
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopPreview();
            }
        });

        AdapterView.OnItemSelectedListener save = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!loading) {
                    saveOptions();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
        cam.setOnItemSelectedListener(save);
        quality.setOnItemSelectedListener(save);
        fps.setOnItemSelectedListener(save);
        mic.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveOptions();
            }
        });
        talk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveOptions();
            }
        });
    }

    public View view() {
        return root;
    }

    // ---------------------------------------------------------------- 摄像头列表
    public void refreshCameras() {
        ApiTask.run(a, "cameras.list", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                loading = true;
                List<String> names = new ArrayList<String>();
                camIndexes.clear();
                JSONArray arr = data.optJSONArray("cameras");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) {
                            continue;
                        }
                        camIndexes.add(o.optInt("index", i));
                        names.add(o.optString("name") + "（#" + o.optInt("index") + "）");
                    }
                }
                if (names.isEmpty()) {
                    names.add("没有检测到摄像头");
                }
                cam.setAdapter(new ArrayAdapter<String>(a,
                        android.R.layout.simple_spinner_dropdown_item, names));
                int idx = data.optInt("index", 0);
                for (int i = 0; i < camIndexes.size(); i++) {
                    if (camIndexes.get(i) == idx) {
                        cam.setSelection(i);
                        break;
                    }
                }
                String q = data.optString("quality", "standard");
                quality.setSelection("smooth".equals(q) ? 0 : ("hd".equals(q) ? 2 : 1));
                int f = data.optInt("fps", 10);
                int[] opts = {5, 8, 10, 15, 20};
                for (int i = 0; i < opts.length; i++) {
                    if (opts[i] == f) {
                        fps.setSelection(i);
                        break;
                    }
                }
                mic.setChecked(data.optBoolean("mic", true));
                talk.setChecked(data.optBoolean("talk", true));
                loading = false;
                status.setText("摄像头 " + camIndexes.size() + " 个，点「开始监控」预览");
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                loading = false;
                status.setText("读不到摄像头列表：" + message);
            }
        });
    }

    private String qualityValue() {
        int p = quality.getSelectedItemPosition();
        return p == 0 ? "smooth" : (p == 2 ? "hd" : "standard");
    }

    private int fpsValue() {
        int[] opts = {5, 8, 10, 15, 20};
        int p = fps.getSelectedItemPosition();
        return p >= 0 && p < opts.length ? opts[p] : 10;
    }

    private void saveOptions() {
        JSONObject p = new JSONObject();
        try {
            int i = cam.getSelectedItemPosition();
            if (i >= 0 && i < camIndexes.size()) {
                p.put("index", camIndexes.get(i));
            }
            p.put("quality", qualityValue());
            p.put("fps", fpsValue());
            p.put("mic", mic.isChecked());
            p.put("talk", talk.isChecked());
        } catch (Exception ignored) {
        }
        ApiTask.fire(a, "camera.set", p, null);
    }

    // ---------------------------------------------------------------- 预览
    private void startPreview() {
        if (running) {
            return;
        }
        running = true;
        hint.setVisibility(View.GONE);
        status.setText("正在取帧…");
        loop();
    }

    private void stopPreview() {
        running = false;
        image.setImageBitmap(null);
        hint.setVisibility(View.VISIBLE);
        status.setText("已停止");
    }

    private void loop() {
        if (!running) {
            return;
        }
        ApiTask.run(a, "camera.snapshot", null, new ApiTask.Ok() {
            @Override
            public void on(JSONObject data) {
                try {
                    byte[] raw = Base64.decode(data.optString("data"), Base64.DEFAULT);
                    final Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                    if (bmp != null) {
                        image.setImageBitmap(bmp);
                        status.setText("画面 " + data.optInt("w") + " × " + data.optInt("h")
                                + "，约 " + (raw.length / 1024) + " KB/帧");
                    }
                } catch (Exception ignored) {
                }
                next();
            }
        }, new ApiTask.Err() {
            @Override
            public void on(String code, String message) {
                status.setText("取帧失败：" + message);
                next();
            }
        });
    }

    private void next() {
        if (!running) {
            return;
        }
        int gap = Math.max(200, 1000 / Math.max(1, fpsValue()));
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, gap);
    }

    public void onHidden() {
        if (running) {
            stopPreview();
        }
    }
}
