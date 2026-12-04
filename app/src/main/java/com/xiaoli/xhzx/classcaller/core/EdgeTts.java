package com.xiaoli.xhzx.classcaller.core;

import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * 在线自然语音（微软 edge-tts 同款接口），断网或失败时由 {@link Speaker} 自动退回系统 TTS。
 *
 * <p>协议：连 wss://speech.platform.bing.com/.../edge/v1，先发 speech.config，
 * 再发 SSML，然后把二进制帧里的音频拼起来，收到 {@code Path:turn.end} 就算完。
 * 鉴权靠 Sec-MS-GEC（sha256(时间片 + 固定客户端令牌)）。
 *
 * <p>合成结果按「发音人|语速|文本」缓存，重复叫同一个学生不必重新联网。
 */
public final class EdgeTts {

    private static final String TAG = "EdgeTts";
    private static final String TRUSTED_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
    private static final String WSS =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1";
    private static final String GEC_VERSION = "1-130.0.2849.68";
    private static final long WIN_EPOCH = 11644473600L;
    /** Windows 文件时间的 5 分钟 = 3000000000（100ns 单位）。 */
    private static final long FIVE_MIN = 3000000000L;

    private EdgeTts() {
    }

    public static String secMsGec() {
        long ticks = (System.currentTimeMillis() / 1000L + WIN_EPOCH) * 10000000L;
        ticks -= ticks % FIVE_MIN;
        return sha256Upper(ticks + TRUSTED_TOKEN);
    }

    /**
     * 合成一段语音。
     *
     * @param text  要念的文字
     * @param voice 例如 zh-CN-XiaoxiaoNeural
     * @param rate  语速百分比（-50~50）
     * @return 生成好的 mp3 文件；失败返回 null
     */
    public static File synth(android.content.Context ctx, String text, String voice, int rate) {
        String v = (voice == null || voice.length() == 0 || voice.startsWith("sys:"))
                ? "zh-CN-XiaoxiaoNeural" : voice;
        if (v.startsWith("edge:")) {
            v = v.substring(5);
        }
        // 下面要放进匿名内部类，必须是 final（v 上面被改写过，不能直接用）
        final String voiceName = v;
        File cacheDir = new File(ctx.getCacheDir(), "tts");
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            return null;
        }
        String key = sha1(v + "|" + rate + "|" + text);
        final File out = new File(cacheDir, key + ".mp3");
        if (out.exists() && out.length() > 512) {
            return out;
        }

        String connId = UUID.randomUUID().toString().replace("-", "");
        String url = WSS + "?TrustedClientToken=" + TRUSTED_TOKEN
                + "&Sec-MS-GEC=" + secMsGec()
                + "&Sec-MS-GEC-Version=" + GEC_VERSION
                + "&ConnectionId=" + connId;

        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        final AtomicReference<byte[]> audio = new AtomicReference<byte[]>(null);
        final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();

        OkHttpClient client = Tls.client(ctx).newBuilder()
                .readTimeout(25, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .build();

        WebSocket ws = client.newWebSocket(new Request.Builder().url(url)
                .addHeader("User-Agent", "Mozilla/5.0")
                .build(), new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                super.onOpen(webSocket, response);
                try {
                    String ts = timestamp();
                    webSocket.send("X-Timestamp:" + ts + "\r\n"
                            + "Content-Type:application/json; charset=utf-8\r\n"
                            + "Path:speech.config\r\n\r\n"
                            + "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":"
                            + "{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},"
                            + "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}");
                    String ssml = "<speak version='1' xmlns='http://www.w3.org/2001/10/synthesis'"
                            + " xml:lang='zh-CN'><voice name='" + voiceName + "'><prosody pitch='+0Hz' rate='"
                            + (rate >= 0 ? "+" : "") + rate + "%' volume='+0%'>"
                            + escapeXml(text) + "</prosody></voice></speak>";
                    webSocket.send("X-RequestId:" + connId + "\r\n"
                            + "Content-Type:application/ssml+xml\r\n"
                            + "X-Timestamp:" + ts + "Z\r\n"
                            + "Path:ssml\r\n\r\n" + ssml);
                } catch (Exception e) {
                    Log.w(TAG, "发送 SSML 失败", e);
                    done.countDown();
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                super.onMessage(webSocket, text);
                if (text.contains("Path:turn.end")) {
                    audio.set(buf.toByteArray());
                    ok.set(true);
                    try {
                        webSocket.close(1000, "done");
                    } catch (Exception ignored) {
                    }
                    done.countDown();
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, okio.ByteString bytes) {
                super.onMessage(webSocket, bytes);
                try {
                    byte[] data = bytes.toByteArray();
                    if (data.length < 2) {
                        return;
                    }
                    int headerLen = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
                    int start = 2 + headerLen;
                    if (start < data.length) {
                        synchronized (buf) {
                            buf.write(data, start, data.length - start);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                super.onFailure(webSocket, t, response);
                Log.w(TAG, "edge-tts 失败：" + t);
                done.countDown();
            }
        });

        try {
            done.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        try {
            ws.cancel();
        } catch (Exception ignored) {
        }

        byte[] mp3 = audio.get();
        if (!ok.get() || mp3 == null || mp3.length < 512) {
            return null;
        }
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(out);
            fos.write(mp3);
            fos.flush();
            return out;
        } catch (Exception e) {
            Log.w(TAG, "写入缓存失败", e);
            return null;
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String timestamp() {
        SimpleDateFormat f = new SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String escapeXml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static String sha256Upper(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format(Locale.US, "%02X", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    /** 在线发音人列表（与桌面版一致）。 */
    public static JSONObject[] voices() {
        return new JSONObject[]{
                v("zh-CN-XiaoxiaoNeural", "晓晓（女，亲和）"),
                v("zh-CN-YunxiNeural", "云希（男，清亮）"),
                v("zh-CN-YunjianNeural", "云健（男，浑厚）"),
                v("zh-CN-XiaoyiNeural", "晓伊（女，活泼）"),
                v("zh-CN-YunyangNeural", "云扬（男，播音）"),
                v("zh-CN-liaoning-XiaobeiNeural", "晓北（女，东北）"),
        };
    }

    private static JSONObject v(String id, String name) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", "edge:" + id);
            o.put("name", name + " · 在线");
        } catch (Exception ignored) {
        }
        return o;
    }
}
