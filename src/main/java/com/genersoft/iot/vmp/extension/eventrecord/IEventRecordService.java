package com.genersoft.iot.vmp.extension.eventrecord;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletResponse;

import java.time.Instant;
import java.util.List;

public interface IEventRecordService {
    @Schema(description = "手动截取默认窗口")
    record WindowDefaults(
            @Schema(description = "默认前录秒数") int preSeconds,
            @Schema(description = "默认后录秒数") int postSeconds) {
    }

    @Schema(description = "一次事件的一个通道。eventTime 使用带时区的 ISO 8601 时间")
    record Request(
            @Schema(description = "WVP 通道数据库主键") Integer channelId,
            @Schema(description = "业务事件唯一标识，同一用户和通道内用于去重") String eventId,
            @Schema(description = "业务事件类型", example = "AI_ALARM") String eventType,
            @Schema(description = "事件发生时间，包含时区") Instant eventTime,
            @Schema(description = "前录秒数，省略时使用服务端配置", minimum = "0", maximum = "120") Integer preSeconds,
            @Schema(description = "后录秒数，省略时使用服务端配置", minimum = "1", maximum = "120") Integer postSeconds) {
    }

    @Schema(description = "事件片段。只在 COMPLETED、PARTIAL 状态提供鉴权播放路径")
    record Content(
            @Schema(description = "录像任务 ID") String recordId,
            @Schema(description = "WVP 通道数据库主键") int channelId,
            @Schema(description = "业务事件唯一标识") String eventId,
            @Schema(description = "业务事件类型") String eventType,
            @Schema(description = "事件发生时间戳，单位为毫秒") long eventTimeMs,
            @Schema(description = "请求前录秒数") int preSeconds,
            @Schema(description = "请求后录秒数") int postSeconds,
            @Schema(description = "录像任务状态", implementation = EventRecord.State.class) String status,
            @Schema(description = "等待、片段不足或失败的原因码") String reason,
            @Schema(description = "核验得到的实际时长，单位为毫秒") Long durationMs,
            @Schema(description = "核验得到的文件字节数") Long fileBytes,
            @Schema(description = "当前用户可访问的相对播放路径") String playUrl) {

        static Content of(EventRecord row) {
            return new Content(row.getRecordId(), row.getChannelId(), row.getEventId(), row.getEventType(),
                    row.getEventMs(), row.getPreSeconds(), row.getPostSeconds(), row.getStatus().name(),
                    row.getReason(), row.getDurationMs(), row.getFileBytes(),
                    row.playable() ? "/api/event/record/" + row.getRecordId() + "/play" : null);
        }
    }

    Content create(int owner, Request request);
    Content get(int owner, String id);
    List<Content> list(int owner, Integer channel, String event, int page, int count);
    void play(int owner, String id, String range, HttpServletResponse response);
}
