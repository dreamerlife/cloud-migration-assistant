package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 账号展示名批量只读查询：供其他模块的展示投影使用，不返回密码等敏感字段。 */
@Service
public class AccountDirectoryService {

    private final AdminAccountRepository accounts;

    public AccountDirectoryService(AdminAccountRepository accounts) {
        this.accounts = accounts;
    }

    /** 租户内账号显示名（姓名，缺失时取邮箱）；查不到的不出现在结果中 */
    public Map<UUID, String> displayNames(UUID tenantId, Collection<UUID> userIds) {
        if (tenantId == null || userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        for (AdminAccountRepository.AdminAccount account : accounts.findByIds(tenantId, userIds)) {
            String name = account.name();
            String display = name == null || name.isBlank() ? account.email() : name;
            if (display != null && !display.isBlank()) {
                names.put(account.id(), display);
            }
        }
        return names;
    }
}