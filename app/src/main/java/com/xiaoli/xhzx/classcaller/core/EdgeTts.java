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
    // 微软 2026 起要求 v2 版本头 + 魔改 SHA-256 的 token，
    // 版本号跟官方 edge-tts 的 CHROMIUM_FULL_VERSION 同步（当前 143.0.3650.75）
    private static final String GEC_VERSION = "2-143.0.3650.75";
    private static final long WIN_EPOCH = 11644473600L;
    /** Windows 文件时间的 5 分钟 = 3000000000（100ns 单位）。 */
    private static final long FIVE_MIN = 3000000000L;

    /** 最近一次合成实际用的通道："edge"=微软晓晓（音质最好）/ "baidu"=百度兜底。 */
    public static volatile String lastEngine = "";

    /**
     * 熔断：edge 连不上时（例如本机网络到微软被重置），
     * 不要每次都傻等超时 —— 否则每叫一次号都"卡一下"。
     * 连续失败 {@link #EDGE_FAIL_LIMIT} 次后，{@link #EDGE_COOLDOWN_MS} 内直接走百度。
     */
    private static final int EDGE_FAIL_LIMIT = 2;
    private static final long EDGE_COOLDOWN_MS = 10 * 60 * 1000L;
    private static volatile int edgeFailCount = 0;
    private static volatile long edgeBlockedUntil = 0L;

    private static boolean edgeAllowed() {
        return System.currentTimeMillis() >= edgeBlockedUntil;
    }

    private static void edgeFailed() {
        int n = ++edgeFailCount;
        if (n >= EDGE_FAIL_LIMIT) {
            edgeBlockedUntil = System.currentTimeMillis() + EDGE_COOLDOWN_MS;
            edgeFailCount = 0;
        }
    }

    private static void edgeSucceeded() {
        edgeFailCount = 0;
        edgeBlockedUntil = 0L;
    }

    private EdgeTts() {
    }

    /**
     * 生成 Sec-MS-GEC（v2 格式："16位hex-64位hex"）。
     *
     * <p>算法从官方 edge-tts 7.4.2 的 drm.py 移植（见 {@link EdgeGec}）：
     * 微软用的是**魔改过的 SHA-256**（初始状态/调度常量/轮常量都和标准不同），
     * 再用 CS64 混一遍，最后拼成 cs64-sha256。以前用标准 SHA-256 算，
     * 所以一直 403。
     */
    /** 随机 32 位十六进制（大写），对应官方 Cookie: muid=… */
    private static String muid() {
        StringBuilder sb = new StringBuilder();
        java.util.Random r = new java.util.Random();
        for (int i = 0; i < 32; i++) {
            sb.append("0123456789ABCDEF".charAt(r.nextInt(16)));
        }
        return sb.toString();
    }

    public static String secMsGec() {
        return EdgeGec.secMsGecV2(System.currentTimeMillis() / 1000L);
    }

    /**
     * 合成一段语音。
     *
     * @param text  要念的文字
     * @param voice 例如 zh-CN-XiaoxiaoNeural
     * @param rate  语速百分比（-50~50）
     * @return 生成好的 mp3 文件；失败返回 null
     */
    /**
     * 合成一段中文语音：**多通道回退**。
     *
     * <ol>
     *   <li>微软 edge-tts（音质最好，但 2026 年起改成 v2 加密 token，接口常变 → 失败很快）；</li>
     *   <li>百度在线语音（`fanyi.baidu.com/gettts`，国内直连、不需要密钥）；</li>
     * </ol>
     * 两条都不行就返回 null，由 {@link Speaker} 退回系统 TTS。
     */
    public static File synth(android.content.Context ctx, String text, String voice, int rate) {
        File f = null;
        if (edgeAllowed()) {
            try {
                f = edge(ctx, text, voice, rate);
            } catch (Throwable e) {
                Log.w(TAG, "edge 通道异常", e);
            }
            if (f != null) {
                edgeSucceeded();
                return f;
            }
            edgeFailed();
        }
        // 熔断期内不再尝试 edge：直接百度，保证叫号立刻出声
        try {
            return baidu(ctx, text, rate);
        } catch (Throwable e) {
            Log.w(TAG, "百度通道异常", e);
            return null;
        }
    }

    private static File edge(android.content.Context ctx, String text, String voice, int rate) {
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
            lastEngine = "edge(cache)";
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

        // 超时压短：edge 不通时要尽快失败，好让百度通道接手（否则叫号会"卡一下"）
        OkHttpClient client = Tls.client(ctx).newBuilder()
                .readTimeout(6, TimeUnit.SECONDS)
                .connectTimeout(5, TimeUnit.SECONDS)
                .build();

        // 这些头是照抄官方 edge-tts 的 WSS_HEADERS：
        // 少了 Origin / Pragma 等，微软会直接 403。
        Request req = new Request.Builder().url(url)
                .addHeader("Pragma", "no-cache")
                .addHeader("Cache-Control", "no-cache")
                .addHeader("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
                .addHeader("Accept-Language", "en-US,en;q=0.9")
                // 官方 edge-tts 必带 Cookie: muid=<32位hex>；
                // 少了它服务端会在升级后断开（表现为 Connection reset）。
                .addHeader("Cookie", "muid=" + muid() + ";")
                .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
                .build();
        WebSocket ws = client.newWebSocket(req, new WebSocketListener() {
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
                            + "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n");
                    // 注意：version 必须是 1.0、外层 xml:lang 用 en-US（官方就是这么写的），
                    // 写成 version='1' / zh-CN 服务端会直接断开连接。
                    String ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis'"
                            + " xml:lang='en-US'><voice name='" + voiceName + "'><prosody pitch='+0Hz' rate='"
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
                // 合成成功后我们会主动 close()，OkHttp 随后还会回调一次 onFailure，
                // 那不是真失败，别把日志刷脏。
                if (!ok.get()) {
                    try {
                        Store.get(ctx).log("tts.edge", "edge 连接失败："
                                + (t == null ? "?" : t.getClass().getSimpleName() + " " + t.getMessage())
                                + (response == null ? "" : " code=" + response.code()));
                    } catch (Throwable ignored) {
                    }
                }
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
            lastEngine = "edge";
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

    // ============================================================== 百度在线语音
    /**
     * 百度在线语音：`GET https://fanyi.baidu.com/gettts?lan=zh&text=…&spd=5&source=web`
     * 直接返回 mp3。国内可直连、不需要密钥，作为 edge 不通时的兜底。
     *
     * @param rate 语速 -50~50，映射到百度 spd 1~5（默认 5 最快）
     */
    private static File baidu(android.content.Context ctx, String text, int rate) {
        File cacheDir = new File(ctx.getCacheDir(), "tts");
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            return null;
        }
        int spd = 3;
        if (rate <= -30) {
            spd = 1;
        } else if (rate < 0) {
            spd = 2;
        } else if (rate < 25) {
            spd = 4;
        } else {
            spd = 5;
        }
        final File out = new File(cacheDir, sha1("baidu|" + spd + "|" + text) + ".mp3");
        if (out.exists() && out.length() > 1024) {
            return out;
        }
        String url = "https://fanyi.baidu.com/gettts?lan=zh&spd=" + spd
                + "&source=web&text=" + urlEncode(text);
        Response resp = null;
        FileOutputStream fos = null;
        try {
            OkHttpClient c = Tls.client(ctx).newBuilder()
                    .readTimeout(30, TimeUnit.SECONDS)
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .build();
            resp = c.newCall(new Request.Builder().url(url)
                    .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                    .build()).execute();
            if (resp.code() != 200 || resp.body() == null) {
                Log.w(TAG, "百度语音 HTTP " + resp.code());
                return null;
            }
            byte[] data = resp.body().bytes();
            if (data.length < 1024) {
                Log.w(TAG, "百度语音返回太小：" + data.length + " 字节");
                return null;
            }
            // 只认 mp3（ID3 或 0xFF 0xEx/0xFx 帧头）
            boolean mp3 = (data[0] == 'I' && data[1] == 'D' && data[2] == '3')
                    || ((data[0] & 0xFF) == 0xFF && ((data[1] & 0xE0) == 0xE0));
            if (!mp3) {
                Log.w(TAG, "百度语音返回的不是 mp3");
                return null;
            }
            fos = new FileOutputStream(out);
            fos.write(data);
            fos.flush();
            lastEngine = "baidu";
            return out;
        } catch (Exception e) {
            Log.w(TAG, "百度语音失败：" + e);
            return null;
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
            if (resp != null) {
                try {
                    resp.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
