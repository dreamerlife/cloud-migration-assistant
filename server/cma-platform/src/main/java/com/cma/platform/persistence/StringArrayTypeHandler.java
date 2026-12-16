package com.cma.platform.persistence;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 字符串数组类型处理器（PostgreSQL 的 {@code varchar[]} 列，如 project.clouds）。
 * MyBatis 未内置数组映射，通过 mybatis-plus.type-handlers-package 全局注册。
 */
public class StringArrayTypeHandler extends BaseTypeHandler<String[]> {

    private static final String ELEMENT_TYPE = "varchar";

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String[] parameter, JdbcType jdbcType)
            throws SQLException {
        Connection connection = ps.getConnection();
        ps.setArray(i, connection.createArrayOf(ELEMENT_TYPE, parameter));
    }

    @Override
    public String[] getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return toArray(rs.getArray(columnName));
    }

    @Override
    public String[] getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return toArray(rs.getArray(columnIndex));
    }

    @Override
    public String[] getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return toArray(cs.getArray(columnIndex));
    }

    private static String[] toArray(Array array) throws SQLException {
        if (array == null) {
            return null;
        }
        Object value = array.getArray();
        if (value instanceof String[] strings) {
            return strings;
        }
        Object[] raw = (Object[]) value;
        String[] result = new String[raw.length];
        for (int i = 0; i < raw.length; i++) {
            result[i] = raw[i] == null ? null : raw[i].toString();
        }
        return result;
    }
}
