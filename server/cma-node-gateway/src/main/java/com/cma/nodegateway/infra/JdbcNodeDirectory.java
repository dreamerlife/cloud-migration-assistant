package com.cma.nodegateway.infra;

import com.cma.nodegateway.domain.NodeDirectory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 节点目录（任务 #14）。表不启用行级安全：握手鉴权时还没有租户上下文，
 * 只能靠它把 node_id 解析成 tenant_id；写入同样显式带租户。
 */
@Repository
public class JdbcNodeDirectory implements NodeDirectory {

    private final JdbcTemplate jdbc;

    public JdbcNodeDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void register(UUID nodeId, UUID tenantId) {
        jdbc.update("insert into node_directory (node_id, tenant_id) values (?, ?)"
                + " on conflict (node_id) do nothing", nodeId, tenantId);
    }

    @Override
    public Optional<UUID> findTenantId(UUID nodeId) {
        List<UUID> rows = jdbc.query("select tenant_id from node_directory where node_id = ?",
                (rs, rowNum) -> rs.getObject("tenant_id", UUID.class), nodeId);
        return rows.stream().findFirst();
    }

    @Override
    public List<UUID> listTenantIds() {
        return jdbc.query("select distinct tenant_id from node_directory",
                (rs, rowNum) -> rs.getObject("tenant_id", UUID.class));
    }
}
