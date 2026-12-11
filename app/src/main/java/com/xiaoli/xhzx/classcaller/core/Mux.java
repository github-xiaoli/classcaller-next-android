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
        try {
            for (Rec.Seg seg : segs) {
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

                    if (map.isEmpty()) {
                        continue;
                    }
                    if (!started) {
                        if (muxer == null) {
                            continue;
                        }
                        muxer.start();
                        started = true;
                    }

                    MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                    for (Map.Entry<Integer, Integer> e : map.entrySet()) {
                        int srcTrack = e.getKey();
                        int outTrack = e.getValue();
                        ex.selectTrack(srcTrack);
                        long base = trackOffset.get(outTrack);
                        long last = trackLastPts.containsKey(outTrack) ? trackLastPts.get(outTrack) : base;

                        while (true) {
                            buf.clear();
                            int size = ex.readSampleData(buf, 0);
                            if (size < 0) {
                                break;
                            }
                            buf.position(0);
                            buf.limit(size);
                            long pts = ex.getSampleTime();
                            if (pts < 0) {
                                break;
                            }
                            bi.offset = 0;
                            bi.size = size;
                            long outPts = base + pts;
                            if (outPts <= last) {
                                outPts = last + 1;      // 同一轨内必须严格递增
                            }
                            bi.presentationTimeUs = outPts;
                            bi.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                            try {
                                muxer.writeSampleData(outTrack, buf, bi);
                                last = outPts;
                            } catch (Throwable we) {
                                Log.w(TAG, "写入失败 track=" + outTrack + " size=" + size
                                        + " pts=" + outPts, we);
                            }
                            ex.advance();
                        }
                        trackLastPts.put(outTrack, last);
                        // 下一段这条轨接在后面
                        trackOffset.put(outTrack, last + 1);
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
