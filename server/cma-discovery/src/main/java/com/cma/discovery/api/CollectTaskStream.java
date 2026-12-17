package com.cma.discovery.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.discovery.app.CollectTaskService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 采集任务进度推送（T2-07）：按「租户 + 项目」维护 SSE 订阅，订阅时立即下发一次任务列表快照
 * （与 {@code GET /projects/{projectId}/collect-tasks} 条目同构，最近 200 条），之后每
 * {@code cma.discovery.collect-task-stream-interval-ms}（默认 2 秒）比对一次，有变化才下发；
 * 无变化时每 15 秒发注释帧保活。单条连接最长 5 分钟、单个项目并发订阅上限默认 20（超出 40901），
 * 沿用节点状态推送（{@code NodeStatusStream}）的保活与上限模式。
 */
@Component
public class CollectTaskStream {

    private static final Logger log = LoggerFactory.getLogger(CollectTaskStream.class);

    private static final Duration TIMEOUT = Duration.ofMinutes(5);
    private static final Duration PING_INTERVAL = Duration.ofSeconds(15);

    private final CollectTaskService tasks;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final int maxSubscribers;

    private final Map<Key, List<Subscriber>> groups = new ConcurrentHashMap<>();

    public CollectTaskStream(CollectTaskService tasks, ObjectMapper mapper, Clock clock,
                             @Value("${cma.discovery.collect-task-stream-max-subscribers:20}") int maxSubscribers) {
        this.tasks = tasks;
        this.mapper = mapper;
        this.clock = clock;
        this.maxSubscribers = Math.max(1, maxSubscribers);
    }

    /** 订阅指定项目的采集任务进度；立即下发一次快照，随后有变化即推送 */
    public SseEmitter subscribe(UUID tenantId, UUID projectId) {
        Key key = new Key(tenantId, projectId);
        List<Subscriber> group = groups.computeIfAbsent(key, ignored -> new CopyOnWriteArrayList<>());
        if (group.size() >= maxSubscribers) {
            throw new BizException(ErrorCode.CONFLICT, "采集任务订阅数量已达上限");
        }
        SseEmitter emitter = createEmitter();
        Subscriber subscriber = new Subscriber(key, emitter);
        emitter.onCompletion(() -> remove(subscriber));
        emitter.onTimeout(() -> remove(subscriber));
        emitter.onError(ignored -> remove(subscriber));
        group.add(subscriber);

        String payload = snapshot(tenantId, projectId);
        if (payload != null && send(subscriber, payload)) {
            subscriber.payload = payload;
            subscriber.lastPing = clock.instant();
        }
        return emitter;
    }

    /** 定时比对并推送：有变化下发任务列表，无变化按间隔发送注释帧保活 */
    @Scheduled(fixedDelayString = "${cma.discovery.collect-task-stream-interval-ms:2000}")
    public void publish() {
        Instant now = clock.instant();
        for (Map.Entry<Key, List<Subscriber>> entry : groups.entrySet()) {
            List<Subscriber> group = entry.getValue();
            if (group.isEmpty()) {
                groups.remove(entry.getKey(), group);
                continue;
            }
            String payload = snapshot(entry.getKey().tenantId(), entry.getKey().projectId());
            for (Subscriber subscriber : group) {
                if (payload != null && !payload.equals(subscriber.payload)) {
                    if (send(subscriber, payload)) {
                        subscriber.payload = payload;
                        subscriber.lastPing = now;
                    }
                } else if (Duration.between(subscriber.lastPing, now).compareTo(PING_INTERVAL) >= 0
                        && ping(subscriber)) {
                    subscriber.lastPing = now;
                }
            }
            if (group.isEmpty()) {
                groups.remove(entry.getKey(), group);
            }
        }
    }

    /** 当前订阅数（测试与自检用） */
    public int subscriberCount() {
        return groups.values().stream().mapToInt(List::size).sum();
    }

    /** 创建订阅用的发射器；测试可覆盖以捕获下发内容 */
    protected SseEmitter createEmitter() {
        return new SseEmitter(TIMEOUT.toMillis());
    }

    private String snapshot(UUID tenantId, UUID projectId) {
        // 定时推送运行在调度线程上，没有请求上下文；collect_task 强制行级安全后必须显式建立租户
        List<CollectTaskDtos.TaskResponse> list = TenantContext.callAs(tenantId.toString(), null,
                        () -> tasks.listRecent(tenantId, projectId)).stream()
                .map(CollectTaskDtos.TaskResponse::of)
                .toList();
        try {
            return mapper.writeValueAsString(list);
        } catch (JsonProcessingException e) {
            log.warn("failed to serialize collect task list for project {}: {}", projectId, e.getMessage());
            return null;
        }
    }

    private boolean send(Subscriber subscriber, String payload) {
        try {
            subscriber.emitter.send(payload, MediaType.APPLICATION_JSON);
            return true;
        } catch (IOException | IllegalStateException e) {
            remove(subscriber);
            return false;
        }
    }

    private boolean ping(Subscriber subscriber) {
        try {
            subscriber.emitter.send(SseEmitter.event().comment("ping"));
            return true;
        } catch (IOException | IllegalStateException e) {
            remove(subscriber);
            return false;
        }
    }

    private void remove(Subscriber subscriber) {
        groups.computeIfPresent(subscriber.key, (key, group) -> {
            group.remove(subscriber);
            return group.isEmpty() ? null : group;
        });
    }

    private record Key(UUID tenantId, UUID projectId) {}

    private static final class Subscriber {

        private final Key key;
        private final SseEmitter emitter;
        private String payload;
        private Instant lastPing = Instant.EPOCH;

        private Subscriber(Key key, SseEmitter emitter) {
            this.key = key;
            this.emitter = emitter;
        }
    }
}
