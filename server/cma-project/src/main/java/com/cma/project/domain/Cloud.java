package com.cma.project.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;

import java.util.Locale;

/** 目标云（PJ-01）：一期支持四家云，库中存小写编码 */
public enum Cloud {

    ALIYUN("aliyun", "阿里云"),
    HUAWEI("huawei", "华为云"),
    TENCENT("tencent", "腾讯云"),
    CTYUN("ctyun", "天翼云");

    private final String code;
    private final String label;

    Cloud(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 库中存储的编码 */
    public String code() { return code; }

    /** 界面展示名称 */
    public String label() { return label; }

    /** 按编码解析（大小写不敏感）；不支持的编码返回 40001 */
    public static Cloud fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "目标云不能为空");
        }
        String normalized = code.trim().toLowerCase(Locale.ROOT);
        for (Cloud cloud : values()) {
            if (cloud.code.equals(normalized)) {
                return cloud;
            }
        }
        throw new BizException(ErrorCode.BAD_REQUEST, "不支持的目标云：" + code);
    }
}
