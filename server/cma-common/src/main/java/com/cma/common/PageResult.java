package com.cma.common;

import java.util.List;

/** 分页返回：data = {items, total, page, size} */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    public PageResult {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static <T> PageResult<T> of(List<T> items, long total, PageQuery query) {
        return new PageResult<>(items, total, query.page(), query.size());
    }
}
