package com.cma.dbsync.spec;

/** Minimal JDBC URL parser extracting host, port and database name. */
public record JdbcUrl(String host, int port, String database) {

    public static JdbcUrl parse(String jdbcUrl, DatabaseType type) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("JDBC URL is required");
        }
        String prefix = switch (type) {
            case MYSQL -> "jdbc:mysql://";
            case POSTGRESQL -> "jdbc:postgresql://";
        };
        String url = jdbcUrl.trim();
        if (!url.startsWith(prefix)) {
            throw new IllegalArgumentException("JDBC URL must start with " + prefix + " for " + type + ": " + jdbcUrl);
        }
        String rest = url.substring(prefix.length());
        int query = rest.indexOf('?');
        if (query >= 0) {
            rest = rest.substring(0, query);
        }
        int slash = rest.indexOf('/');
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        String database = slash >= 0 ? rest.substring(slash + 1) : "";
        int semi = database.indexOf(';');
        if (semi >= 0) {
            database = database.substring(0, semi);
        }
        if (authority.isBlank() || database.isBlank()) {
            throw new IllegalArgumentException("JDBC URL must include host and database: " + jdbcUrl);
        }
        if (authority.contains("@")) {
            throw new IllegalArgumentException("JDBC URL userinfo is not supported: " + jdbcUrl);
        }
        String host;
        int port = type.defaultPort();
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) {
                throw new IllegalArgumentException("invalid IPv6 host in JDBC URL: " + jdbcUrl);
            }
            host = authority.substring(1, close);
            if (close + 1 < authority.length()) {
                if (authority.charAt(close + 1) != ':') {
                    throw new IllegalArgumentException("invalid JDBC URL authority: " + authority);
                }
                port = parsePort(authority.substring(close + 2), jdbcUrl);
            }
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon >= 0) {
                host = authority.substring(0, colon);
                port = parsePort(authority.substring(colon + 1), jdbcUrl);
            } else {
                host = authority;
            }
        }
        if (host.isBlank()) {
            throw new IllegalArgumentException("JDBC URL host is empty: " + jdbcUrl);
        }
        return new JdbcUrl(host, port, database);
    }

    private static int parsePort(String text, String jdbcUrl) {
        try {
            int port = Integer.parseInt(text);
            if (port <= 0 || port > 65535) {
                throw new NumberFormatException("out of range");
            }
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid port in JDBC URL: " + jdbcUrl);
        }
    }
}
