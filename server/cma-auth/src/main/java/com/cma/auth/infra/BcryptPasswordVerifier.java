package com.cma.auth.infra;

import com.cma.auth.domain.PasswordVerifier;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/** BCrypt 密码校验（架构 8）；哈希串保存在 app_user.password_hash */
@Component
public class BcryptPasswordVerifier implements PasswordVerifier {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @Override
    public boolean matches(String rawPassword, String passwordHash) {
        if (rawPassword == null || passwordHash == null || passwordHash.isBlank()) {
            return false;
        }
        return encoder.matches(rawPassword, passwordHash);
    }

    /** 供邀请设置密码与测试造数据使用 */
    @Override
    public String encode(String rawPassword) {
        return encoder.encode(rawPassword);
    }
}
