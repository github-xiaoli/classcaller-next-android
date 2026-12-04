package com.xiaoli.xhzx.classcaller.core;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 本地存储：名条 / 叫号记录 / 消息 / 事件日志。
 *
 * <p>表结构与 v3 的 SQLite schema 对齐（roster/calls/messages/events），
 * 字段名也保持一致，浏览器端拿到的 JSON 形状不用变。
 */
public final class Store extends SQLiteOpenHelper {

    private static final String DB_NAME = "app.db";
    private static final int DB_VERSION = 1;

    private static Store instance;

    public static synchronized Store get(Context ctx) {
        if (instance == null) {
            instance = new Store(ctx.getApplicationContext());
        }
        return instance;
    }

    public static Store get() {
        return instance;
    }

    private Store(Context ctx) {
        super(ctx, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS roster ("
                + "number TEXT PRIMARY KEY, name TEXT NOT NULL, created TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS calls ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, number TEXT NOT NULL, name TEXT NOT NULL,"
                + "note TEXT DEFAULT '', teacher TEXT DEFAULT '', phrase TEXT DEFAULT '', ts TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS messages ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL,"
                + "teacher TEXT DEFAULT '', ts TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL,"
                + "detail TEXT DEFAULT '', ts TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_calls_ts ON calls(ts)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_ts ON events(ts)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // 目前只有 v1，升级时按需补 ALTER TABLE
    }

    public static String now() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
    }

    // ------------------------------------------------------------- roster
    public JSONArray rosterList() {
        JSONArray arr = new JSONArray();
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT number, name FROM roster ORDER BY CAST(number AS INTEGER), number", null);
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("number", c.getString(0));
                o.put("name", c.getString(1));
                arr.put(o);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return arr;
    }

    public void rosterUpsert(String number, String name) {
        ContentValues v = new ContentValues();
        v.put("number", number.trim());
        v.put("name", name.trim());
        v.put("created", now());
        getWritableDatabase().insertWithOnConflict("roster", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void rosterDelete(String number) {
        getWritableDatabase().delete("roster", "number=?", new String[]{number.trim()});
    }

    public void rosterClear() {
        getWritableDatabase().delete("roster", null, null);
    }

    /** 批量写入（CSV 导入）。返回实际写入条数。 */
    public int rosterBulk(List<String[]> pairs, boolean replace) {
        int n = 0;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (replace) {
                db.delete("roster", null, null);
            }
            for (String[] p : pairs) {
                if (p == null || p.length < 2) {
                    continue;
                }
                String number = p[0] == null ? "" : p[0].trim();
                String name = p[1] == null ? "" : p[1].trim();
                if (number.length() == 0 || name.length() == 0) {
                    continue;
                }
                ContentValues v = new ContentValues();
                v.put("number", number);
                v.put("name", name);
                v.put("created", now());
                db.insertWithOnConflict("roster", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                n++;
            }
            db.setTransactionSuccessful();
        } catch (Exception ignored) {
        } finally {
            db.endTransaction();
        }
        return n;
    }

    public int rosterCount() {
        return intQuery("SELECT COUNT(*) FROM roster");
    }

    /** 按学号找姓名，没有就返回 null。 */
    public String rosterFind(String number) {
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT name FROM roster WHERE number=? LIMIT 1", new String[]{number.trim()});
            if (c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return null;
    }

    // -------------------------------------------------------------- calls
    public JSONObject callAdd(String number, String name, String note, String teacher, String phrase) {
        String ts = now();
        ContentValues v = new ContentValues();
        v.put("number", number);
        v.put("name", name);
        v.put("note", note);
        v.put("teacher", teacher);
        v.put("phrase", phrase);
        v.put("ts", ts);
        long id = getWritableDatabase().insert("calls", null, v);
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("number", number);
            o.put("name", name);
            o.put("note", note);
            o.put("teacher", teacher);
            o.put("phrase", phrase);
            o.put("ts", ts);
        } catch (Exception ignored) {
        }
        return o;
    }

    public JSONArray callList(int limit) {
        JSONArray arr = new JSONArray();
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT id, number, name, note, teacher, ts FROM calls ORDER BY id DESC LIMIT ?",
                    new String[]{String.valueOf(limit)});
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("number", c.getString(1));
                o.put("name", c.getString(2));
                o.put("note", c.getString(3));
                o.put("teacher", c.getString(4));
                o.put("ts", c.getString(5));
                arr.put(o);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return arr;
    }

    public int callCount() {
        return intQuery("SELECT COUNT(*) FROM calls");
    }

    public int callCountToday() {
        String today = now().substring(0, 10);
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT COUNT(*) FROM calls WHERE ts LIKE ?", new String[]{today + "%"});
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return 0;
    }

    public void callClear() {
        getWritableDatabase().delete("calls", null, null);
    }

    /** 同一老师最近 minutes 分钟内是否叫过同一学号；返回 ts，没有则 null。 */
    public String callRecentDuplicate(String number, String teacher, int minutes) {
        if (minutes <= 0) {
            return null;
        }
        long since = System.currentTimeMillis() - minutes * 60L * 1000L;
        String sinceStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date(since));
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT ts FROM calls WHERE number=? AND teacher=? AND ts>=? ORDER BY id DESC LIMIT 1",
                    new String[]{number.trim(), teacher == null ? "" : teacher, sinceStr});
            if (c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return null;
    }

    // ----------------------------------------------------------- messages
    public void messageAdd(String text, String teacher) {
        ContentValues v = new ContentValues();
        v.put("text", text);
        v.put("teacher", teacher == null ? "" : teacher);
        v.put("ts", now());
        getWritableDatabase().insert("messages", null, v);
    }

    /** 最近一条文本消息（手机端主界面显示用）。 */
    public JSONObject lastMessage() {
        android.database.Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT id, text, teacher, ts FROM messages ORDER BY id DESC LIMIT 1", null);
            if (c.moveToFirst()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("text", c.getString(1));
                o.put("teacher", c.getString(2));
                o.put("ts", c.getString(3));
                return o;
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return null;
    }

    // ------------------------------------------------------------- events
    public void log(String kind, String detail) {
        try {
            ContentValues v = new ContentValues();
            v.put("kind", kind);
            String d = detail == null ? "" : detail;
            v.put("detail", d.length() > 500 ? d.substring(0, 500) : d);
            v.put("ts", now());
            getWritableDatabase().insert("events", null, v);
        } catch (Exception ignored) {
        }
    }

    public JSONArray logList(int limit) {
        JSONArray arr = new JSONArray();
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT id, kind, detail, ts FROM events ORDER BY id DESC LIMIT ?",
                    new String[]{String.valueOf(limit)});
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("kind", c.getString(1));
                o.put("detail", c.getString(2));
                o.put("ts", c.getString(3));
                arr.put(o);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return arr;
    }

    public void logClear() {
        getWritableDatabase().delete("events", null, null);
    }

    // -------------------------------------------------------------- utils
    private int intQuery(String sql) {
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(sql, null);
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception ignored) {
        } finally {
            close(c);
        }
        return 0;
    }

    private static void close(Cursor c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 便于别处把 JSONArray 当列表用。 */
    public static List<JSONObject> toList(JSONArray arr) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) {
                out.add(o);
            }
        }
        return out;
    }
}
