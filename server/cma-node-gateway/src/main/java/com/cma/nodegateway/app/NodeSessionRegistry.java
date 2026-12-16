package com.cma.nodegateway.app;

import com.cma.nodegateway.domain.NodeSession;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 在线节点会话注册表：每个节点只保留一条活跃流，节点重连时新流替换旧流并关闭旧连接。
 * 持久化与心跳超时离线判定由 T1-08 接入。
 */
public class NodeSessionRegistry {

    /** 注册表中的一条活跃会话；closer 用于在节点重连时关闭被替换的旧连接。 */
    public record Entry(NodeSession session, Runnable closer) {
        public Entry {
            Objects.requireNonNull(session, "session");
            Objects.requireNonNull(closer, "closer");
        }
    }

    /** 注册结果：当前会话与新连接替换掉的旧会话（如有）。 */
    public record Registration(Entry current, Optional<Entry> replaced) {
    }

    private final ConcurrentHashMap<String, Entry> active = new ConcurrentHashMap<>();

    /**
     * 注册新会话。若同一 nodeId 已有会话，返回旧会话且不自动关闭，由调用方执行旧 entry 的 closer。
     */
    public Registration register(NodeSession session, Runnable closer) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(closer, "closer");
        Entry next = new Entry(session, closer);
        Entry previous = active.put(session.getNodeId(), next);
        return new Registration(next, Optional.ofNullable(previous));
    }

    /** 仅当当前登记的正是 entry 时移除，避免旧连接关闭时误删新会话。 */
    public boolean unregister(String nodeId, Entry entry) {
        return nodeId != null && entry != null && active.remove(nodeId, entry);
    }

    public Optional<NodeSession> find(String nodeId) {
        Entry entry = nodeId == null ? null : active.get(nodeId);
        return Optional.ofNullable(entry).map(Entry::session);
    }

    public Collection<NodeSession> sessions() {
        return active.values().stream().map(Entry::session).toList();
    }

    /** 当前登记的全部会话条目（离线清理与注销时使用） */
    public Collection<Entry> entries() {
        return List.copyOf(active.values());
    }

    /** 移除并关闭指定节点的活跃连接；节点不在线时返回 false */
    public boolean close(String nodeId) {
        Entry entry = nodeId == null ? null : active.remove(nodeId);
        if (entry == null) {
            return false;
        }
        try {
            entry.closer().run();
        } catch (RuntimeException ignored) {
            // 连接已断开时关闭失败不影响注销
        }
        return true;
    }

    public int size() {
        return active.size();
    }
}
