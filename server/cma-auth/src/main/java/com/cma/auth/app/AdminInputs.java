package com.cma.auth.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import java.util.List;
import java.util.Locale;

/** 平台/租户管理员账号开通的输入校验（应用层共用，保证错误码与字段错误一致） */
final class AdminInputs {

    private AdminInputs() {}

    static String email(String raw, String field) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            throw invalid(field, "不能为空");
        }
        try {
            InternetAddress address = new InternetAddress(value, true);
            address.validate();
            if (value.length() > 255 || !address.getAddress().equals(value) || address.isGroup()) {
                throw invalid(field, "格式不正确");
            }
        } catch (AddressException e) {
            throw invalid(field, "格式不正确");
        }
        return value;
    }

    static String requiredName(String raw, String field, int maxLength) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw invalid(field, "不能为空");
        }
        if (value.length() > maxLength) {
            throw invalid(field, "长度不能超过 " + maxLength + " 位");
        }
        return value;
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }
}
