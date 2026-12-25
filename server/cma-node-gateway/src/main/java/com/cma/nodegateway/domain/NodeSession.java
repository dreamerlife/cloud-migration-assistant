package com.cma.nodegateway.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** 节点会话状态（架构 3.3、T0-06）：握手信息、心跳活跃时间与上报序号的幂等确认。 */
public final class NodeSession {

    private final String nodeId;
    private final String mode;
    private final String version;
    private final String protocol;
    private final Instant connectedAt;
    private final boolean samplingNegotiated;

    private volatile Instant lastSeen;
    private volatile int runningTasks;
    private long lastAckedSeq;

    public NodeSession(String nodeId, String mode, String version, String protocol, Instant connectedAt) {
        this(nodeId, mode, version, protocol, connectedAt, false);
    }

    public NodeSession(String nodeId, String mode, String version, String protocol, Instant connectedAt,
                       boolean samplingNegotiated) {
        this.samplingNegotiated = samplingNegotiated;
        if (nodeId == null || nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId is required");
        }
        if (protocol == null || protocol.isBlank()) {
            throw new IllegalArgumentException("protocol is required");
        }
        this.nodeId = nodeId;
        this.mode = mode == null ? "" : mode;
        this.version = version == null ? "" : version;
        this.protocol = protocol;
        this.connectedAt = Objects.requireNonNull(connectedAt, "connectedAt");
        this.lastSeen = connectedAt;
    }

    /** 收到心跳：刷新活跃时间并记录运行中任务数。 */
    public void onHeartbeat(Instant receivedAt, int runningTasks) {
        touch(receivedAt);
        this.runningTasks = Math.max(0, runningTasks);
    }

    /** 收到任意上行消息时刷新活跃时间，只向前推进。 */
    public void touch(Instant receivedAt) {
        Objects.requireNonNull(receivedAt, "receivedAt");
        if (receivedAt.isAfter(lastSeen)) {
            lastSeen = receivedAt;
        }
    }

    /** 判定会话是否已超过心跳超时时间（默认 90 秒，架构 7.3/T1-08）。 */
    public boolean isExpired(Instant now, Duration timeout) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(timeout, "timeout");
        return !now.isBefore(lastSeen.plus(timeout));
    }

    /**
     * 确认上报序号：只有比已确认序号更大的新序号返回 true，重复或乱序的旧序号返回 false（仍应回复 Ack）。
     */
    public synchronized boolean acknowledge(long seq) {
        if (seq <= 0 || seq <= lastAckedSeq) {
            return false;
        }
        lastAckedSeq = seq;
        return true;
    }

    public String getNodeId() {
        return nodeId;
    }

    public String getMode() {
        return mode;
    }

    public String getVersion() {
        return version;
    }

    public String getProtocol() {
        return protocol;
    }

    public boolean isSamplingNegotiated() {
        return samplingNegotiated;
    }

    public Instant getConnectedAt() {
        return connectedAt;
    }

    public Instant getLastSeen() {
        return lastSeen;
    }

    public int getRunningTasks() {
        return runningTasks;
    }

    public synchronized long getLastAckedSeq() {
        return lastAckedSeq;
    }
}
