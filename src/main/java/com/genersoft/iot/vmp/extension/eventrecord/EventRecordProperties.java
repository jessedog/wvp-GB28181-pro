package com.genersoft.iot.vmp.extension.eventrecord;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import java.util.Set;

/**
 * 事件录像独立配置。窗口以事件时间为基准，文件核验以预计录制结束时间为基准。
 * GOP 缓存由媒体节点管理，调整前录秒数不会改变节点的缓存容量。
 */
@Slf4j
@Getter
@Setter
@Component
@Order(0)
@ConfigurationProperties(prefix = "event-record")
@ConditionalOnProperty(name = "event-record.enabled", havingValue = "true")
public class EventRecordProperties {

    /** 允许调用事件录像接口的 WVP 用户主键。 */
    private Set<Integer> userIds = Set.of();

    /** 调用方省略前、后录时长时采用的默认值，单位为秒。 */
    private int preSeconds = 10;
    private int postSeconds = 20;

    /** 给 ZLM 写入 MP4 索引预留的时间，单位为毫秒。 */
    private int verifyDelayMs = 1500;

    /** 文件还不可读时的最小重试间隔，单位为毫秒。 */
    private int verifyRetryMs = 3000;

    /** 从预计录制结束到停止重试的时间，单位为毫秒。 */
    private int verifyTimeoutMs = 90000;

    /** 允许因帧间隔产生的时长误差，单位为毫秒。 */
    private int durationToleranceMs = 250;

    @PostConstruct
    void init() {
        Assert.isTrue(userIds != null && !userIds.isEmpty() && userIds.stream().allMatch(id -> id != null && id > 0),
                "event-record.user-ids 需指定有效的 WVP 用户主键");
        Assert.isTrue(preSeconds >= 0 && preSeconds <= 120, "event-record.pre-seconds 范围为 0 到 120");
        Assert.isTrue(postSeconds >= 1 && postSeconds <= 120, "event-record.post-seconds 范围为 1 到 120");
        Assert.isTrue(verifyDelayMs >= 0 && verifyRetryMs > 0 && verifyTimeoutMs > verifyDelayMs,
                "event-record 核验延迟不能为负，重试间隔必须为正，超时时间须大于首次核验延迟");
        Assert.isTrue(durationToleranceMs >= 0 && durationToleranceMs < 1000,
                "event-record.duration-tolerance-ms 范围为 0 到 999");
        log.info("[事件录像] 已启用, userCount={}, preSeconds={}, postSeconds={}, verifyTimeoutMs={}",
                userIds.size(), preSeconds, postSeconds, verifyTimeoutMs);
    }
}
