package com.cma.common;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageQueryTest {

    @Test
    void defaults() {
        PageQuery q = new PageQuery(null, null, " ");
        assertEquals(1, q.page());
        assertEquals(PageQuery.DEFAULT_SIZE, q.size());
        assertEquals(null, q.sort());
        assertEquals(0, q.offset());
        assertTrue(q.sortField().isEmpty());
        assertTrue(q.sortAscending());
    }

    @Test
    void offsetAndSort() {
        PageQuery q = PageQuery.of(3, 50, "createdAt,DESC");
        assertEquals(100, q.offset());
        assertEquals("createdAt", q.sortField().orElseThrow());
        assertFalse(q.sortAscending());
        assertTrue(PageQuery.of(1, 10, "name").sortAscending());
    }

    @Test
    void rejectsOutOfRange() {
        assertViolation(() -> PageQuery.of(0, 10, null), "page");
        assertViolation(() -> PageQuery.of(1, 101, null), "size");
        assertViolation(() -> PageQuery.of(1, 0, null), "size");
    }

    @Test
    void rejectsUnsafeSort() {
        assertViolation(() -> PageQuery.of(1, 10, "name;drop table x"), "sort");
        assertViolation(() -> PageQuery.of(1, 10, "name,up"), "sort");
    }

    @Test
    void pageResultCopiesItems() {
        PageResult<String> r = PageResult.of(List.of("a", "b"), 12, PageQuery.of(2, 2, null));
        assertEquals(List.of("a", "b"), r.items());
        assertEquals(12, r.total());
        assertEquals(2, r.page());
        assertEquals(2, r.size());
        assertEquals(List.of(), new PageResult<String>(null, 0, 1, 20).items());
    }

    private static void assertViolation(Runnable call, String field) {
        BizException e = assertThrows(BizException.class, call::run);
        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
        List<?> data = (List<?>) e.data();
        assertEquals(field, ((FieldViolation) data.get(0)).field());
    }
}
