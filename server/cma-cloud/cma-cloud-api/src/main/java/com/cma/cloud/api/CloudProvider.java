package com.cma.cloud.api;

/** 云厂商适配 SPI（架构 6.2）。新增一家云只需新增一个实现模块。 */
public interface CloudProvider {

    /** aliyun / huawei / tencent / ctyun */
    String code();

    String displayName();

    /** 规格族 + vCPU + 内存 → 实例规格名（E-03） */
    String mapInstance(Family family, int vcpu, int memGb);

    /** 云盘档位 → 云盘产品（E-06） */
    String mapDisk(DiskTier tier);

    /** 其他产品映射（PRD 3.5.2） */
    String mapProduct(ProductType type);

    /** 目标云是否提供该操作系统的公共镜像（E-04） */
    boolean imageAvailable(String osName, String osVersion);
}
