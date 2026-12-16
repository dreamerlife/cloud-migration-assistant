package com.cma.nodegateway.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 上报序号账本（架构 9 断连续传）：同一节点同一序号只入账一次，控制台据此幂等处理。
 */
public interface NodeUploadLedger {

    /**
     * 记录一次上报。
     *
     * @return 首次见到该序号时返回 true；重复序号返回 false，调用方应跳过业务处理但仍回复 Ack
     */
    boolean record(UUID nodeId, UUID tenantId, long seq, String kind);

    /** 清理早于阈值的账本记录，返回删除行数 */
    int purgeOlderThan(Instant threshold);
}
