package com.xiaoli.xhzx.classcaller.core;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把若干段 MP4 拼成一个可直接播放的文件（事故录像用）。
 *
 * <p>要点：
 * <ul>
 *   <li>输出轨只在**第一段**创建一次；后续段按 mime 类型映射到已有输出轨。
 *       以前每段都 {@code addTrack}，muxer 启动后必然失败 → 除第一段外全被跳过，
 *       所以成品只有 5 秒。</li>
 *   <li>每条输出轨维护自己的累加偏移，保证同一轨内时间戳单调递增。</li>
 *   <li>{@code writeSampleData} 前必须显式 {@code position(0)/limit(size)}，否则报错且产物没有 moov。</li>
 * </ul>
 */
final class Mux {

    private static final String TAG = "CcMux";

    private Mux() {
    }

    /** 裁剪窗口（毫秒）。0 表示不裁，按整段合并。 */
    private static long CUT_FROM = 0;
    private static long CUT_TO = 0;

    /**
     * 按时间裁剪：把 segs 里 [fromMs, toMs] 这段重新封装成一个 mp4。
     * 起点会对齐到该处最近的关键帧（关键帧间隔 1 秒，所以误差 ≤1 秒）。
     */
    static void cutRange(List<Rec.Seg> segs, File out, long fromMs, long toMs) throws Exception {
        long start = firstKeyAtOrAfter(segs, fromMs);
        Log.i(TAG, "cutRange 请求 [" + fromMs + "," + toMs + "] 关键帧对齐后=" + start
                + " 期望时长=" + ((toMs - start) / 1000) + "s 段数=" + segs.size());
        CUT_FROM = start;
        CUT_TO = toMs;
        try {
            merge(segs, out);
        } finally {
            CUT_FROM = 0;
            CUT_TO = 0;
        }
    }

    /** 找到 >= fromMs 的第一个视频关键帧的绝对时间（不找就返回 fromMs）。 */
    private static long firstKeyAtOrAfter(List<Rec.Seg> segs, long fromMs) {
        try {
            for (Rec.Seg s : segs) {
                if (s == null || s.file == null || !s.file.exists()) {
                    continue;
                }
                if (s.startMs + 120_000L < fromMs) {
                    continue;
                }
                MediaExtractor ex = new MediaExtractor();
                try {
                    ex.setDataSource(s.file.getAbsolutePath());
                    int vt = -1;
                    for (int i = 0; i < ex.getTrackCount(); i++) {
                        String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                        if (m != null && m.startsWith("video/")) {
                            vt = i;
                            break;
                        }
                    }
                    if (vt < 0) {
                        continue;
                    }
                    ex.selectTrack(vt);
                    while (true) {
                        long pts = ex.getSampleTime();
                        if (pts < 0) {
                            break;
                        }
                        long abs = s.startMs + pts / 1000L;
                        if (abs >= fromMs
                                && (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            return abs;
                        }
                        if (!ex.advance()) {
                            break;
                        }
                    }
                } finally {
                    try {
                        ex.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fromMs;
    }

    static void merge(List<Rec.Seg> segs, File out) throws Exception {
        if (segs == null || segs.isEmpty()) {
            throw new IllegalArgumentException("没有可合并的分段");
        }
        if (out.exists() && !out.delete()) {
            Log.w(TAG, "旧文件删不掉：" + out);
        }

        MediaMuxer muxer = null;
        boolean started = false;
        ByteBuffer buf = ByteBuffer.allocate(1 << 20);

        // mime → 输出轨号；以及每条输出轨已累计的时长偏移（µs）
        Map<String, Integer> outTrackByMime = new LinkedHashMap<String, Integer>();
        Map<Integer, Long> trackOffset = new LinkedHashMap<Integer, Long>();
        Map<Integer, Long> trackLastPts = new LinkedHashMap<Integer, Long>();

        int segDone = 0;
        int skipped = 0;
        boolean smallWarned = false;

        // 先按"最新的一段"确定基准格式：录课/改清晰度会让同一次录制里出现不同分辨率，
        // 用第一段当基准会把后面（也就是真正想要的那部分）全跳过。
        List<Rec.Seg> ordered = new ArrayList<Rec.Seg>(segs);
        java.util.Collections.sort(ordered, new java.util.Comparator<Rec.Seg>() {
            @Override
            public int compare(Rec.Seg a, Rec.Seg b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        for (int i = ordered.size() - 1; i >= 0 && FORMATS.isEmpty(); i--) {
            Rec.Seg sg = ordered.get(i);
            MediaExtractor probe = new MediaExtractor();
            try {
                probe.setDataSource(sg.file.getAbsolutePath());
                for (int k = 0; k < probe.getTrackCount(); k++) {
                    MediaFormat pf = probe.getTrackFormat(k);
                    String pm = pf.getString(MediaFormat.KEY_MIME);
                    if (pm != null && (pm.startsWith("video/") || pm.startsWith("audio/"))) {
                        FORMATS.put(pm, pf);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    probe.release();
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            for (Rec.Seg seg : ordered) {
                if (seg == null || seg.file == null || !seg.file.exists() || seg.file.length() == 0) {
                    continue;
                }
                MediaExtractor ex = new MediaExtractor();
                try {
                    ex.setDataSource(seg.file.getAbsolutePath());
                } catch (Throwable e) {
                    ex.release();
                    continue;
                }

                // 源轨 → 输出轨
                Map<Integer, Integer> map = new LinkedHashMap<Integer, Integer>();
                Map<Integer, Long> segStartPts = new LinkedHashMap<Integer, Long>();
                boolean segBad = false;
                try {
                    for (int i = 0; i < ex.getTrackCount(); i++) {
                        MediaFormat f;
                        String mime;
                        try {
                            f = ex.getTrackFormat(i);
                            mime = f.getString(MediaFormat.KEY_MIME);
                        } catch (Throwable e) {
                            continue;
                        }
                        if (mime == null
                                || (!mime.startsWith("video/") && !mime.startsWith("audio/"))) {
                            continue;
                        }
                        Integer outTrack = outTrackByMime.get(mime);
                        if (started) {
                            // 分辨率/编码参数变了的分段直接跳过：
                            // 拼进去会因为 SPS/PPS 不一致导致整段花屏、解码器报 non-existing PPS
                            MediaFormat outFmt = muxerFormat(outTrackByMime, mime);
                            if (!sameFormat(outFmt, f)) {
                                // 只要有一条轨对不上就整段丢掉：
                                // 只写一半会造成"音频比视频长几十秒"，播放时画面早早卡住
                                segBad = true;
                                break;
                            }
                        }
                        if (!started) {
                            // 第一段：创建输出轨
                            if (muxer == null) {
                                muxer = new MediaMuxer(out.getAbsolutePath(),
                                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                            }
                            try {
                                outTrack = muxer.addTrack(f);
                            } catch (Throwable e) {
                                continue;
                            }
                            if (outTrack < 0) {
                                continue;
                            }
                            outTrackByMime.put(mime, outTrack);
                            if (!FORMATS.containsKey(mime)) {
                                FORMATS.put(mime, f);
                            }
                            trackOffset.put(outTrack, 0L);
                        }
                        if (outTrack == null) {
                            continue;   // 这种轨在第一段里没有，直接忽略
                        }
                        map.put(i, outTrack);
                        if (!trackOffset.containsKey(outTrack)) {
                            trackOffset.put(outTrack, 0L);
                        }
                        // 记录该轨在本段的起始时间，用于算偏移
                        ex.selectTrack(i);
                        long firstPts = ex.getSampleTime();
                        segStartPts.put(i, firstPts < 0 ? 0L : firstPts);
                    }

                    if (segBad || map.isEmpty()) {
                        skipped++;
                        continue;
                    }
                    if (!started) {
                        if (muxer == null) {
                            continue;
                        }
                        muxer.start();
                        started = true;
                    }

                    // 关键：每条源轨单独用一个 MediaExtractor 读。
                    // 同一个 extractor 里"读完 A 轨再切 B 轨"会把游标搞乱，
                    // 结果视频轨里被塞进音频大小的样本 → ffprobe 报 missing picture。
                    java.util.List<Object[]> items = new java.util.ArrayList<Object[]>();
                    for (Map.Entry<Integer, Integer> e : map.entrySet()) {
                        int srcTrack = e.getKey();
                        int outTrack = e.getValue();
                        MediaExtractor one = new MediaExtractor();
                        try {
                            one.setDataSource(seg.file.getAbsolutePath());
                            one.selectTrack(srcTrack);
                            ByteBuffer sb = ByteBuffer.allocate(2 * 1024 * 1024);
                            while (true) {
                                sb.clear();
                                int size = one.readSampleData(sb, 0);
                                if (size < 0) {
                                    break;
                                }
                                long pts = one.getSampleTime();
                                if (pts < 0) {
                                    break;
                                }
                                if (CUT_TO > 0) {
                                    long absMs = seg.startMs + pts / 1000L;
                                    if (absMs < CUT_FROM) {
                                        one.advance();
                                        continue;
                                    }
                                    if (absMs > CUT_TO) {
                                        break;
                                    }
                                    pts = (absMs - CUT_FROM) * 1000L;
                                }
                                byte[] copy = new byte[size];
                                sb.position(0);
                                sb.limit(size);
                                sb.get(copy);
                                int flags = (one.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                                items.add(new Object[]{pts, outTrack, copy, flags});
                                one.advance();
                            }
                        } finally {
                            try {
                                one.release();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    java.util.Collections.sort(items, new java.util.Comparator<Object[]>() {
                        @Override
                        public int compare(Object[] a, Object[] b) {
                            return Long.compare((Long) a[0], (Long) b[0]);
                        }
                    });

                    MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                    for (Object[] it : items) {
                        long pts = (Long) it[0];
                        int outTrack = (Integer) it[1];
                        byte[] data = (byte[]) it[2];
                        int flags = (Integer) it[3];
                        long last = trackLastPts.containsKey(outTrack) ? trackLastPts.get(outTrack) : -1L;
                        long outPts;
                        if (CUT_TO > 0) {
                            // 裁剪模式下 pts 已经是"相对裁剪起点"的全局时间轴，
                            // 不能再叠加每段偏移（否则每段都往后挪，成品比设定时长长的多）
                            outPts = pts;
                        } else {
                            long base = trackOffset.get(outTrack);
                            outPts = base + pts;
                        }
                        if (outPts <= last) {
                            outPts = last + 1;
                        }
                        bi.offset = 0;
                        bi.size = data.length;
                        bi.presentationTimeUs = outPts;
                        bi.flags = flags;
                        try {
                            muxer.writeSampleData(outTrack, ByteBuffer.wrap(data), bi);
                            trackLastPts.put(outTrack, outPts);
                        } catch (Throwable we) {
                            if (!smallWarned) {
                                Log.w(TAG, "写入失败 track=" + outTrack + " size=" + data.length
                                        + " pts=" + outPts, we);
                                smallWarned = true;
                            }
                        }
                    }
                    if (CUT_TO == 0) {
                        for (Integer ot : map.values()) {
                            long last = trackLastPts.containsKey(ot) ? trackLastPts.get(ot) : 0L;
                            trackOffset.put(ot, last + 1);
                        }
                    }
                    segDone++;
                } finally {
                    try {
                        ex.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } finally {
            if (muxer != null) {
                if (started) {
                    try {
                        muxer.stop();
                    } catch (Throwable e) {
                        // 不吞异常：没有 moov 就是播不了，必须让人看见
                        Log.w(TAG, "muxer.stop() 失败：" + e.getMessage());
                        throw e;
                    }
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
            }
        }
        if (segDone == 0) {
            throw new IllegalStateException("所有分段都读不出样本");
        }
        long before = out.length();
        boolean fast = faststart(out);
        Log.i(TAG, "合并完成：段=" + segDone + " faststart=" + fast
                + " " + before + "B → " + out.length() + "B " + out.getName());
    }


    /**
     * 把 moov 从文件末尾搬到前面（faststart）。
     *
     * <p>{@link MediaMuxer} 总是把 moov 写在最后，浏览器必须先拿到整个文件才知道时长，
     * 6 分钟的事故录像（100MB+）在网页里就永远转圈。这里重排成 ftyp + moov + mdat，
     * 并按位移修正 stco/co64 里的绝对偏移，浏览器一连上就能拿到元数据、支持拖动。
     *
     * @return 是否成功；失败时原文件保持不变
     */
    /** 输出轨已有的格式（按 mime 找）。 */
    private static MediaFormat muxerFormat(Map<String, Integer> byMime, String mime) {
        return FORMATS.get(mime);
    }

    /** 两段格式是否一致（分辨率/编码配置相同才可直接拼接）。 */
    private static boolean sameFormat(MediaFormat out, MediaFormat seg) {
        if (out == null || seg == null) {
            return true;
        }
        // 注意：KEY_MIME 是字符串，不能进 getInteger 比较（否则每次都比失败 → 除第一段外全被跳过）
        String m1 = out.getString(MediaFormat.KEY_MIME);
        String m2 = seg.getString(MediaFormat.KEY_MIME);
        if (m1 != null && m2 != null && !m1.equals(m2)) {
            return false;
        }
        for (String key : new String[]{MediaFormat.KEY_WIDTH,
                MediaFormat.KEY_HEIGHT, MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT}) {
            if (!out.containsKey(key) || !seg.containsKey(key)) {
                continue;
            }
            try {
                if (out.getInteger(key) != seg.getInteger(key)) {
                    return false;
                }
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    /** mime → 首段格式，供拼接前比对。 */
    private static final Map<String, MediaFormat> FORMATS = new LinkedHashMap<String, MediaFormat>();

    static boolean faststart(File f) {
        File tmp = new File(f.getAbsolutePath() + ".faststart");
        java.io.RandomAccessFile in = null;
        java.io.RandomAccessFile out = null;
        try {
            in = new java.io.RandomAccessFile(f, "r");
            long total = in.length();
            // 1) 扫顶层 box
            long off = 0;
            long moovStart = -1, moovEnd = -1;
            ArrayList<long[]> mdats = new ArrayList<long[]>();
            long ftypStart = -1, ftypEnd = -1;
            while (off + 8 <= total) {
                in.seek(off);
                int s32 = in.readInt();
                byte[] tb = new byte[4];
                in.readFully(tb);
                String type = new String(tb, "ISO-8859-1");
                long size = s32 & 0xFFFFFFFFL;
                long hdr = 8;
                if (size == 1) {
                    size = in.readLong();
                    hdr = 16;
                } else if (size == 0) {
                    size = total - off;      // 一直到文件尾
                }
                if (size < hdr || off + size > total) {
                    return false;
                }
                if ("ftyp".equals(type)) {
                    ftypStart = off;
                    ftypEnd = off + size;
                } else if ("moov".equals(type)) {
                    moovStart = off;
                    moovEnd = off + size;
                } else if ("mdat".equals(type)) {
                    mdats.add(new long[]{off, off + size});
                }
                off += size;
            }
            if (moovStart < 0 || moovEnd <= moovStart || mdats.isEmpty()) {
                return false;
            }
            // 已经在前面就不用动
            if (moovStart < mdats.get(0)[0]) {
                return true;
            }

            // 2) 读 moov 到内存并修正 stco/co64
            int moovLen = (int) (moovEnd - moovStart);
            byte[] moov = new byte[moovLen];
            in.seek(moovStart);
            in.readFully(moov);

            long oldFirstMdat = mdats.get(0)[0];
            long ftypLen = ftypStart >= 0 ? (ftypEnd - ftypStart) : 0;
            long newFirstMdat = ftypLen + moovLen;          // 新布局里 mdat 的起点
            long delta = newFirstMdat - oldFirstMdat;

            fixChunkOffsets(moov, delta);

            // 3) 写新文件：ftyp + moov + 各 mdat
            out = new java.io.RandomAccessFile(tmp, "rw");
            byte[] buf = new byte[256 * 1024];
            if (ftypLen > 0) {
                in.seek(ftypStart);
                long left = ftypLen;
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) {
                        break;
                    }
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
            out.write(moov);
            for (long[] m : mdats) {
                in.seek(m[0]);
                long left = m[1] - m[0];
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) {
                        break;
                    }
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
            out.close();
            out = null;
            in.close();
            in = null;

            // 4) 替换
            if (!tmp.renameTo(f)) {
                // 某些文件系统不允许覆盖重命名，退一步：删了再改名
                if (!f.delete() || !tmp.renameTo(f)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "faststart 失败：" + e.getMessage(), e);
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
            if (tmp.exists() && f.exists() && tmp.length() > 0 && tmp.length() != f.length()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    /** 递归找出 moov 里所有 stco / co64，按 delta 修正块偏移。 */
    private static void fixChunkOffsets(byte[] b, long delta) {
        walkFix(b, 0, b.length, delta);
    }

    private static void walkFix(byte[] b, int start, int end, long delta) {
        int i = start;
        while (i + 8 <= end) {
            long size = ((long) (b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16)
                    | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
            String type = new String(b, i + 4, 4, java.nio.charset.Charset.forName("ISO-8859-1"));
            int hdr = 8;
            if (size == 1) {
                if (i + 16 > end) {
                    return;
                }
                size = 0;
                for (int k = 0; k < 8; k++) {
                    size = (size << 8) | (b[i + 8 + k] & 0xFF);
                }
                hdr = 16;
            }
            if (size < hdr || i + size > end) {
                return;
            }
            int cs = i + hdr;
            int ce = (int) (i + size);
            if ("stco".equals(type)) {
                int n = readInt(b, cs + 4);
                for (int k = 0; k < n; k++) {
                    int p = cs + 8 + k * 4;
                    if (p + 4 > ce) {
                        break;
                    }
                    long v = readInt(b, p) & 0xFFFFFFFFL;
                    writeInt(b, p, (int) (v + delta));
                }
            } else if ("co64".equals(type)) {
                int n = readInt(b, cs + 4);
                for (int k = 0; k < n; k++) {
                    int p = cs + 8 + k * 8;
                    if (p + 8 > ce) {
                        break;
                    }
                    long v = 0;
                    for (int q = 0; q < 8; q++) {
                        v = (v << 8) | (b[p + q] & 0xFF);
                    }
                    v += delta;
                    for (int q = 7; q >= 0; q--) {
                        b[p + q] = (byte) (v & 0xFF);
                        v >>= 8;
                    }
                }
            } else if ("moov".equals(type) || "trak".equals(type) || "mdia".equals(type)
                    || "minf".equals(type) || "stbl".equals(type) || "edts".equals(type)
                    || "udta".equals(type)) {
                walkFix(b, cs, ce, delta);
            }
            i += size;
        }
    }

    private static int readInt(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static void writeInt(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }
}
