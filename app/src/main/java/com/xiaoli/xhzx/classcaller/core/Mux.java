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
        Log.i(TAG, "合并完成：段=" + segDone + " → " + out.getName() + " " + out.length() + "B");
    }
}
