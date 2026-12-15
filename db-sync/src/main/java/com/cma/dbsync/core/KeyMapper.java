package com.cma.dbsync.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Maps primary key columns (in configured order) from row/key maps in a case-insensitive way. */
public final class KeyMapper {

    private KeyMapper() {
    }

    public static LinkedHashMap<String, Object> extract(List<String> primaryKeyColumns, Map<String, Object> source) {
        if (source == null) {
            throw new IllegalArgumentException("source map is null while extracting primary key " + primaryKeyColumns);
        }
        LinkedHashMap<String, Object> key = new LinkedHashMap<>();
        for (String pk : primaryKeyColumns) {
            String actual = findKey(source, pk);
            if (actual == null) {
                throw new IllegalArgumentException("missing primary key column '" + pk + "' in change event");
            }
            Object value = source.get(actual);
            if (value == null) {
                throw new IllegalArgumentException("primary key column '" + pk + "' is null in change event");
            }
            key.put(pk, value);
        }
        return key;
    }

    public static String findKey(Map<String, Object> source, String column) {
        if (source.containsKey(column)) {
            return column;
        }
        for (String k : source.keySet()) {
            if (k.equalsIgnoreCase(column)) {
                return k;
            }
        }
        return null;
    }
}
