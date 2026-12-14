package com.cma.platform.web;

import com.cma.common.ApiResponse;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void bizExceptionUsesCodeAndHttpStatus() throws Exception {
        mvc.perform(get("/t/biz"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40302))
                .andExpect(jsonPath("$.message").value("项目已归档，数据只读"));
    }

    @Test
    void pageDefaults() throws Exception {
        mvc.perform(get("/t/page"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.items").isArray());
    }

    @Test
    void pageSizeOverLimit() throws Exception {
        mvc.perform(get("/t/page").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data[0].field").value("size"));
    }

    @Test
    void pageTypeMismatch() throws Exception {
        mvc.perform(get("/t/page").param("page", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data[0].field").value("page"))
                .andExpect(jsonPath("$.data[0].message").value("格式不正确"));
    }

    @Test
    void unsafeSortRejected() throws Exception {
        mvc.perform(get("/t/page").param("sort", "name;drop"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data[0].field").value("sort"));
    }

    @Test
    void bodyValidation() throws Exception {
        mvc.perform(post("/t/body").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data[0].field").value("name"));
    }

    @Test
    void malformedJson() throws Exception {
        mvc.perform(post("/t/body").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void missingAndMistypedParams() throws Exception {
        mvc.perform(get("/t/param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data[0].field").value("id"));
        mvc.perform(get("/t/param").param("id", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data[0].message").value("格式不正确"));
    }

    @Test
    void unsupportedMethodAndMediaType() throws Exception {
        mvc.perform(delete("/t/page"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(40501));
        mvc.perform(post("/t/body").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(41501));
    }

    @Test
    void unexpectedErrorHidesDetail() throws Exception {
        mvc.perform(get("/t/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(50001))
                .andExpect(jsonPath("$.message").value("服务内部错误"))
                .andExpect(content().string(not(containsString("secret-detail"))));
    }

    record Body(@NotBlank String name) {}

    @RestController
    static class TestController {

        @GetMapping("/t/biz")
        ApiResponse<Void> biz() { throw new BizException(ErrorCode.PROJECT_ARCHIVED); }

        @GetMapping("/t/page")
        ApiResponse<PageResult<String>> page(@Valid PageQuery q) { return ApiResponse.ok(PageResult.of(List.of(), 0, q)); }

        @PostMapping("/t/body")
        ApiResponse<String> body(@Valid @RequestBody Body body) { return ApiResponse.ok(body.name()); }

        @GetMapping("/t/param")
        ApiResponse<UUID> param(@RequestParam UUID id) { return ApiResponse.ok(id); }

        @GetMapping("/t/boom")
        ApiResponse<Void> boom() { throw new IllegalStateException("secret-detail"); }
    }
}
