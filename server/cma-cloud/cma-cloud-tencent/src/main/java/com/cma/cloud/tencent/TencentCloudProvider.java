package com.cma.cloud.tencent;

import com.cma.cloud.api.AbstractCloudProvider;
import com.cma.cloud.api.DiskTier;
import com.cma.cloud.api.Family;
import com.cma.cloud.api.ProductType;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 腾讯云适配插件。映射数据对应 PRD 3.5.2，发布前与官方产品目录逐项核对。 */
@Component
public class TencentCloudProvider extends AbstractCloudProvider {

    private static final Map<Integer, String> TX = Map.of(2, "MEDIUM", 4, "LARGE", 8, "2XLARGE", 16, "4XLARGE", 32, "8XLARGE", 64, "16XLARGE");

    @Override
    public String code() { return "tencent"; }

    @Override
    public String displayName() { return "腾讯云"; }

    @Override
    protected Map<Family, String> families() {
        return Map.of(Family.COMPUTE, "S6", Family.GENERAL, "S6", Family.MEMORY, "M6");
    }

    @Override
    protected Map<DiskTier, String> disks() {
        return Map.of(DiskTier.BASIC, "通用型 SSD", DiskTier.PERFORMANCE, "增强型 SSD", DiskTier.EXTREME, "极速型 SSD");
    }

    @Override
    protected Map<ProductType, String> products() {
        return Map.ofEntries(
                Map.entry(ProductType.FILE_STORAGE, "CFS"),
                Map.entry(ProductType.OBJECT_STORAGE, "COS"),
                Map.entry(ProductType.LOAD_BALANCER, "CLB"),
                Map.entry(ProductType.PUBLIC_IP, "EIP"),
                Map.entry(ProductType.DNS, "DNSPod"),
                Map.entry(ProductType.CERTIFICATE, "SSL 证书"),
                Map.entry(ProductType.DB_MYSQL, "TencentDB for MySQL"),
                Map.entry(ProductType.DB_POSTGRESQL, "TencentDB for PostgreSQL"),
                Map.entry(ProductType.DB_REDIS, "TencentDB for Redis"));
    }

    @Override
    public String mapInstance(Family f, int vcpu, int memGb) {
        return families().get(f) + "." + TX.get(vcpu) + memGb;
    }
}
