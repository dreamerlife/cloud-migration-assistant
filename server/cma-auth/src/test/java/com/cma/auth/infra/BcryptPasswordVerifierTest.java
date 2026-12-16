package com.cma.auth.infra;

import com.cma.auth.domain.PasswordVerifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BCrypt 密码校验 */
class BcryptPasswordVerifierTest {

    private final BcryptPasswordVerifier verifier = new BcryptPasswordVerifier();

    @Test
    void matchesHashedPassword() {
        String hash = verifier.encode("correct-horse");
        assertTrue(verifier.matches("correct-horse", hash));
        assertFalse(verifier.matches("wrong", hash));
    }

    @Test
    void hashIsSalted() {
        assertNotEquals(verifier.encode("same"), verifier.encode("same"));
    }

    @Test
    void rejectsMissingInput() {
        assertFalse(verifier.matches(null, "$2a$10$abcdefghijklmnopqrstuv"));
        assertFalse(verifier.matches("secret", null));
        assertFalse(verifier.matches("secret", "  "));
    }

    @Test
    void implementsDomainPort() {
        PasswordVerifier port = verifier;
        assertTrue(port.matches("correct-horse", verifier.encode("correct-horse")));
    }
}
