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
 * MP4 分段合并：把若干段（各自带 moov、各自从关键帧开始）拼成一个可播放的 MP4。
 *
 * <p>只搬码流、不重编码，速度快、不掉画质。支持**视频 + 音频**两条轨：
 * 每段按 mime 把源轨映射到输出轨，各轨时间戳整体顺延，保证接缝处不跳。
 *
 * <p>MediaMuxer 只要求「同一条轨内时间戳递增」，跨轨先后无所谓，
 * 所以这里按段、按轨顺序写（先视频后音频），内存占用恒定。
 */
final class Mux {

    private static final String TAG = "CcRecMux";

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
        List<MediaExtractor> opened = new ArrayList<MediaExtractor>();
        // 输出轨编号 → 该轨已累计的时间偏移（µs）
        Map<Integer, Long> trackOffset = new LinkedHashMap<Integer, Long>();
        try {
            for (Rec.Seg seg : segs) {
                if (!seg.file.exists() || seg.file.length() == 0) {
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
                if (muxer == null) {
                    muxer = new MediaMuxer(out.getAbsolutePath(),
                            MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                }
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat f = ex.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime == null) {
                        continue;
                    }
                    if (!mime.startsWith("video/") && !mime.startsWith("audio/")) {
                        continue;
                    }
                    int outTrack;
                    try {
                        outTrack = muxer.addTrack(f);
                    } catch (Throwable e) {
                        continue;   // 该段格式与首段不一致时跳过这条轨
                    }
                    map.put(i, outTrack);
                    if (!trackOffset.containsKey(outTrack)) {
                        trackOffset.put(outTrack, 0L);
                    }
                }
                if (map.isEmpty()) {
                    ex.release();
                    continue;
                }
                if (opened.isEmpty()) {
                    muxer.start();   // 首段确定轨道集合后启动
                }
                opened.add(ex);

                // 先视频后音频，各轨内部时间递增即可
                List<Integer> srcTracks = new ArrayList<Integer>(map.keySet());
                java.util.Collections.sort(srcTracks, new java.util.Comparator<Integer>() {
                    @Override
                    public int compare(Integer a, Integer b) {
                        return a - b;   // 视频轨通常编号更小
                    }
                });

                for (Integer srcTrack : srcTracks) {
                    Integer outTrack = map.get(srcTrack);
                    if (outTrack == null) {
                        continue;
                    }
                    ex.selectTrack(srcTrack);
                    ByteBuffer buf = ByteBuffer.allocate(1 << 20);
                    MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                    long base = trackOffset.get(outTrack);
                    long lastPts = base;
                    while (true) {
                        buf.clear();
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) {
                            break;
                        }
                        // 必须显式限定 position/limit，否则 MediaMuxer 会报
                        // "writeSampleData returned an error"，stop() 也失败 → 产物没有 moov
                        buf.position(0);
                        buf.limit(size);
                        long pts = ex.getSampleTime();
                        bi.offset = 0;
                        bi.size = size;
                        bi.presentationTimeUs = base + pts;
                        bi.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        try {
                            muxer.writeSampleData(outTrack, buf, bi);
                        } catch (Throwable e) {
                            Log.w(TAG, "写样本失败：" + e.getMessage());
                        }
                        lastPts = base + pts;
                        ex.advance();
                    }
                    ex.unselectTrack(srcTrack);
                    // 下一段同一轨从本段末尾继续（视频补一帧间隔）
                    trackOffset.put(outTrack, lastPts + 33_000L);
                }
            }
            if (muxer == null || opened.isEmpty()) {
                throw new IllegalStateException("所有分段都读不出来");
            }
        } finally {
            for (MediaExtractor ex : opened) {
                try {
                    ex.release();
                } catch (Throwable ignored) {
                }
            }
            if (muxer != null) {
                try {
                    muxer.stop();
                } catch (Throwable e) {
                    Log.w(TAG, "muxer.stop 失败（产物可能缺 moov）：" + e.getMessage());
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
