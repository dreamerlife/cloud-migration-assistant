package com.cma.nodegateway.api;

import com.cma.common.BizException;
import com.cma.common.TenantContext;
import com.cma.common.ErrorCode;
import com.cma.nodegateway.app.NodeManagementService;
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
 * 节点状态推送（T1-12）：按「租户 + 项目」维护 SSE 订阅，订阅时立即下发一次快照，
 * 之后每 {@code cma.node-gateway.stream-interval-ms}（默认 2 秒）比对一次节点列表，有变化才下发，
 * 保证节点上线后 5 秒内列表刷新；无变化时每 15 秒发一次注释帧保活，避免中间代理断开空闲连接。
 *
 * <p>推送内容是节点列表 JSON（与 {@code GET /projects/{projectId}/nodes} 同构），
 * 前端收到即整体替换列表，因此不需要区分快照与增量。
 */
@Component
public class NodeStatusStream {

    private static final Logger log = LoggerFactory.getLogger(NodeStatusStream.class);

    /** 单条订阅的最长存活时间；到期后由前端自动重连，避免连接无限期占用线程与文件描述符 */
    private static final Duration TIMEOUT = Duration.ofMinutes(5);
    private static final Duration PING_INTERVAL = Duration.ofSeconds(15);

    private final NodeManagementService management;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final int maxSubscribers;

    private final Map<Key, List<Subscriber>> groups = new ConcurrentHashMap<>();

    public NodeStatusStream(NodeManagementService management, ObjectMapper mapper, Clock clock,
                            @Value("${cma.node-gateway.stream-max-subscribers:20}") int maxSubscribers) {
        this.management = management;
        this.mapper = mapper;
        this.clock = clock;
        this.maxSubscribers = Math.max(1, maxSubscribers);
    }

    /** 订阅指定项目的节点状态；立即下发一次快照，随后有变化即推送 */
    public SseEmitter subscribe(UUID tenantId, UUID projectId) {
        Key key = new Key(tenantId, projectId);
        List<Subscriber> group = groups.computeIfAbsent(key, ignored -> new CopyOnWriteArrayList<>());
        if (group.size() >= maxSubscribers) {
            throw new BizException(ErrorCode.CONFLICT, "节点状态订阅数量已达上限");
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

    /** 定时比对并推送：有变化下发节点列表，无变化按间隔发送注释帧保活 */
    @Scheduled(fixedDelayString = "${cma.node-gateway.stream-interval-ms:2000}")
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
        // 定时推送运行在调度线程上，没有请求上下文；node 表强制行级安全后必须显式建立租户（任务 #14）
        List<NodeDtos.NodeResponse> nodes = TenantContext.callAs(tenantId.toString(), null,
                        () -> management.list(tenantId, projectId)).stream()
                .map(NodeDtos.NodeResponse::of)
                .toList();
        try {
            return mapper.writeValueAsString(nodes);
        } catch (JsonProcessingException e) {
            // 序列化失败时本轮不下发，订阅保持不变，下一轮重试
            log.warn("failed to serialize node list for project {}: {}", projectId, e.getMessage());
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
