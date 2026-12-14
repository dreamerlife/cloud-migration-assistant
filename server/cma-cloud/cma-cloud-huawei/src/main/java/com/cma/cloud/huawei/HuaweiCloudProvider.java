package com.cma.cloud.huawei;

import com.cma.cloud.api.AbstractCloudProvider;
import com.cma.cloud.api.DiskTier;
import com.cma.cloud.api.Family;
import com.cma.cloud.api.ProductType;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 华为云适配插件。映射数据对应 PRD 3.5.2，发布前与官方产品目录逐项核对。 */
@Component
public class HuaweiCloudProvider extends AbstractCloudProvider {

    @Override
    public String code() { return "huawei"; }

    @Override
    public String displayName() { return "华为云"; }

    @Override
    protected Map<Family, String> families() {
        return Map.of(Family.COMPUTE, "c7", Family.GENERAL, "c7", Family.MEMORY, "m7");
    }

    @Override
    protected Map<DiskTier, String> disks() {
        return Map.of(DiskTier.BASIC, "通用型 SSD", DiskTier.PERFORMANCE, "超高 IO", DiskTier.EXTREME, "极速型 SSD");
    }

    @Override
    protected Map<ProductType, String> products() {
        return Map.ofEntries(
                Map.entry(ProductType.FILE_STORAGE, "SFS"),
                Map.entry(ProductType.OBJECT_STORAGE, "OBS"),
                Map.entry(ProductType.LOAD_BALANCER, "ELB"),
                Map.entry(ProductType.PUBLIC_IP, "EIP"),
                Map.entry(ProductType.DNS, "云解析服务"),
                Map.entry(ProductType.CERTIFICATE, "云证书管理服务"),
                Map.entry(ProductType.DB_MYSQL, "RDS for MySQL"),
                Map.entry(ProductType.DB_POSTGRESQL, "RDS for PostgreSQL"),
                Map.entry(ProductType.DB_REDIS, "分布式缓存服务 DCS"));
    }

    @Override
    public String mapInstance(Family f, int vcpu, int memGb) {
        return families().get(f) + "." + size(vcpu) + "." + (memGb / vcpu);
    }
}
