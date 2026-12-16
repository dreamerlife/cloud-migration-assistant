package com.cma.auth.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.UUID;

/**
 * 从请求中解析项目标识（T1-03）：依次取路径变量 {@code projectId}、查询参数 {@code projectId}、
 * 请求头 {@code X-Project-Id}；都取不到返回 null，格式非法抛 40001。
 */
final class ProjectIdResolver {

    static final String PROJECT_ID_PARAM = "projectId";
    static final String PROJECT_ID_HEADER = "X-Project-Id";

    private ProjectIdResolver() {}

    static UUID resolve(HttpServletRequest request) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?, ?> map && map.get(PROJECT_ID_PARAM) != null) {
            return parse(map.get(PROJECT_ID_PARAM).toString());
        }
        String fromParam = request.getParameter(PROJECT_ID_PARAM);
        if (fromParam != null && !fromParam.isBlank()) {
            return parse(fromParam);
        }
        String fromHeader = request.getHeader(PROJECT_ID_HEADER);
        if (fromHeader != null && !fromHeader.isBlank()) {
            return parse(fromHeader);
        }
        return null;
    }

    private static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "项目标识格式不正确");
        }
    }
}
