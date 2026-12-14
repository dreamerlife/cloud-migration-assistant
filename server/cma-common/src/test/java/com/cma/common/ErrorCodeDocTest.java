package com.cma.common;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** ErrorCode 与 docs/api/errors.md 第 2 节的表格必须一致 */
class ErrorCodeDocTest {

    private static final Pattern ROW = Pattern.compile(
            "^\\|\\s*(\\d+)\\s*\\|\\s*(\\d{3})\\s*\\|\\s*`([A-Z_]+)`\\s*\\|\\s*([^|]+?)\\s*\\|.*$");

    @Test
    void enumMatchesDocument() throws IOException {
        Map<Integer, String> documented = new LinkedHashMap<>();
        for (String line : Files.readAllLines(locate())) {
            Matcher m = ROW.matcher(line);
            if (m.matches()) {
                documented.put(Integer.parseInt(m.group(1)), m.group(2) + " " + m.group(3) + " " + m.group(4));
            }
        }
        Map<Integer, String> declared = Arrays.stream(ErrorCode.values()).collect(Collectors.toMap(
                ErrorCode::code, c -> c.httpStatus() + " " + c.name() + " " + c.message(), (a, b) -> a, LinkedHashMap::new));
        assertEquals(declared, documented);
    }

    @Test
    void unknownCodeFallsBackToInternalError() {
        assertEquals(ErrorCode.INTERNAL_ERROR, ErrorCode.of(12345));
        assertEquals(ErrorCode.NOT_FOUND, ErrorCode.of(40401));
    }

    private static Path locate() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path doc = dir.resolve("docs/api/errors.md");
            if (Files.exists(doc)) {
                return doc;
            }
            dir = dir.getParent();
        }
        assertNotNull(dir, "docs/api/errors.md not found from " + Path.of("").toAbsolutePath());
        return null;
    }
}
