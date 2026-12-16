package com.cma.platform.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 字符串数组类型处理器：写入用 createArrayOf，读取兼容驱动返回的数组类型 */
@ExtendWith(MockitoExtension.class)
class StringArrayTypeHandlerTest {

    private final StringArrayTypeHandler handler = new StringArrayTypeHandler();

    @Mock
    private PreparedStatement statement;
    @Mock
    private Connection connection;
    @Mock
    private ResultSet resultSet;
    @Mock
    private Array array;

    @Test
    void writesArrayParameter() throws Exception {
        when(statement.getConnection()).thenReturn(connection);
        when(connection.createArrayOf(eq("varchar"), any())).thenReturn(array);

        handler.setNonNullParameter(statement, 1, new String[]{"aliyun", "ctyun"}, null);

        verify(connection).createArrayOf("varchar", new String[]{"aliyun", "ctyun"});
        verify(statement).setArray(1, array);
    }

    @Test
    void readsStringArray() throws Exception {
        when(resultSet.getArray("clouds")).thenReturn(array);
        when(array.getArray()).thenReturn(new String[]{"aliyun"});

        assertArrayEquals(new String[]{"aliyun"}, handler.getNullableResult(resultSet, "clouds"));
    }

    @Test
    void readsObjectArray() throws Exception {
        when(resultSet.getArray(1)).thenReturn(array);
        when(array.getArray()).thenReturn(new Object[]{"aliyun", null});

        assertArrayEquals(new String[]{"aliyun", null}, handler.getNullableResult(resultSet, 1));
    }

    @Test
    void readsNull() throws Exception {
        when(resultSet.getArray("clouds")).thenReturn(null);

        assertNull(handler.getNullableResult(resultSet, "clouds"));
    }
}
