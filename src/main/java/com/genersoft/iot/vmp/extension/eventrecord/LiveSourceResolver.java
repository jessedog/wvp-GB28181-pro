package com.genersoft.iot.vmp.extension.eventrecord;

import com.genersoft.iot.vmp.common.InviteInfo;
import com.genersoft.iot.vmp.common.InviteSessionType;
import com.genersoft.iot.vmp.common.StreamInfo;
import com.genersoft.iot.vmp.common.enums.ChannelDataType;
import com.genersoft.iot.vmp.conf.exception.ControllerException;
import com.genersoft.iot.vmp.gb28181.bean.CommonGBChannel;
import com.genersoft.iot.vmp.gb28181.dao.CommonGBChannelMapper;
import com.genersoft.iot.vmp.gb28181.service.IInviteStreamService;
import com.genersoft.iot.vmp.media.bean.MediaServer;
import com.genersoft.iot.vmp.media.service.IMediaServerService;
import com.genersoft.iot.vmp.streamProxy.bean.StreamProxy;
import com.genersoft.iot.vmp.streamProxy.service.IStreamProxyService;
import com.genersoft.iot.vmp.vmanager.bean.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Slf4j
@Component
@ConditionalOnProperty(name = "event-record.enabled", havingValue = "true")
@RequiredArgsConstructor
class LiveSourceResolver {
    private final CommonGBChannelMapper channels;
    private final IInviteStreamService invites;
    private final IStreamProxyService proxies;
    private final IMediaServerService nodes;

    record Source(MediaServer node, String app, String stream) {}

    // 只复用算法已经在读的实时流。重新点播无法找回事件前的帧。
    Source resolve(int channelDbId) {
        CommonGBChannel channel = channels.queryById(channelDbId);
        if (channel == null || channel.getDataType() == null) {
            throw new ControllerException(ErrorCode.ERROR404);
        }
        switch (channel.getDataType()) {
            case ChannelDataType.GB28181 -> {
                InviteInfo invite = invites.getInviteInfoByDeviceAndChannel(InviteSessionType.PLAY, channelDbId);
                StreamInfo live = invite == null ? null : invite.getStreamInfo();
                if (live != null && live.getMediaServer() != null) {
                    return source(channelDbId, live.getMediaServer().getId(), live.getApp(), live.getStream());
                }
            }
            case ChannelDataType.STREAM_PROXY -> {
                StreamProxy proxy = channel.getDataDeviceId() == null ? null : proxies.getStreamProxy(channel.getDataDeviceId());
                if (proxy != null) {
                    return source(channelDbId, proxy.getMediaServerId(), proxy.getApp(), proxy.getStream());
                }
            }
            default -> throw new ControllerException(400, "仅支持国标实时流和拉流代理");
        }
        log.warn("[事件录像] 无可复用的实时流, channelId={}, type={}", channelDbId, channel.getDataType());
        throw new ControllerException(409, "通道没有正在使用的实时流");
    }

    private Source source(int channelDbId, String id, String app, String stream) {
        if (!StringUtils.hasText(id) || !StringUtils.hasText(app) || !StringUtils.hasText(stream)) {
            throw new ControllerException(409, "实时流信息不完整");
        }
        MediaServer node = node(id);
        if (!Boolean.TRUE.equals(nodes.isStreamReady(node, app, stream))) {
            log.warn("[事件录像] 实时流尚未就绪, channelId={}, nodeId={}", channelDbId, id);
            throw new ControllerException(409, "实时流尚未就绪");
        }
        log.debug("[事件录像] 复用实时流, channelId={}, nodeId={}", channelDbId, id);
        return new Source(node, app, stream);
    }

    /** 录像落在原节点的本地目录，核验和回放均不能重新负载均衡。 */
    MediaServer node(String id) {
        MediaServer node = nodes.getOne(id);
        if (node == null || !node.isStatus() || !"zlm".equals(node.getType())) {
            throw new ControllerException(486, "原 ZLM 节点不可用");
        }
        return node;
    }
}
