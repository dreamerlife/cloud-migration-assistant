package com.cma.perf.app;

import com.cma.common.TenantContext;
import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricGapRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MetricGapServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();

    @Mock
    private MetricGapRepository repository;
    @Mock
    private PlatformTransactionManager transactionManager;

    @Test
    void detectsPersistsAndQueriesWithinTenantContext() {
        Instant start = Instant.parse("2026-12-20T10:00:00Z");
        Instant end = start.plus(Duration.ofHours(2));
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(status);
        when(repository.findDistinctTimestamps(TENANT, HOST, start, end))
                .thenReturn(List.of(start, end));
        AtomicReference<String> tenantDuringReplace = new AtomicReference<>();
        AtomicReference<List<MetricGap>> replaced = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            tenantDuringReplace.set(TenantContext.tenantId());
            replaced.set(new ArrayList<>(invocation.getArgument(5)));
            return null;
        }).when(repository).replaceGaps(org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(PROJECT),
                org.mockito.ArgumentMatchers.eq(HOST), org.mockito.ArgumentMatchers.eq(start),
                org.mockito.ArgumentMatchers.eq(end), any());

        MetricGap expected = new MetricGap(UUID.randomUUID(), TENANT, PROJECT, HOST, start, end);
        when(repository.findByHost(TENANT, PROJECT, HOST, start, end)).thenReturn(List.of(expected));

        MetricGapService service = new MetricGapService(repository, transactionManager);
        List<MetricGap> gaps = service.detectAndPersistForHost(TENANT, PROJECT, HOST, start, end);

        assertEquals(1, gaps.size());
        assertEquals(start, gaps.get(0).startTs());
        assertEquals(end, gaps.get(0).endTs());
        assertEquals(TENANT.toString(), tenantDuringReplace.get());
        assertEquals(1, replaced.get().size());
        assertNull(TenantContext.tenantId());
        verify(transactionManager).commit(status);

        assertEquals(List.of(expected), service.findByHost(TENANT, PROJECT, HOST, start, end));
    }

    @Test
    void rollsBackTransactionWhenRepositoryFails() {
        Instant start = Instant.parse("2026-12-20T10:00:00Z");
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(status);
        when(repository.findDistinctTimestamps(TENANT, HOST, start, start)).thenReturn(List.of());
        org.mockito.Mockito.doThrow(new IllegalStateException("db error"))
                .when(repository).replaceGaps(org.mockito.ArgumentMatchers.eq(TENANT),
                        org.mockito.ArgumentMatchers.eq(PROJECT), org.mockito.ArgumentMatchers.eq(HOST),
                        org.mockito.ArgumentMatchers.eq(start), org.mockito.ArgumentMatchers.eq(start), any());

        MetricGapService service = new MetricGapService(repository, transactionManager);
        assertThrows(IllegalStateException.class,
                () -> service.detectAndPersistForHost(TENANT, PROJECT, HOST, start, start));
        verify(transactionManager).rollback(status);
        assertNull(TenantContext.tenantId());
    }
}
