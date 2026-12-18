package com.cma.discovery.api;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.discovery.app.CollectTaskService;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskOptions;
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

/** 采集任务进度推送：订阅即下发快照、有变化才推送、空闲保活、断开清理、租户上下文与订阅上限 */
@ExtendWith(MockitoExtension.class)
class CollectTaskStreamTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private CollectTaskService tasks;

    private MutableClock clock;
    private TestStream stream;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        stream = new TestStream(tasks, mapper(), clock, 20);
    }

    private static ObjectMapper mapper() {
        return JsonMapper.builder().addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    }

    private static CollectTask task(String name, int percent, CollectTaskStatus status) {
        return new CollectTask(UUID.randomUUID(), TENANT, PROJECT, UUID.randomUUID(), name, "ssh",
                List.of("10.0.0.1"), new CollectTaskOptions("prod-ssh", List.of(), List.of(), 7, 50),
                status, percent, List.of(), UUID.randomUUID(), null, NOW, NOW, NOW, null);
    }

    @Test
    void subscribeSendsSnapshotImmediately() {
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of(task("采集任务-1", 40, CollectTaskStatus.RUNNING)));

        stream.subscribe(TENANT, PROJECT);

        assertEquals(1, stream.emitters.size());
        List<String> payloads = stream.emitters.get(0).payloads;
        assertEquals(1, payloads.size(), "订阅时应立即下发一次快照");
        assertTrue(payloads.get(0).contains("采集任务-1"), payloads.get(0));
        assertTrue(payloads.get(0).contains("\"status\":\"running\""), payloads.get(0));
        assertTrue(payloads.get(0).contains("\"percent\":40"), payloads.get(0));
        assertEquals(1, stream.subscriberCount());
    }

    @Test
    void publishSendsOnlyWhenTasksChanged() {
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of(task("采集任务-1", 0, CollectTaskStatus.PENDING)));
        stream.subscribe(TENANT, PROJECT);
        RecordingEmitter emitter = stream.emitters.get(0);

        stream.publish();
        assertEquals(1, emitter.payloads.size(), "任务未变化时不应重复下发");

        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of(task("采集任务-1", 100, CollectTaskStatus.COMPLETED)));
        stream.publish();

        assertEquals(2, emitter.payloads.size(), "任务进度变化后应推送新列表");
        assertTrue(emitter.payloads.get(1).contains("\"percent\":100"));
    }

    @Test
    void publishSendsPingWhenIdle() {
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of());
        stream.subscribe(TENANT, PROJECT);
        RecordingEmitter emitter = stream.emitters.get(0);

        stream.publish();
        assertEquals(0, emitter.pings, "未到保活间隔不发注释帧");

        clock.advance(Duration.ofSeconds(20));
        stream.publish();
        assertEquals(1, emitter.pings, "超过 15 秒无变化应发送注释帧保活");

        clock.advance(Duration.ofSeconds(1));
        stream.publish();
        assertEquals(1, emitter.pings);
    }

    @Test
    void removesSubscriberWhenSendFailsOrCallbacksFire() {
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of());
        stream.subscribe(TENANT, PROJECT);
        RecordingEmitter first = stream.emitters.get(0);
        first.failNext = true;
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of(task("采集任务-1", 0, CollectTaskStatus.PENDING)));
        stream.publish();
        assertEquals(0, stream.subscriberCount(), "发送失败说明客户端已断开，应移除订阅");

        stream.subscribe(TENANT, PROJECT);
        stream.emitters.get(1).onTimeout.run();
        assertEquals(0, stream.subscriberCount());

        stream.subscribe(TENANT, PROJECT);
        stream.emitters.get(2).onError.accept(new IllegalStateException("reset"));
        assertEquals(0, stream.subscriberCount());
    }

    @Test
    void snapshotEstablishesTenantContextAndRestoresPrevious() {
        AtomicReference<String> tenantSeen = new AtomicReference<>();
        when(tasks.listRecent(TENANT, PROJECT)).thenAnswer(invocation -> {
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

        tenantSeen.set(null);
        stream.publish();
        assertEquals(TENANT.toString(), tenantSeen.get(), "定时推送查询任务必须携带订阅所属租户");
        assertNull(TenantContext.tenantId(), "定时推送结束后必须清理上下文");
    }

    @Test
    void rejectsSubscriptionsBeyondLimit() {
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of());
        TestStream limited = new TestStream(tasks, mapper(), clock, 1);
        limited.subscribe(TENANT, PROJECT);

        BizException error = assertThrows(BizException.class, () -> limited.subscribe(TENANT, PROJECT));

        assertEquals(ErrorCode.CONFLICT, error.errorCode());
        assertEquals(1, limited.subscriberCount());
    }

    @Test
    void keepsSubscriptionWhenSerializationFails() throws Exception {
        ObjectMapper failing = org.mockito.Mockito.mock(ObjectMapper.class);
        when(failing.writeValueAsString(any())).thenThrow(new JsonProcessingException("boom") { });
        TestStream broken = new TestStream(tasks, failing, clock, 20);
        when(tasks.listRecent(TENANT, PROJECT)).thenReturn(List.of(task("采集任务-1", 0, CollectTaskStatus.PENDING)));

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
    private static final class TestStream extends CollectTaskStream {

        private final List<RecordingEmitter> emitters = new ArrayList<>();

        private TestStream(CollectTaskService tasks, ObjectMapper mapper, Clock clock, int maxSubscribers) {
            super(tasks, mapper, clock, maxSubscribers);
        }

        @Override
        protected SseEmitter createEmitter() {
            RecordingEmitter emitter = new RecordingEmitter();
            emitters.add(emitter);
            return emitter;
        }
    }
}
