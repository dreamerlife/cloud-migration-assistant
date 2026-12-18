package com.cma.discovery.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * 中间件与数据库识别类型（T2-09，D-10，PRD 3.2.5）：
 * 10 类统一编码，作为 host_middleware.type 与识别结果的稳定标识。
 */
public enum MiddlewareType {

    NGINX("nginx", "Nginx", Category.WEB),
    APACHE("apache", "Apache HTTP Server", Category.WEB),
    TOMCAT("tomcat", "Tomcat", Category.WEB),
    IIS("iis", "IIS", Category.WEB),
    MYSQL("mysql", "MySQL", Category.DATABASE),
    POSTGRESQL("postgresql", "PostgreSQL", Category.DATABASE),
    REDIS("redis", "Redis", Category.CACHE),
    ORACLE("oracle", "Oracle", Category.DATABASE),
    SQL_SERVER("sql_server", "SQL Server", Category.DATABASE),
    MONGODB("mongodb", "MongoDB", Category.DATABASE);

    public enum Category {
        WEB, CACHE, DATABASE
    }

    private final String code;
    private final String displayName;
    private final Category category;

    MiddlewareType(String code, String displayName, Category category) {
        this.code = code;
        this.displayName = displayName;
        this.category = category;
    }

    public String code() {
        return code;
    }

    public String displayName() {
        return displayName;
    }

    public Category category() {
        return category;
    }

    public static Optional<MiddlewareType> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (MiddlewareType type : values()) {
            if (type.code.equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
