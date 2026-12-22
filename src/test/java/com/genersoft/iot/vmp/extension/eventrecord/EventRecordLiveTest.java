package com.genersoft.iot.vmp.extension.eventrecord;

import com.genersoft.iot.vmp.media.bean.MediaServer;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** 手动联调专用。显式开启后会在指定的测试节点生成一段独立 MP4。 */
@Slf4j
@EnabledIfEnvironmentVariable(named = "EVENT_RECORD_LIVE_TEST", matches = "yes")
class EventRecordLiveTest {
    @Test
    void submitAndReadRealClip() throws Exception {
        MediaServer server = new MediaServer();
        server.setIp(System.getenv("EVENT_RECORD_IP"));
        server.setHttpPort(Integer.parseInt(System.getenv("EVENT_RECORD_PORT")));
        server.setSecret(System.getenv("EVENT_RECORD_SECRET"));
        String id = UUID.randomUUID().toString();
        String path = System.getenv("EVENT_RECORD_ROOT") + "/wvp-events/" + id + ".mp4";
        var source = new LiveSourceResolver.Source(server, "rtp", System.getenv("EVENT_RECORD_STREAM"));
        ZlmEventClient client = new ZlmEventClient();
        // 保持与开发环境默认窗口一致，等待后录结束和 MP4 封装完成。
        log.info("[事件录像] 联调开始, recordId={}, preSeconds=10, postSeconds=20", id);
        assertTrue(client.submit(source, path, 10_000, 20_000));
        Thread.sleep(22_500);
        var probe = client.inspect(server, path);
        log.info("[事件录像] 联调结果, recordId={}, durationMs={}, fileBytes={}", id, probe.durationMs(), probe.bytes());
        EventRecord row = new EventRecord();
        row.setRecordId(id);
        row.setFilePath(path);
        row.setFileBytes(probe.bytes());
        var response = new MockHttpServletResponse();
        client.play(server, row, "bytes=0-31", response);
        assertEquals(206, response.getStatus());
        assertEquals(32, response.getContentAsByteArray().length);
        assertTrue(probe.durationMs() >= 29_750, "片段时长不足，请核对 GOP 缓存和实时流预热时间");
    }
}
