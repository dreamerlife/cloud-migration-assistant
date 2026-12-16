package com.cma.project.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * 创建与编辑项目的请求体（PJ-01）。
 * 字段级校验在此完成，跨字段规则（结束日期不早于开始日期、目标云取值）在领域层校验。
 *
 * @param name      项目名称
 * @param customer  客户名称
 * @param clouds    目标云编码列表：aliyun / huawei / tencent / ctyun
 * @param startDate 开始日期
 * @param endDate   结束日期
 */
public record ProjectRequest(
        @NotBlank(message = "不能为空") @Size(max = 128, message = "最大为 128") String name,
        @NotBlank(message = "不能为空") @Size(max = 128, message = "最大为 128") String customer,
        @NotNull(message = "不能为空") List<String> clouds,
        @NotNull(message = "不能为空") LocalDate startDate,
        @NotNull(message = "不能为空") LocalDate endDate) {}
