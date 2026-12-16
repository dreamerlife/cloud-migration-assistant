package com.cma.platform.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.ResultSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

/** UUID 类型处理器：驱动返回 UUID、字符串或空值时都能正确映射 */
@ExtendWith(MockitoExtension.class)
class UuidTypeHandlerTest {

    private static final UUID ID = UUID.fromString("0195e1a2-3b4c-7d5e-8f90-a1b2c3d4e5f6");

    @Mock
    private ResultSet resultSet;

    private final UuidTypeHandler handler = new UuidTypeHandler();

    @Test
    void readsUuidObject() throws Exception {
        when(resultSet.getObject("id")).thenReturn(ID);
        assertEquals(ID, handler.getNullableResult(resultSet, "id"));
    }

    @Test
    void readsUuidText() throws Exception {
        when(resultSet.getObject(1)).thenReturn(ID.toString());
        assertEquals(ID, handler.getNullableResult(resultSet, 1));
    }

    @Test
    void readsNull() throws Exception {
        when(resultSet.getObject("id")).thenReturn(null);
        assertNull(handler.getNullableResult(resultSet, "id"));
    }
}
