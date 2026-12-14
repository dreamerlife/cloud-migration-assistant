package com.cma.platform.web;

import com.cma.common.ApiResponse;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局异常处理（T0-04）：所有异常转换为 {code, message, data}，HTTP 状态取自 ErrorCode。
 * 认证与鉴权异常由 cma-auth 的处理器优先处理；未预期异常只返回 50001，不向调用方暴露异常信息。
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String INVALID_FORMAT = "格式不正确";

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Object>> biz(BizException e) {
        log.debug("biz error {}: {}", e.code(), e.getMessage());
        return respond(e.errorCode(), e.getMessage(), e.data());
    }

    /** 请求参数与请求体的 Bean Validation 失败（MethodArgumentNotValidException 是其子类） */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<ApiResponse<Object>> bind(BindException e) {
        List<FieldViolation> violations = new ArrayList<>();
        for (FieldError fe : e.getBindingResult().getFieldErrors()) {
            violations.add(new FieldViolation(fe.getField(), fe.isBindingFailure() ? INVALID_FORMAT : fe.getDefaultMessage()));
        }
        e.getBindingResult().getGlobalErrors()
                .forEach(ge -> violations.add(new FieldViolation(ge.getObjectName(), ge.getDefaultMessage())));
        return badRequest(violations);
    }

    /** 方法参数上的约束（如 @Min 标在 @RequestParam 上） */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiResponse<Object>> methodValidation(HandlerMethodValidationException e) {
        List<FieldViolation> violations = new ArrayList<>();
        e.getParameterValidationResults().forEach(result -> {
            String name = result.getMethodParameter().getParameterName();
            result.getResolvableErrors().forEach(err -> violations.add(new FieldViolation(name, err.getDefaultMessage())));
        });
        return badRequest(violations);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Object>> constraint(ConstraintViolationException e) {
        List<FieldViolation> violations = new ArrayList<>();
        for (ConstraintViolation<?> v : e.getConstraintViolations()) {
            String path = v.getPropertyPath().toString();
            violations.add(new FieldViolation(path.substring(path.lastIndexOf('.') + 1), v.getMessage()));
        }
        return badRequest(violations);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Object>> missingParam(MissingServletRequestParameterException e) {
        return badRequest(List.of(new FieldViolation(e.getParameterName(), "不能为空")));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Object>> typeMismatch(MethodArgumentTypeMismatchException e) {
        return badRequest(List.of(new FieldViolation(e.getName(), INVALID_FORMAT)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Object>> unreadable(HttpMessageNotReadableException e) {
        log.debug("unreadable body: {}", e.getMessage());
        return respond(ErrorCode.BAD_REQUEST, "请求体格式错误", null);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResponse<Object>> notFound(Exception e) {
        return respond(ErrorCode.NOT_FOUND, null, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> methodNotAllowed(HttpRequestMethodNotSupportedException e) {
        return respond(ErrorCode.METHOD_NOT_ALLOWED, null, null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
        return respond(ErrorCode.UNSUPPORTED_MEDIA_TYPE, null, null);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Object>> tooLarge(MaxUploadSizeExceededException e) {
        return respond(ErrorCode.PAYLOAD_TOO_LARGE, null, null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> unexpected(Exception e) {
        log.error("unhandled exception", e);
        return respond(ErrorCode.INTERNAL_ERROR, null, null);
    }

    private static ResponseEntity<ApiResponse<Object>> badRequest(List<FieldViolation> violations) {
        return respond(ErrorCode.BAD_REQUEST, null, violations);
    }

    private static ResponseEntity<ApiResponse<Object>> respond(ErrorCode code, String message, Object data) {
        return ResponseEntity.status(code.httpStatus()).body(ApiResponse.fail(code, message, data));
    }
}
