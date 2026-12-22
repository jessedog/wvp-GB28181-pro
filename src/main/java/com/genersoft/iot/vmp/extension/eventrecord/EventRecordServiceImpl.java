package com.genersoft.iot.vmp.extension.eventrecord;

import com.genersoft.iot.vmp.conf.exception.ControllerException;
import com.genersoft.iot.vmp.media.bean.MediaServer;
import com.genersoft.iot.vmp.vmanager.bean.ErrorCode;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.genersoft.iot.vmp.extension.eventrecord.EventRecord.State.*;

/**
 * 先持久化事件，再向原媒体节点下发一次录制任务。提交和远程调用之间不持有数据库事务，
 * 进程中断时核验器可根据已保存的文件路径恢复检查。
 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "event-record.enabled", havingValue = "true")
public class EventRecordServiceImpl implements IEventRecordService {
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_.:-]{0,95}");
    private static final Pattern TYPE = Pattern.compile("[A-Za-z0-9_-]{1,48}");
    private final EventRecordMapper mapper;
    private final LiveSourceResolver sources;
    private final ZlmEventClient zlm;
    private final EventRecordProperties properties;

    @Override
    public Content create(int owner, Request req) {
        if (req == null || req.channelId() == null || req.channelId() <= 0
                || req.eventId() == null || !ID.matcher(req.eventId()).matches()
                || req.eventType() == null || !TYPE.matcher(req.eventType()).matches()
                || req.eventTime() == null) {
            throw new ControllerException(ErrorCode.ERROR400);
        }

        EventRecord row = new EventRecord();
        row.setOwnerId(owner);
        row.setChannelId(req.channelId());
        row.setEventId(req.eventId());
        row.setEventType(req.eventType());
        try {
            row.setEventMs(req.eventTime().toEpochMilli());
        } catch (ArithmeticException e) {
            throw new ControllerException(ErrorCode.ERROR400);
        }
        row.setPreSeconds(req.preSeconds() == null ? properties.getPreSeconds() : req.preSeconds());
        row.setPostSeconds(req.postSeconds() == null ? properties.getPostSeconds() : req.postSeconds());
        if (row.getPreSeconds() < 0 || row.getPreSeconds() > 120
                || row.getPostSeconds() < 1 || row.getPostSeconds() > 120) {
            throw new ControllerException(400, "前录范围 0 到 120 秒，后录范围 1 到 120 秒");
        }
        // 重投（包括过期事件）先查原任务，不能触发第二次文件写入。
        EventRecord existing = mapper.byEvent(owner, req.channelId(), req.eventId());
        if (existing != null) {
            return replay(existing, row.getEventMs(), req);
        }
        checkWindow(row, System.currentTimeMillis());
        LiveSourceResolver.Source live = sources.resolve(row.getChannelId());
        MediaServer node = live.node();
        String root = node.getRecordPath();
        if (root == null || !root.startsWith("/") || root.contains("..") || root.length() > 900) {
            log.warn("[事件录像] 媒体节点录像目录无效, channelId={}, nodeId={}", row.getChannelId(), node.getId());
            throw new ControllerException(400, "媒体节点需配置绝对录像目录");
        }
        row.setNodeId(node.getId());
        row.setRecordId(UUID.randomUUID().toString());
        row.setFilePath(root.replaceAll("/+$", "") + "/wvp-events/" + row.getRecordId() + ".mp4");
        row.setCreatedMs(System.currentTimeMillis());
        row.setCheckMs(row.endMs() + properties.getVerifyDelayMs());
        row.setStatus(SUBMITTING);
        try {
            mapper.insert(row);
        } catch (DuplicateKeyException race) {
            existing = mapper.byEvent(owner, req.channelId(), req.eventId());
            if (existing == null) {
                log.error("[事件录像] 唯一键冲突后未查到任务, channelId={}, eventId={}", row.getChannelId(), row.getEventId());
                throw new ControllerException(ErrorCode.ERROR500);
            }
            return replay(existing, row.getEventMs(), req);
        }

        log.info("[事件录像] 创建任务, recordId={}, eventId={}, channelId={}, nodeId={}, preSeconds={}, postSeconds={}",
                row.getRecordId(), row.getEventId(), row.getChannelId(), row.getNodeId(),
                row.getPreSeconds(), row.getPostSeconds());
        submit(row, live);
        return get(owner, row.getRecordId());
    }

    private void submit(EventRecord row, LiveSourceResolver.Source live) {
        // ZLM 的时间窗口相对于收到请求时刻。不要把推理耗时算进事件后录。
        long now = System.currentTimeMillis();
        long forward = row.endMs() - now;
        if (forward <= 0) {
            if (mapper.move(row, FAILED, "WINDOW_EXPIRED", null, null, 0) == 1) {
                log.warn("[事件录像] 提交前后录窗口已结束, recordId={}, reason=WINDOW_EXPIRED", row.getRecordId());
            }
            return;
        }
        long back = Math.max(0, row.getPreSeconds() * 1000L + now - row.getEventMs());
        boolean accepted;
        try {
            accepted = zlm.submit(live, row.getFilePath(), back, forward);
        } catch (IOException | RuntimeException e) {
            // 超时可能发生在 ZLM 已经接受请求之后，只验文件，不重发写请求。
            if (mapper.move(row, VERIFYING, "SUBMISSION_UNKNOWN", null, null, row.getCheckMs()) == 1) {
                log.warn("[事件录像] 提交结果未知，等待文件核验, recordId={}, nodeId={}, error={}",
                        row.getRecordId(), row.getNodeId(), e.getClass().getSimpleName());
            }
            return;
        }
        if (accepted) {
            if (mapper.move(row, RECORDING, null, null, null, row.getCheckMs()) == 1) {
                log.info("[事件录像] ZLM 已受理, recordId={}, backMs={}, forwardMs={}, checkMs={}",
                        row.getRecordId(), back, forward, row.getCheckMs());
            }
        } else if (mapper.move(row, FAILED, "ZLM_REJECTED", null, null, 0) == 1) {
            log.error("[事件录像] 下发失败, recordId={}, nodeId={}, reason=ZLM_REJECTED", row.getRecordId(), row.getNodeId());
        }
    }

    private void checkWindow(EventRecord row, long now) {
        if (row.getEventMs() > now || row.getEventMs() <= now - row.getPostSeconds() * 1000L) {
            log.warn("[事件录像] 事件时间超出窗口, channelId={}, eventMs={}, nowMs={}, postSeconds={}",
                    row.getChannelId(), row.getEventMs(), now, row.getPostSeconds());
            throw new ControllerException(400, "事件时间在未来或后录窗口已结束，请在候选事件产生时提交");
        }
    }

    /** 请求省略时长时复用首次创建的窗口，即使重启后默认值已经改变。 */
    private Content replay(EventRecord old, long eventMs, Request req) {
        if (old.getEventMs() != eventMs || !old.getEventType().equals(req.eventType())
                || (req.preSeconds() != null && old.getPreSeconds() != req.preSeconds())
                || (req.postSeconds() != null && old.getPostSeconds() != req.postSeconds())) {
            throw new ControllerException(409, "同一事件已使用不同的时间或参数");
        }
        log.debug("[事件录像] 重复请求复用任务, recordId={}, status={}", old.getRecordId(), old.getStatus());
        return Content.of(old);
    }

    private EventRecord require(int owner, String id) {
        EventRecord row = mapper.get(owner, id);
        if (row == null) {
            throw new ControllerException(ErrorCode.ERROR404);
        }
        return row;
    }

    @Override
    public Content get(int owner, String id) {
        return Content.of(require(owner, id));
    }

    @Override
    public List<Content> list(int owner, Integer channel, String event, int page, int count) {
        if (page < 1 || count < 1 || count > 100 || (channel != null && channel < 1)
                || (event != null && !ID.matcher(event).matches())) {
            throw new ControllerException(ErrorCode.ERROR400);
        }
        return mapper.list(owner, channel, event, count, (page - 1L) * count).stream().map(Content::of).toList();
    }

    @Override
    public void play(int owner, String id, String range, HttpServletResponse out) {
        EventRecord row = require(owner, id);
        if (!row.playable()) {
            throw new ControllerException(409, "片段尚未就绪");
        }
        MediaServer node = sources.node(row.getNodeId());
        try {
            zlm.play(node, row, range, out);
        } catch (IOException | RuntimeException e) {
            log.warn("[事件录像] 文件读取中断, recordId={}, nodeId={}, error={}",
                    row.getRecordId(), row.getNodeId(), e.getClass().getSimpleName());
            if (!out.isCommitted()) {
                out.resetBuffer();
                out.setStatus(502);
                out.setContentLength(0);
            }
        }
    }
}
