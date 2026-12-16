package com.cma.project.domain;

import com.cma.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 目标云编码解析 */
class CloudTest {

    @Test
    void parsesKnownCodesIgnoringCaseAndSpace() {
        assertEquals(Cloud.ALIYUN, Cloud.fromCode("aliyun"));
        assertEquals(Cloud.HUAWEI, Cloud.fromCode(" Huawei "));
        assertEquals(Cloud.TENCENT, Cloud.fromCode("TENCENT"));
        assertEquals(Cloud.CTYUN, Cloud.fromCode("ctyun"));
    }

    @Test
    void exposesCodeAndLabel() {
        assertEquals("ctyun", Cloud.CTYUN.code());
        assertEquals("天翼云", Cloud.CTYUN.label());
    }

    @Test
    void rejectsUnsupportedCode() {
        BizException e = assertThrows(BizException.class, () -> Cloud.fromCode("aws"));

        assertEquals(40001, e.code());
        assertEquals("不支持的目标云：aws", e.getMessage());
    }

    @Test
    void rejectsBlankCode() {
        assertThrows(BizException.class, () -> Cloud.fromCode(" "));
        assertThrows(BizException.class, () -> Cloud.fromCode(null));
    }
}
