package com.cma.cloud.api;

import java.util.Map;
import java.util.Set;

/** 规格名中的尺寸后缀：2/4/8/16/32/64 vCPU */
public abstract class AbstractCloudProvider implements CloudProvider {

    protected static final Map<Integer, String> SIZE = Map.of(
            2, "large", 4, "xlarge", 8, "2xlarge", 16, "4xlarge", 32, "8xlarge", 64, "16xlarge");

    protected abstract Map<Family, String> families();

    protected abstract Map<DiskTier, String> disks();

    protected abstract Map<ProductType, String> products();

    /** 内置镜像目录（按月随插件更新） */
    protected Set<String> images() {
        return Set.of("CentOS 7", "Rocky Linux 8", "Rocky Linux 9", "Ubuntu 20.04", "Ubuntu 22.04", "Ubuntu 24.04",
                "Debian 11", "Debian 12", "Windows Server 2016", "Windows Server 2019", "Windows Server 2022");
    }

    protected String size(int vcpu) {
        String s = SIZE.get(vcpu);
        if (s == null) throw new IllegalArgumentException("unsupported vcpu: " + vcpu);
        return s;
    }

    @Override
    public String mapDisk(DiskTier tier) { return disks().get(tier); }

    @Override
    public String mapProduct(ProductType type) { return products().get(type); }

    @Override
    public boolean imageAvailable(String osName, String osVersion) { return images().contains(osName + " " + osVersion); }
}
