package com.cma.cloud.ctyun;

import com.cma.cloud.api.AbstractCloudProvider;
import com.cma.cloud.api.DiskTier;
import com.cma.cloud.api.Family;
import com.cma.cloud.api.ProductType;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 天翼云适配插件。映射数据对应 PRD 3.5.2，发布前与官方产品目录逐项核对。 */
@Component
public class CtyunCloudProvider extends AbstractCloudProvider {

    @Override
    public String code() { return "ctyun"; }

    @Override
    public String displayName() { return "天翼云"; }

    @Override
    protected Map<Family, String> families() {
        return Map.of(Family.COMPUTE, "c7", Family.GENERAL, "s7", Family.MEMORY, "m7");
    }

    @Override
    protected Map<DiskTier, String> disks() {
        return Map.of(DiskTier.BASIC, "通用型 SSD", DiskTier.PERFORMANCE, "超高 IO", DiskTier.EXTREME, "极速型 SSD");
    }

    @Override
    protected Map<ProductType, String> products() {
        return Map.ofEntries(
                Map.entry(ProductType.FILE_STORAGE, "弹性文件服务"),
                Map.entry(ProductType.OBJECT_STORAGE, "对象存储"),
                Map.entry(ProductType.LOAD_BALANCER, "弹性负载均衡"),
                Map.entry(ProductType.PUBLIC_IP, "弹性 IP"),
                Map.entry(ProductType.DNS, "云解析"),
                Map.entry(ProductType.CERTIFICATE, "证书管理服务"),
                Map.entry(ProductType.DB_MYSQL, "关系型数据库 MySQL 版"),
                Map.entry(ProductType.DB_POSTGRESQL, "关系型数据库 PostgreSQL 版"),
                Map.entry(ProductType.DB_REDIS, "分布式缓存服务 Redis 版"));
    }

    @Override
    public String mapInstance(Family f, int vcpu, int memGb) {
        return families().get(f) + "." + size(vcpu) + "." + (memGb / vcpu);
    }
}
