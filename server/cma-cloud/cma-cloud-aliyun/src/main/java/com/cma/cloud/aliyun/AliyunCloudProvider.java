package com.cma.cloud.aliyun;

import com.cma.cloud.api.AbstractCloudProvider;
import com.cma.cloud.api.DiskTier;
import com.cma.cloud.api.Family;
import com.cma.cloud.api.ProductType;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 阿里云适配插件。映射数据对应 PRD 3.5.2，发布前与官方产品目录逐项核对。 */
@Component
public class AliyunCloudProvider extends AbstractCloudProvider {

    @Override
    public String code() { return "aliyun"; }

    @Override
    public String displayName() { return "阿里云"; }

    @Override
    protected Map<Family, String> families() {
        return Map.of(Family.COMPUTE, "c7", Family.GENERAL, "g7", Family.MEMORY, "r7");
    }

    @Override
    protected Map<DiskTier, String> disks() {
        return Map.of(DiskTier.BASIC, "ESSD Entry", DiskTier.PERFORMANCE, "ESSD PL1", DiskTier.EXTREME, "ESSD PL2");
    }

    @Override
    protected Map<ProductType, String> products() {
        return Map.ofEntries(
                Map.entry(ProductType.FILE_STORAGE, "NAS"),
                Map.entry(ProductType.OBJECT_STORAGE, "OSS"),
                Map.entry(ProductType.LOAD_BALANCER, "ALB / CLB"),
                Map.entry(ProductType.PUBLIC_IP, "EIP"),
                Map.entry(ProductType.DNS, "云解析 DNS"),
                Map.entry(ProductType.CERTIFICATE, "数字证书管理服务"),
                Map.entry(ProductType.DB_MYSQL, "RDS MySQL"),
                Map.entry(ProductType.DB_POSTGRESQL, "RDS PostgreSQL"),
                Map.entry(ProductType.DB_REDIS, "云数据库 Tair（兼容 Redis）"));
    }

    @Override
    public String mapInstance(Family f, int vcpu, int memGb) {
        return "ecs." + families().get(f) + "." + size(vcpu);
    }
}
