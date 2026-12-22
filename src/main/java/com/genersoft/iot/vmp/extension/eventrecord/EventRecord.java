package com.genersoft.iot.vmp.extension.eventrecord;

import lombok.Getter;
import lombok.Setter;

/** 仅用于持久化，节点、文件路径和所有者不向客户端返回。时间统一为 Unix 毫秒。 */
@Getter
@Setter
public class EventRecord {
    enum State {
        /** 已落库，尚未确认 ZLM 是否受理。 */
        SUBMITTING,
        /** 已受理，等待后录结束。 */
        RECORDING,
        /** 提交结果未知或文件尚未就绪。 */
        VERIFYING,
        /** 文件结构、总时长均通过核验。 */
        COMPLETED,
        /** 文件可读，但总时长不足。 */
        PARTIAL,
        /** 窗口失效、明确拒绝或核验超时。 */
        FAILED
    }

    private String recordId;
    private int ownerId;
    private String eventId;
    private String eventType;
    private int channelId;
    private long eventMs;
    private int preSeconds;
    private int postSeconds;
    private String nodeId;
    private String filePath;
    private long createdMs;
    /** 下一次允许核验的时间，终态为 0。 */
    private long checkMs;
    private State status;
    private String reason;
    private Long durationMs;
    private Long fileBytes;

    long endMs() {
        return eventMs + postSeconds * 1000L;
    }

    boolean playable() {
        return status == State.COMPLETED || status == State.PARTIAL;
    }
}
