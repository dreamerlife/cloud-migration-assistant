package com.cma.common;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

import java.util.List;
import java.util.Optional;

/**
 * 分页参数：{@code page} 从 1 开始，{@code size} ≤ 100，{@code sort=field,asc|desc}（docs/api/README.md）。
 * 控制器中以 {@code @Valid PageQuery q} 接收；缺省值在构造时补齐，越界由校验返回 40001。
 */
public record PageQuery(
        @Min(value = 1, message = "最小为 1") Integer page,
        @Min(value = 1, message = "最小为 1") @Max(value = 100, message = "最大为 100") Integer size,
        @Pattern(regexp = PageQuery.SORT_PATTERN, message = "格式应为 字段,asc 或 字段,desc") String sort) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    /** 字段名只允许字母、数字、下划线，避免拼接排序时注入 */
    public static final String SORT_PATTERN = "^[A-Za-z][A-Za-z0-9_]{0,63}(,(asc|desc|ASC|DESC))?$";

    public PageQuery {
        page = page == null ? 1 : page;
        size = size == null ? DEFAULT_SIZE : size;
        sort = sort == null || sort.isBlank() ? null : sort.trim();
    }

    /** 非 Web 入口使用：越界时直接抛 40001 */
    public static PageQuery of(int page, int size, String sort) {
        PageQuery q = new PageQuery(page, size, sort);
        if (q.page < 1) {
            throw invalid("page", "最小为 1");
        }
        if (q.size < 1 || q.size > MAX_SIZE) {
            throw invalid("size", "范围为 1 ~ " + MAX_SIZE);
        }
        if (q.sort != null && !q.sort.matches(SORT_PATTERN)) {
            throw invalid("sort", "格式应为 字段,asc 或 字段,desc");
        }
        return q;
    }

    public long offset() { return (long) (page - 1) * size; }

    public Optional<String> sortField() {
        return Optional.ofNullable(sort).map(s -> s.split(",", 2)[0]);
    }

    /** 未指定方向时为升序 */
    public boolean sortAscending() {
        return sort == null || !sort.toLowerCase().endsWith(",desc");
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, null, List.of(new FieldViolation(field, message)));
    }
}
