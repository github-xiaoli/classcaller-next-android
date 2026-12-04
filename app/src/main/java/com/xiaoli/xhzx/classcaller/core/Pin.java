package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Random;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * PIN 认证（与原项目 v3 同一套安全模型）：
 *
 * <ul>
 *   <li>6 位随机数字，只保存 PBKDF2 哈希；明文留在本机 auth.json，供老师在手机屏幕上查看；</li>
 *   <li>连错 5 次 → 锁 5 分钟；解锁后再错 5 次 → 关闭一切外部访问（局域网 + P2P），
 *       必须在本机点「重新开启外部访问」才恢复；</li>
 *   <li>只要有一次认证成功，就清空错误次数。</li>
 * </ul>
 */
public final class Pin {

    private static final String TAG = "Pin";
    private static final String FILE = "auth.json";

    public static final int PIN_LEN = 6;
    private static final int ITER = 120000;
    private static final int MAX_FAILS = 5;
    private static final int MAX_STRIKES = 2;
    private static final long LOCK_SECONDS = 5 * 60;

    private final File file;
    private final Object lock = new Object();
    private JSONObject data = new JSONObject();

    private int fails;
    private int strikes;
    private long lockUntil;

    private static Pin instance;

    public static synchronized Pin get(Context ctx) {
        if (instance == null) {
            instance = new Pin(ctx.getApplicationContext());
        }
        return instance;
    }

    public static Pin get() {
        return instance;
    }

    private Pin(Context ctx) {
        file = new File(ctx.getFilesDir(), FILE);
        load();
        ensure();
    }

    // ------------------------------------------------------------------ IO
    private void load() {
        synchronized (lock) {
            try {
                if (file.exists()) {
                    FileInputStream in = new FileInputStream(file);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    in.close();
                    data = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                }
            } catch (Exception e) {
                Log.w(TAG, "auth.json 读不出来，重建", e);
                data = new JSONObject();
            }
            try {
                if (data.optString("secret").length() == 0) {
                    data.put("secret", hex(randomBytes(32)));
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void save() {
        synchronized (lock) {
            FileOutputStream out = null;
            try {
                File tmp = new File(file.getParentFile(), FILE + ".tmp");
                out = new FileOutputStream(tmp);
                out.write(data.toString(2).getBytes("UTF-8"));
                out.flush();
                out.close();
                out = null;
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(file);
            } catch (Exception e) {
                Log.w(TAG, "auth.json 保存失败", e);
            } finally {
                if (out != null) {
                    try {
                        out.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ PIN
    /** 还没设过 PIN 就生成一个。 */
    public String ensure() {
        synchronized (lock) {
            String hashed = data.optString("pin_hash");
            if (hashed != null && hashed.length() > 0) {
                return data.optString("plain");
            }
            return regenerate();
        }
    }

    public String regenerate() {
        synchronized (lock) {
            StringBuilder sb = new StringBuilder();
            Random r = new SecureRandom();
            for (int i = 0; i < PIN_LEN; i++) {
                sb.append((char) ('0' + r.nextInt(10)));
            }
            return setLocked(sb.toString());
        }
    }

    /** 设置新 PIN；不合法会抛 IllegalArgumentException。 */
    public String setPin(String pin) {
        String digits = keepDigits(pin);
        if (digits.length() != PIN_LEN) {
            throw new IllegalArgumentException("PIN 必须是 " + PIN_LEN + " 位数字");
        }
        boolean same = true;
        for (int i = 1; i < digits.length(); i++) {
            if (digits.charAt(i) != digits.charAt(0)) {
                same = false;
                break;
            }
        }
        if (same) {
            throw new IllegalArgumentException("PIN 不能是同一个数字重复");
        }
        synchronized (lock) {
            return setLocked(digits);
        }
    }

    private String setLocked(String pin) {
        try {
            byte[] salt = randomBytes(16);
            data.put("salt", hex(salt));
            data.put("pin_hash", hash(pin, salt));
            data.put("plain", pin);
            data.put("updated", Store.now());
            save();
        } catch (Exception e) {
            Log.w(TAG, "PIN 写入失败", e);
        }
        fails = 0;
        strikes = 0;
        lockUntil = 0;
        return pin;
    }

    public String plain() {
        synchronized (lock) {
            return data.optString("plain");
        }
    }

    public String updated() {
        synchronized (lock) {
            return data.optString("updated");
        }
    }

    // ------------------------------------------------------------ 状态 / 校验
    public long lockedFor() {
        long left = (lockUntil - System.currentTimeMillis()) / 1000L;
        return left > 0 ? left : 0;
    }

    public boolean blocked() {
        synchronized (lock) {
            return data.optBoolean("external_blocked", false);
        }
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("locked", lockedFor());
            o.put("fails", fails);
            o.put("fails_left", Math.max(0, MAX_FAILS - fails));
            o.put("strikes", strikes);
            o.put("blocked", blocked());
            o.put("blocked_at", data.optString("blocked_at"));
            o.put("max_fails", MAX_FAILS);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** 本机手动重新开启外部访问，并换一个新 PIN（防旧 PIN 泄露）。 */
    public JSONObject unblock(boolean rotate) {
        synchronized (lock) {
            try {
                data.put("external_blocked", false);
                data.remove("blocked_at");
                save();
            } catch (Exception ignored) {
            }
            fails = 0;
            strikes = 0;
            lockUntil = 0;
            String newPin = "";
            if (rotate) {
                newPin = regenerate();
            }
            JSONObject st = status();
            try {
                st.put("new_pin", newPin);
            } catch (Exception ignored) {
            }
            return st;
        }
    }

    /**
     * 校验 PIN。
     *
     * @return 长为 2 的数组：{Boolean 是否通过, String 失败原因}
     */
    public Object[] verify(String pin) {
        synchronized (lock) {
            if (blocked()) {
                return new Object[]{Boolean.FALSE, "外部访问已关闭，请在教室电脑本机上重新开启"};
            }
            long left = lockedFor();
            if (left > 0) {
                return new Object[]{Boolean.FALSE,
                        String.format(java.util.Locale.CHINA, "输错次数太多，请 %d 分 %02d 秒后再试",
                                left / 60, left % 60)};
            }
            String saltHex = data.optString("salt");
            String want = data.optString("pin_hash");
            boolean ok = false;
            try {
                byte[] salt = unhex(saltHex);
                String got = hash(keepDigits(pin), salt);
                ok = want != null && want.length() > 0 && MessageDigest.isEqual(
                        got.getBytes("UTF-8"), want.getBytes("UTF-8"));
            } catch (Exception ignored) {
            }
            if (ok) {
                fails = 0;
                strikes = 0;
                return new Object[]{Boolean.TRUE, ""};
            }
            fails++;
            if (fails < MAX_FAILS) {
                return new Object[]{Boolean.FALSE,
                        "PIN 码不对，还可以试 " + (MAX_FAILS - fails) + " 次"};
            }
            fails = 0;
            strikes++;
            if (strikes >= MAX_STRIKES) {
                try {
                    data.put("external_blocked", true);
                    data.put("blocked_at", Store.now());
                    save();
                } catch (Exception ignored) {
                }
                return new Object[]{Boolean.FALSE,
                        "错误过多，已关闭一切外部访问，请到教室电脑本机重新开启"};
            }
            lockUntil = System.currentTimeMillis() + LOCK_SECONDS * 1000L;
            return new Object[]{Boolean.FALSE, "输错 " + MAX_FAILS + " 次，已锁定 5 分钟"};
        }
    }

    // ---------------------------------------------------------------- utils
    public static String keepDigits(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String hash(String pin, byte[] salt) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
        byte[] out = f.generateSecret(new PBEKeySpec(pin.toCharArray(), salt, ITER, 256))
                .getEncoded();
        return hex(out);
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format(java.util.Locale.US, "%02x", x & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        if (s == null) {
            return new byte[0];
        }
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
