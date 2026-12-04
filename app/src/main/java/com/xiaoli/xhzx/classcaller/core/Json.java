package com.xiaoli.xhzx.classcaller.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON 与 Java Map/List 之间的互转（org.json 的 put 对任意对象不友好，统一走这里）。 */
public final class Json {

    private Json() {
    }

    public static JSONObject of(Map<String, ?> map) {
        JSONObject o = new JSONObject();
        if (map == null) {
            return o;
        }
        for (Map.Entry<String, ?> e : map.entrySet()) {
            try {
                o.put(e.getKey(), wrap(e.getValue()));
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    public static Object wrap(Object v) {
        if (v == null) {
            return JSONObject.NULL;
        }
        if (v instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                m.put(String.valueOf(e.getKey()), e.getValue());
            }
            return of(m);
        }
        if (v instanceof List) {
            JSONArray a = new JSONArray();
            for (Object o : (List<?>) v) {
                a.put(wrap(o));
            }
            return a;
        }
        return v;
    }

    public static Map<String, Object> toMap(JSONObject o) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (o == null) {
            return out;
        }
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = o.opt(k);
            if (v instanceof JSONObject) {
                out.put(k, toMap((JSONObject) v));
            } else if (v instanceof JSONArray) {
                out.put(k, toList((JSONArray) v));
            } else if (v == JSONObject.NULL) {
                out.put(k, null);
            } else {
                out.put(k, v);
            }
        }
        return out;
    }

    public static List<Object> toList(JSONArray a) {
        List<Object> out = new ArrayList<Object>();
        if (a == null) {
            return out;
        }
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) {
                out.add(toMap((JSONObject) v));
            } else if (v instanceof JSONArray) {
                out.add(toList((JSONArray) v));
            } else if (v == JSONObject.NULL) {
                out.add(null);
            } else {
                out.add(v);
            }
        }
        return out;
    }

    public static JSONObject parse(String text) {
        try {
            return new JSONObject(text == null ? "" : text);
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
