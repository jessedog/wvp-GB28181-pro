package com.genersoft.iot.vmp.extension.eventrecord;

import com.genersoft.iot.vmp.common.InviteInfo;
import com.genersoft.iot.vmp.common.InviteSessionType;
import com.genersoft.iot.vmp.common.StreamInfo;
import com.genersoft.iot.vmp.common.enums.ChannelDataType;
import com.genersoft.iot.vmp.conf.GlobalExceptionHandler;
import com.genersoft.iot.vmp.conf.GlobalResponseAdvice;
import com.genersoft.iot.vmp.conf.exception.ControllerException;
import com.genersoft.iot.vmp.gb28181.bean.CommonGBChannel;
import com.genersoft.iot.vmp.gb28181.dao.CommonGBChannelMapper;
import com.genersoft.iot.vmp.gb28181.service.IInviteStreamService;
import com.genersoft.iot.vmp.media.bean.MediaServer;
import com.genersoft.iot.vmp.media.service.IMediaServerService;
import com.genersoft.iot.vmp.storager.dao.dto.User;
import com.genersoft.iot.vmp.streamProxy.bean.StreamProxy;
import com.genersoft.iot.vmp.streamProxy.service.IStreamProxyService;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;

import static com.genersoft.iot.vmp.extension.eventrecord.IEventRecordService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EventRecordTest {
    private final ZlmEventClient zlm = mock(ZlmEventClient.class);
    private final CommonGBChannelMapper channels = mock(CommonGBChannelMapper.class);
    private final IInviteStreamService invites = mock(IInviteStreamService.class);
    private final IMediaServerService nodes = mock(IMediaServerService.class);
    private final IStreamProxyService proxies = mock(IStreamProxyService.class);
    private final LiveSourceResolver sources = new LiveSourceResolver(channels, invites, proxies, nodes);
    private final MediaServer server = new MediaServer();
    private final CommonGBChannel channel = new CommonGBChannel();
    private final Request req = new Request(2, "alarm-1", "AI", Instant.now().minusSeconds(2), 10, 20);
    private final EventRecordProperties properties = new EventRecordProperties();
    private EventRecordMapper db;
    private EventRecordServiceImpl service;
    private EventRecordVerifier verifier;

    @BeforeEach
    void init() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new FileSystemResource("数据库/event-record/V1__event_record.sql")).execute(ds);
        Configuration cfg = new Configuration();
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(EventRecordMapper.class);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(cfg);
        db = new SqlSessionTemplate(factory.getObject()).getMapper(EventRecordMapper.class);
        properties.setUserIds(Set.of(1));
        service = new EventRecordServiceImpl(db, sources, zlm, properties);
        verifier = new EventRecordVerifier(db, sources, zlm, properties);
        server.setId("zlm1");
        server.setType("zlm");
        server.setRecordPath("/private/record");
        server.setStatus(true);
        when(nodes.getOne("zlm1")).thenReturn(server);
        channel.setDataType(ChannelDataType.GB28181);
        when(channels.queryById(2)).thenReturn(channel);
        StreamInfo info = new StreamInfo();
        info.setMediaServer(server);
        info.setApp("rtp");
        info.setStream("camera_channel");
        InviteInfo invite = new InviteInfo();
        invite.setStreamInfo(info);
        when(invites.getInviteInfoByDeviceAndChannel(InviteSessionType.PLAY, 2)).thenReturn(invite);
        when(nodes.isStreamReady(server, "rtp", "camera_channel")).thenReturn(true);
        when(zlm.submit(any(), anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    @AfterEach
    void close() {
        verifier.close();
        SecurityContextHolder.clearContext();
    }

    @EnableConfigurationProperties
    static class BindingConfig {
    }

    @Test
    void bind_enabled_validatesConfiguration() {
        var context = new ApplicationContextRunner().withUserConfiguration(BindingConfig.class, EventRecordProperties.class);
        context.run(ctx -> assertTrue(ctx.getBeansOfType(EventRecordProperties.class).isEmpty()));
        var enabled = context.withPropertyValues("event-record.enabled=true", "event-record.user-ids=1,7",
                "event-record.pre-seconds=5", "event-record.post-seconds=30", "event-record.verify-retry-ms=4000");
        enabled.run(ctx -> {
            EventRecordProperties config = ctx.getBean(EventRecordProperties.class);
            assertEquals(Set.of(1, 7), config.getUserIds());
            assertEquals(5, config.getPreSeconds());
            assertEquals(30, config.getPostSeconds());
            assertEquals(4000, config.getVerifyRetryMs());
        });
        enabled.withPropertyValues("event-record.verify-timeout-ms=100").run(ctx -> assertNotNull(ctx.getStartupFailure()));
        context.withPropertyValues("event-record.enabled=true").run(ctx -> assertNotNull(ctx.getStartupFailure()));
    }

    @Test
    void verify_customWindow_limitsRetryToDeadline() throws Exception {
        properties.setPreSeconds(5);
        properties.setPostSeconds(25);
        properties.setVerifyDelayMs(1000);
        properties.setVerifyRetryMs(5000);
        properties.setVerifyTimeoutMs(4000);
        Content clip = service.create(1, new Request(2, "alarm-2", "AI", req.eventTime(), null, null));
        assertEquals(5, clip.preSeconds());
        assertEquals(25, clip.postSeconds());
        EventRecord row = db.get(1, clip.recordId());
        assertEquals(row.endMs() + 1000, row.getCheckMs());
        when(zlm.inspect(server, row.getFilePath())).thenThrow(new IOException());
        verifier.verify(row, row.getCheckMs());
        EventRecord retry = db.get(1, clip.recordId());
        assertEquals(row.endMs() + 4000, retry.getCheckMs());
        verifier.verify(retry, retry.getCheckMs());
        assertEquals("FILE_NOT_VERIFIED", service.get(1, clip.recordId()).reason());
        assertEquals(10, service.create(1, req).preSeconds());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void verify_concurrentUpdates_logsCompletionOnceWithoutStorageOrSecret(CapturedOutput output) throws Exception {
        properties.setDurationToleranceMs(400);
        server.setSecret("test-node-secret");
        when(zlm.submit(any(), anyString(), anyLong(), anyLong())).thenThrow(new IOException(server.getSecret()));
        Content clip = service.create(1, req);
        EventRecord row = db.get(1, clip.recordId());
        when(zlm.inspect(server, row.getFilePath())).thenReturn(new Mp4Probe.Result(29600, 4096));
        verifier.verify(row, row.getCheckMs());
        // 模拟另一个实例用同一快照提交核验结果，检查是否误报重复完成。
        verifier.verify(row, row.getCheckMs());
        assertEquals("COMPLETED", service.get(1, row.getRecordId()).status());
        assertEquals(1, output.getAll().lines().filter(line -> line.contains("录制完成, recordId=" + row.getRecordId())).count());
        assertTrue(output.getAll().contains("expectedMs=30000, durationMs=29600"));
        assertFalse(output.getAll().contains(server.getSecret()));
        assertFalse(output.getAll().contains(server.getRecordPath()));
    }

    @Test
    void create_defaultsChanged_reusesOriginalWindow() throws Exception {
        Request request = new Request(2, "same-event", "AI", req.eventTime(), null, null);
        Content first = service.create(1, request);
        properties.setPreSeconds(8);
        properties.setPostSeconds(30);
        Content retry = service.create(1, request);
        assertEquals(first, retry, "配置变化不能改变已创建的事件录像");
        verify(zlm).submit(any(), anyString(), anyLong(), anyLong());
    }

    @Test
    void concurrentRetriesSubmitOnlyOnce() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = java.util.stream.IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> service.create(1, req))).toList();
            String id = tasks.getFirst().get().recordId();
            for (var task : tasks) assertEquals(id, task.get().recordId());
            verify(zlm).submit(any(), eq("/private/record/wvp-events/" + id + ".mp4"),
                    longThat(back -> back >= 12000), longThat(forward -> forward <= 18000 && forward > 0));
            assertEquals(1, service.list(1, 2, "alarm-1", 1, 10).size());
            assertTrue(service.list(2, null, null, 1, 10).isEmpty());
            assertEquals(404, assertThrows(ControllerException.class, () -> service.get(2, id)).getCode());
            assertEquals(409, assertThrows(ControllerException.class,
                    () -> service.create(1, new Request(2, "alarm-1", "AI", req.eventTime(), 2, 20))).getCode());
        }
    }

    @Test
    void submissionTimeoutReconcilesAfterRestartWithoutResending() throws Exception {
        when(zlm.submit(any(), anyString(), anyLong(), anyLong())).thenThrow(new IOException());
        Content submitted = service.create(1, req);
        assertEquals("VERIFYING", submitted.status());
        assertNull(submitted.playUrl());
        assertTrue(db.due(System.currentTimeMillis()).isEmpty());
        EventRecord pending = db.due(Long.MAX_VALUE).getFirst();
        when(zlm.inspect(server, pending.getFilePath())).thenReturn(new Mp4Probe.Result(30200, 4096));
        verifier.verify(pending, pending.getCheckMs());
        assertEquals(0, db.move(pending, EventRecord.State.FAILED, "STALE", null, null, 0));
        Content done = service.create(1, req);
        assertEquals("COMPLETED", done.status());
        assertEquals("/api/event/record/" + submitted.recordId() + "/play", done.playUrl());
        assertTrue(db.due(Long.MAX_VALUE).isEmpty());
        verify(zlm).submit(any(), anyString(), anyLong(), anyLong());
    }

    @Test
    void shortClipRemainsPlayableButNotComplete() throws Exception {
        String id = service.create(1, req).recordId();
        var pending = db.get(1, id);
        when(zlm.inspect(server, pending.getFilePath())).thenReturn(new Mp4Probe.Result(21000, 1024));
        verifier.verify(pending, pending.getCheckMs());
        Content clip = service.get(1, id);
        assertEquals("PARTIAL", clip.status());
        assertNotNull(clip.playUrl());
        assertEquals("SHORT_CLIP", clip.reason());
    }

    @Test
    void nodeOutageWaitsThenExpiresOnOriginalNode() {
        String id = service.create(1, req).recordId();
        var pending = db.get(1, id);
        server.setStatus(false);
        verifier.verify(pending, pending.getCheckMs());
        assertEquals("VERIFYING", service.get(1, id).status());
        verifier.verify(db.get(1, id), pending.endMs() + 91000);
        assertEquals("FAILED", service.get(1, id).status());
        verify(nodes, never()).getMediaServerForMinimumLoad(any());
    }

    @Test
    void noLiveSourceOrExpiredWindowNeverStartsRecording() {
        when(nodes.isStreamReady(server, "rtp", "camera_channel")).thenReturn(false);
        assertEquals(409, assertThrows(ControllerException.class, () -> service.create(1, req)).getCode());
        for (Instant invalid : new Instant[]{ Instant.now().minusSeconds(60), Instant.now().plusSeconds(60) }) {
            assertEquals(400, assertThrows(ControllerException.class,
                    () -> service.create(1, new Request(2, "late", "AI", invalid, 10, 20))).getCode());
        }
        verifyNoInteractions(zlm);
        assertTrue(service.list(1, null, null, 1, 20).isEmpty());
    }

    @Test
    void proxyTargetsItsOwnStreamAndRejectIsTerminal() throws Exception {
        channel.setDataType(ChannelDataType.STREAM_PROXY);
        channel.setDataDeviceId(9);
        StreamProxy proxy = new StreamProxy();
        proxy.setApp("live");
        proxy.setStream("cam");
        proxy.setMediaServerId("zlm1");
        when(proxies.getStreamProxy(9)).thenReturn(proxy);
        when(nodes.isStreamReady(server, "live", "cam")).thenReturn(true);
        when(zlm.submit(eq(new LiveSourceResolver.Source(server, "live", "cam")), anyString(), anyLong(), anyLong()))
                .thenReturn(false);
        assertEquals("ZLM_REJECTED", service.create(1, req).reason());
        verifyNoInteractions(invites);
        assertTrue(db.due(Long.MAX_VALUE).isEmpty());
    }

    @Test
    void controllerUsesWvpPrincipalAndNeverReturnsStoragePath() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new EventRecordController(service, properties))
                .setControllerAdvice(new GlobalExceptionHandler(), new GlobalResponseAdvice()).build();
        String url = "/api/event/record";
        mvc.perform(get(url)).andExpect(jsonPath("$.code").value(401));
        User user = new User();
        user.setId(9);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
        mvc.perform(get(url)).andExpect(jsonPath("$.code").value(403));
        mvc.perform(get(url + "/defaults")).andExpect(jsonPath("$.code").value(403));
        user.setId(1);
        properties.setPreSeconds(8);
        mvc.perform(get(url + "/defaults"))
                .andExpect(jsonPath("$.data.preSeconds").value(8))
                .andExpect(jsonPath("$.data.postSeconds").value(20))
                .andExpect(jsonPath("$.data.userIds").doesNotExist());
        mvc.perform(post(url).contentType("application/json").content("""
                {"channelId":2,"eventId":"alarm-a","eventType":"AI","eventTime":"%s"}
                """.formatted(req.eventTime())))
                .andExpect(jsonPath("$.data.status").value("RECORDING"))
                .andExpect(jsonPath("$.data.preSeconds").value(8))
                .andExpect(jsonPath("$.data.filePath").doesNotExist())
                .andExpect(jsonPath("$.data.nodeId").doesNotExist());
    }
}
