package com.cma.nodegateway;

import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.Objects;

/** 测试用自签 mTLS 证书（src/test/resources/tls，仅供测试，有效期 10 年）。 */
public final class TestTls {

    private TestTls() {
    }

    public static Path path(String resource) {
        URL url = Objects.requireNonNull(TestTls.class.getClassLoader().getResource(resource),
                "missing test resource: " + resource);
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Path ca() {
        return path("tls/ca.crt");
    }

    public static Path serverCert() {
        return path("tls/server.crt");
    }

    public static Path serverKey() {
        return path("tls/server.key");
    }

    public static Path clientCert() {
        return path("tls/client.crt");
    }

    public static Path clientKey() {
        return path("tls/client.key");
    }
}
