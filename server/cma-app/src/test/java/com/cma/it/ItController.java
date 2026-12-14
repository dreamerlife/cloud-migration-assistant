package com.cma.it;

import com.cma.common.ApiResponse;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

/** 仅存在于测试类路径：验证真实上下文中的返回结构、分页与异常处理 */
@RestController
@RequestMapping("/api/v1/_it")
class ItController {

    @GetMapping("/page")
    ApiResponse<PageResult<Integer>> page(@Valid PageQuery q) {
        List<Integer> items = IntStream.range(0, q.size()).map(i -> (int) q.offset() + i).boxed().toList();
        return ApiResponse.ok(PageResult.of(items, 1000, q));
    }

    @GetMapping("/archived")
    ApiResponse<Void> archived() { throw new BizException(ErrorCode.PROJECT_ARCHIVED); }

    @GetMapping("/boom")
    ApiResponse<Void> boom() { throw new IllegalStateException("secret-detail"); }

    @GetMapping("/id")
    ApiResponse<UUID> id() { return ApiResponse.ok(Ids.uuidv7()); }
}
