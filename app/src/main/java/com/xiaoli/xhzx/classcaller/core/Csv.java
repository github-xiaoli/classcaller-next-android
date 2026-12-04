package com.xiaoli.xhzx.classcaller.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 极简 CSV 解析：分隔符自动识别（, ; \\t 空格），支持双引号包裹、BOM 头、CRLF。
 *
 * <p>名条文件基本就是「学号,姓名」两列，用不着完整的 RFC 4180，
 * 但对 Excel 导出（带引号、带分号）要能认。
 */
public final class Csv {

    private Csv() {
    }

    public static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<List<String>>();
        if (text == null) {
            return rows;
        }
        String t = text.replace("\r\n", "\n").replace("\r", "\n");
        if (t.startsWith("\ufeff")) {
            t = t.substring(1);
        }
        char sep = detect(t);
        List<String> row = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < t.length() && t.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cur.append(c);
                }
                continue;
            }
            if (c == '"') {
                quoted = true;
            } else if (c == sep) {
                row.add(clean(cur.toString()));
                cur.setLength(0);
            } else if (c == '\n') {
                row.add(clean(cur.toString()));
                cur.setLength(0);
                if (!empty(row)) {
                    rows.add(row);
                }
                row = new ArrayList<String>();
            } else {
                cur.append(c);
            }
        }
        row.add(clean(cur.toString()));
        if (!empty(row)) {
            rows.add(row);
        }
        return rows;
    }

    private static boolean empty(List<String> row) {
        for (String s : row) {
            if (s != null && s.length() > 0) {
                return false;
            }
        }
        return true;
    }

    private static String clean(String s) {
        String v = s == null ? "" : s.trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1).replace("\"\"", "\"").trim();
        }
        return v;
    }

    private static char detect(String text) {
        String sample = text.length() > 4096 ? text.substring(0, 4096) : text;
        char[] cand = {',', ';', '\t'};
        char best = ',';
        int bestCount = -1;
        for (char c : cand) {
            int n = 0;
            for (int i = 0; i < sample.length(); i++) {
                if (sample.charAt(i) == c) {
                    n++;
                }
            }
            if (n > bestCount) {
                bestCount = n;
                best = c;
            }
        }
        return best;
    }
}
