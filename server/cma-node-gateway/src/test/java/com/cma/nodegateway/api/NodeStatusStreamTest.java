package com.cma.nodegateway.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.nodegateway.app.NodeManagementService;
import com.cma.nodegateway.domain.NodeRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** 节点状态推送：订阅即下发快照、有变化才推送、空闲保活、断开清理与订阅上限 */
@ExtendWith(MockitoExtension.class)
class NodeStatusStreamTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private NodeManagementService management;

    private MutableClock clock;
    private TestStream stream;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        stream = new TestStream(management, mapper(), clock, 20);
    }

    private static ObjectMapper mapper() {
        return JsonMapper.builder().addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    }

    private static NodeManagementService.NodeView node(String name, boolean online) {
        NodeRecord record = new NodeRecord(UUID.randomUUID(), TENANT, PROJECT, "collect", name, "1.0.0", "serial",
                NOW.plusSeconds(86400), NOW, NOW, 7, null);
        return new NodeManagementService.NodeView(record, online);
    }

    @Test
    void subscribeSendsSnapshotImmediately() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));

        stream.subscribe(TENANT, PROJECT);

        assertEquals(1, stream.emitters.size());
        List<String> payloads = stream.emitters.get(0).payloads;
        assertEquals(1, payloads.size(), "订阅时应立即下发一次快照");
        assertTrue(payloads.get(0).contains("采集节点-1"), payloads.get(0));
        assertTrue(payloads.get(0).contains("\"online\":true"), payloads.get(0));
        assertEquals(1, stream.subscriberCount());
    }

    @Test
    void publishSendsOnlyWhenNodeListChanged() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", false)));
        stream.subscribe(TENANT, PROJECT);
        RecordingEmitter emitter = stream.emitters.get(0);

        stream.publish();
        assertEquals(1, emitter.payloads.size(), "列表未变化时不应重复下发");

        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));
        stream.publish();

        assertEquals(2, emitter.payloads.size(), "节点上线后应推送新列表");
        assertTrue(emitter.payloads.get(1).contains("\"online\":true"));
    }

    @Test
    void publishSendsPingWhenIdle() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));
        stream.subscribe(TENANT, PROJECT);
        RecordingEmitter emitter = stream.emitters.get(0);

        stream.publish();
        assertEquals(0, emitter.pings, "未到保活间隔不发注释帧");

        clock.advance(Duration.ofSeconds(20));
        stream.publish();
        assertEquals(1, emitter.pings, "超过 15 秒无变化应发送注释帧保活");
        assertEquals(1, emitter.payloads.size());

        clock.advance(Duration.ofSeconds(1));
        stream.publish();
        assertEquals(1, emitter.pings, "保活间隔内不重复发送");
    }

    @Test
    void removesSubscriberWhenSendFails() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", false)));
        stream.subscribe(TENANT, PROJECT);
        RecordingEmitter emitter = stream.emitters.get(0);
        emitter.failNext = true;

        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));
        stream.publish();

        assertEquals(0, stream.subscriberCount(), "发送失败说明客户端已断开，应移除订阅");
    }

    @Test
    void removesSubscriberOnTimeoutCallback() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));
        stream.subscribe(TENANT, PROJECT);

        stream.emitters.get(0).onTimeout.run();

        assertEquals(0, stream.subscriberCount());
    }

    @Test
    void removesSubscriberOnErrorCallback() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));
        stream.subscribe(TENANT, PROJECT);

        stream.emitters.get(0).onError.accept(new IllegalStateException("connection reset"));

        assertEquals(0, stream.subscriberCount());
    }

    @Test
    void snapshotEstablishesTenantContextAndRestoresPrevious() {
        AtomicReference<String> tenantSeen = new AtomicReference<>();
        when(management.list(TENANT, PROJECT)).thenAnswer(invocation -> {
            tenantSeen.set(TenantContext.tenantId());
            return List.of();
        });

        TenantContext.set("outer-tenant", "outer-user");
        try {
            stream.subscribe(TENANT, PROJECT);
            assertEquals(TENANT.toString(), tenantSeen.get(), "订阅快照必须携带订阅所属租户");
            assertEquals("outer-tenant", TenantContext.tenantId(), "订阅处理结束应恢复原上下文");
        } finally {
            TenantContext.clear();
        }

        // 定时推送线程没有请求上下文：snapshot 内部必须显式建立租户，结束后清理
        tenantSeen.set(null);
        stream.publish();
        assertEquals(TENANT.toString(), tenantSeen.get(), "定时推送查询节点必须携带订阅所属租户");
        assertNull(TenantContext.tenantId(), "定时推送结束后必须清理上下文");
    }

    @Test
    void rejectsSubscriptionsBeyondLimit() {
        when(management.list(TENANT, PROJECT)).thenReturn(List.of());
        TestStream limited = new TestStream(management, mapper(), clock, 1);
        limited.subscribe(TENANT, PROJECT);

        BizException error = assertThrows(BizException.class, () -> limited.subscribe(TENANT, PROJECT));

        assertEquals(ErrorCode.CONFLICT, error.errorCode());
        assertEquals(1, limited.subscriberCount());
    }

    @Test
    void keepsSubscriptionWhenSerializationFails() throws Exception {
        ObjectMapper failing = org.mockito.Mockito.mock(ObjectMapper.class);
        when(failing.writeValueAsString(any())).thenThrow(new JsonProcessingException("boom") { });
        TestStream broken = new TestStream(management, failing, clock, 20);
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(node("采集节点-1", true)));

        broken.subscribe(TENANT, PROJECT);

        assertEquals(0, broken.emitters.get(0).payloads.size(), "序列化失败时本轮不下发");
        assertEquals(1, broken.subscriberCount(), "订阅保持不变，下一轮重试");
    }

    /** 可推进的时钟，用于验证保活间隔 */
    private static final class MutableClock extends Clock {

        private Instant now = NOW;

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** 记录下发内容并可模拟发送失败的发射器 */
    private static final class RecordingEmitter extends SseEmitter {

        private final List<String> payloads = new ArrayList<>();
        private int pings;
        private boolean failNext;
        private Runnable onTimeout;
        private Consumer<Throwable> onError;

        private RecordingEmitter() {
            super(1000L);
        }

        @Override
        public void send(Object object, MediaType mediaType) throws IOException {
            if (failNext) {
                failNext = false;
                throw new IOException("client gone");
            }
            payloads.add(String.valueOf(object));
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNext) {
                failNext = false;
                throw new IOException("client gone");
            }
            pings++;
        }

        @Override
        public void onTimeout(Runnable callback) {
            this.onTimeout = callback;
        }

        @Override
        public void onError(Consumer<Throwable> callback) {
            this.onError = callback;
        }
    }

    /** 用可记录的发射器替换默认实现 */
    private static final class TestStream extends NodeStatusStream {

        private final List<RecordingEmitter> emitters = new ArrayList<>();

        private TestStream(NodeManagementService management, ObjectMapper mapper, Clock clock, int maxSubscribers) {
            super(management, mapper, clock, maxSubscribers);
        }

        @Override
        protected SseEmitter createEmitter() {
            RecordingEmitter emitter = new RecordingEmitter();
            emitters.add(emitter);
            return emitter;
        }
    }
}
