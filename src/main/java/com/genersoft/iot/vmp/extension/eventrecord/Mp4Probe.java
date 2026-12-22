package com.genersoft.iot.vmp.extension.eventrecord;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** 检查 ZLM 普通 MP4 的 box 边界和 mvhd。跳过 mdat，不下载视频或解析采样表。 */
final class Mp4Probe {
    /** ASCII "mvhd"，对应 Movie Header Box。 */
    private static final int MVHD = 0x6d766864;


    interface Reader {
        Block read(long offset) throws IOException;
    }
    record Block(long total, byte[] data) {}
    record Result(long durationMs, long bytes) {}

    static Result inspect(Reader reader) throws IOException {
        long offset = 0;
        long total = -1;
        long duration = 0;
        boolean media = false;
        // 每次读取都对应一次远程 Range 请求。限制顶层 box 数量，文件大小变化时等待下一轮。
        for (int i = 0; i < 32; i++) {
            Block box = reader.read(offset);
            if (i == 0) {
                total = box.total();
            }
            if (total != box.total() || box.data().length < 8) {
                throw new IOException("mp4 pending");
            }
            ByteBuffer header = ByteBuffer.wrap(box.data());
            long size = Integer.toUnsignedLong(header.getInt());
            String type = new String(box.data(), 4, 4, StandardCharsets.US_ASCII);
            // size 为 1 表示后续 8 字节存放扩展长度。
            int prefix = size == 1 ? 16 : 8;
            if (prefix == 16 && box.data().length >= 16) {
                size = header.getLong(8);
            }
            if (size < prefix || size > total - offset) {
                throw new IOException("incomplete box");
            }
            if (i == 0 && !"ftyp".equals(type)) {
                throw new IOException("missing ftyp");
            }
            if ("mdat".equals(type) && size > prefix) {
                media = true;
            }
            if ("moov".equals(type)) {
                if (size < prefix + 32 || box.data().length < prefix + 32
                        || header.getInt(prefix + 4) != MVHD) {
                    throw new IOException("missing mvhd");
                }
                int version = header.get(prefix + 8);
                if (version != 0 && version != 1) {
                    throw new IOException("invalid mvhd");
                }
                // mvhd 的创建和修改时间在版本 0 各占 4 字节，版本 1 各占 8 字节。
                // 时长单位为时间刻度，需按 timescale 折算为毫秒。
                int scalePos = prefix + (version == 1 ? 28 : 20);
                int end = scalePos + (version == 1 ? 12 : 8);
                if (end > box.data().length || end > size || header.getInt(prefix) < end - prefix) {
                    throw new IOException("short mvhd");
                }
                long scale = Integer.toUnsignedLong(header.getInt(scalePos));
                long ticks = version == 1 ? header.getLong(scalePos + 4)
                        : Integer.toUnsignedLong(header.getInt(scalePos + 4));
                if (scale == 0 || ticks <= 0 || ticks > Long.MAX_VALUE / 1000) {
                    throw new IOException("invalid time");
                }
                duration = ticks * 1000 / scale;
            }
            offset += size;
            if (offset == total) {
                if (media && duration > 0) {
                    return new Result(duration, total);
                }
                break;
            }
        }
        throw new IOException("mp4 not finalized");
    }

    private Mp4Probe() {}
}
