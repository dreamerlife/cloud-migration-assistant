package com.cma.auth.infra;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.cma.auth.domain.AuthUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 账号仓储：实体映射与更新条件 */
@ExtendWith(MockitoExtension.class)
class MyBatisUserAccountRepositoryTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final Instant LOCKED_UNTIL = Instant.parse("2026-12-16T00:15:00Z");

    @Mock
    private AppUserMapper mapper;

    private static AppUserEntity entity() {
        AppUserEntity entity = new AppUserEntity();
        entity.setId(USER_ID);
        entity.setTenantId(TENANT_ID);
        entity.setEmail("user@example.com");
        entity.setName("张三");
        entity.setPasswordHash("$2a$10$hash");
        entity.setFailedAttempts(3);
        entity.setLockedUntil(LOCKED_UNTIL);
        entity.setAdminLevel("TENANT_ADMIN");
        return entity;
    }

    @Test
    void findByEmailMapsEntities() {
        when(mapper.selectList(any())).thenReturn(List.of(entity()));
        MyBatisUserAccountRepository repository = new MyBatisUserAccountRepository(mapper);

        List<AuthUser> users = repository.findByEmail("user@example.com");

        assertEquals(1, users.size());
        AuthUser user = users.get(0);
        assertEquals(USER_ID, user.id());
        assertEquals(TENANT_ID, user.tenantId());
        assertEquals("user@example.com", user.email());
        assertEquals("张三", user.name());
        assertEquals("$2a$10$hash", user.passwordHash());
        assertEquals(3, user.failedAttempts());
        assertEquals(LOCKED_UNTIL, user.lockedUntil());
        assertEquals(com.cma.common.AdminLevel.TENANT_ADMIN, user.adminLevel());
    }

    @Test
    void findByIdFiltersByTenant() {
        when(mapper.selectList(any())).thenReturn(List.of(entity()));
        MyBatisUserAccountRepository repository = new MyBatisUserAccountRepository(mapper);

        Optional<AuthUser> user = repository.findById(USER_ID, TENANT_ID);

        assertTrue(user.isPresent());
        ArgumentCaptor<Wrapper<AppUserEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("id"), sql);
        assertTrue(sql.contains("tenant_id"), sql);
    }

    @Test
    void findByIdReturnsEmptyWhenMissing() {
        when(mapper.selectList(any())).thenReturn(List.of());
        MyBatisUserAccountRepository repository = new MyBatisUserAccountRepository(mapper);

        assertTrue(repository.findById(USER_ID, TENANT_ID).isEmpty());
    }

    @Test
    void recordFailureUpdatesAttemptsAndLock() {
        MyBatisUserAccountRepository repository = new MyBatisUserAccountRepository(mapper);

        repository.recordFailure(USER_ID, 4, LOCKED_UNTIL);

        ArgumentCaptor<Wrapper<AppUserEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("failed_attempts"), sqlSet);
        assertTrue(sqlSet.contains("locked_until"), sqlSet);
        assertTrue(captor.getValue().getSqlSegment().contains("id"));
    }

    @Test
    void resetFailuresClearsAttemptsAndLock() {
        MyBatisUserAccountRepository repository = new MyBatisUserAccountRepository(mapper);

        repository.resetFailures(USER_ID);

        ArgumentCaptor<Wrapper<AppUserEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("failed_attempts"), sqlSet);
        assertTrue(sqlSet.contains("locked_until"), sqlSet);
        assertTrue(captor.getValue().getSqlSegment().contains("id"));
    }
}
