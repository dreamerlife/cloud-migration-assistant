package com.cma.perf.domain;

import java.util.List;
import java.util.Set;

/** 标准化 9 类指标名称常量（对齐 V1__init.sql 与 proto/cma/node/v1/node.proto） */
public final class MetricNames {

    public static final String CPU = "cpu";
    public static final String MEM = "mem";
    public static final String DISK_IOPS_R = "disk_iops_r";
    public static final String DISK_IOPS_W = "disk_iops_w";
    public static final String DISK_BPS_R = "disk_bps_r";
    public static final String DISK_BPS_W = "disk_bps_w";
    public static final String DISK_USED = "disk_used";
    public static final String NET_RX = "net_rx";
    public static final String NET_TX = "net_tx";

    /** 稳定的展示/接口顺序 */
    public static final List<String> ORDERED = List.of(
            CPU, MEM, DISK_USED, DISK_IOPS_R, DISK_IOPS_W, DISK_BPS_R, DISK_BPS_W, NET_RX, NET_TX);

    public static final Set<String> ALL = Set.copyOf(ORDERED);

    private MetricNames() {}

    public static boolean isValid(String metric) {
        return metric != null && ALL.contains(metric);
    }
}
