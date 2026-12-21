package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.InventoryImportModels.BucketImportRow;
import com.cma.discovery.domain.InventoryImportModels.InventoryRow;
import com.cma.discovery.domain.InventoryImportModels.ParsedInventory;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class InventoryFileParser {

    public static final int MAX_ROWS = 2000;
    public static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final Set<String> VALID_ENVS = Set.of("生产", "测试", "开发");
    private static final Pattern IPV4 = Pattern.compile(
            "^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$");

    public static ParsedInventory parse(String filename, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw invalid("上传文件为空");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw invalid("上传文件超过 10MB 限制");
        }
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xlsx")) {
            return parseXlsx(bytes);
        }
        if (lower.endsWith(".csv")) {
            return parseCsv(bytes);
        }
        throw invalid("仅支持 .xlsx 或 .csv 格式");
    }

    private static ParsedInventory parseCsv(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        List<List<String>> rows = splitCsvLines(text);
        if (rows.isEmpty()) {
            throw invalid("CSV 文件为空");
        }
        if (isBucketHeader(rows.get(0))) {
            List<BucketImportRow> bucketRows = parseBucketRows(rows);
            if (bucketRows.isEmpty()) {
                throw invalid("未解析到有效数据行");
            }
            return new ParsedInventory(List.of(), bucketRows);
        }
        List<InventoryRow> hostRows = parseHostRows(rows);
        if (hostRows.isEmpty()) {
            throw invalid("未解析到有效数据行");
        }
        return new ParsedInventory(hostRows, List.of());
    }

    private static ParsedInventory parseXlsx(byte[] bytes) {
        DataFormatter formatter = new DataFormatter();
        List<InventoryRow> hostRows = new ArrayList<>();
        List<BucketImportRow> bucketRows = new ArrayList<>();
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (wb.getNumberOfSheets() == 0) {
                throw invalid("Excel 文件不含工作表");
            }
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                Sheet sheet = wb.getSheetAt(i);
                if (sheet == null || sheet.getLastRowNum() < 0) {
                    continue;
                }
                if (sheet.getLastRowNum() > MAX_ROWS + 5) {
                    throw invalid("资产清单超过 " + MAX_ROWS + " 行");
                }
                List<List<String>> table = readSheet(sheet, formatter);
                if (table.isEmpty()) {
                    continue;
                }
                String name = sheet.getSheetName() == null ? "" : sheet.getSheetName();
                if (name.contains("桶") || isBucketHeader(table.get(0))) {
                    bucketRows.addAll(parseBucketRows(table));
                } else if (i == 0 || isHostHeader(table.get(0))) {
                    hostRows.addAll(parseHostRows(table));
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw invalid("Excel 解析失败: " + e.getMessage());
        }
        if (hostRows.size() + bucketRows.size() > MAX_ROWS) {
            throw invalid("资产清单超过 " + MAX_ROWS + " 行");
        }
        if (hostRows.isEmpty() && bucketRows.isEmpty()) {
            throw invalid("未解析到有效数据行");
        }
        return new ParsedInventory(hostRows, bucketRows);
    }

    private static List<List<String>> readSheet(Sheet sheet, DataFormatter formatter) {
        List<List<String>> rows = new ArrayList<>();
        int last = sheet.getLastRowNum();
        for (int r = 0; r <= last; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            short lastCell = row.getLastCellNum();
            if (lastCell <= 0) {
                continue;
            }
            List<String> cols = new ArrayList<>();
            boolean any = false;
            for (int c = 0; c < Math.min(lastCell, 32); c++) {
                Cell cell = row.getCell(c);
                String val = cell == null ? "" : sanitizeFormula(formatter.formatCellValue(cell).trim());
                if (!val.isEmpty()) {
                    any = true;
                }
                cols.add(val);
            }
            if (any) {
                rows.add(cols);
            }
        }
        return rows;
    }

    private static boolean isHostHeader(List<String> header) {
        for (String h : header) {
            String t = h.trim().toLowerCase(Locale.ROOT);
            if ("ip".equals(t) || "主机名".equals(t)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBucketHeader(List<String> header) {
        for (String h : header) {
            String t = h.trim();
            if ("桶名称".equals(t) || "bucket".equalsIgnoreCase(t)) {
                return true;
            }
        }
        return false;
    }

    private static List<InventoryRow> parseHostRows(List<List<String>> rows) {
        Map<String, Integer> idx = headerIndex(rows.get(0));
        Integer ipIdx = findCol(idx, "ip", "ipv4");
        Integer hostIdx = findCol(idx, "主机名", "hostname");
        if (ipIdx == null && hostIdx == null) {
            throw invalid("缺少必填列：IP 或 主机名");
        }
        Integer appIdx = findCol(idx, "所属应用", "应用", "app");
        Integer ownerIdx = findCol(idx, "业务负责人", "负责人", "owner");
        Integer envIdx = findCol(idx, "环境", "env");
        Integer remarkIdx = findCol(idx, "备注", "remark");

        if (rows.size() - 1 > MAX_ROWS) {
            throw invalid("资产清单超过 " + MAX_ROWS + " 行");
        }
        List<InventoryRow> out = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> cols = rows.get(i);
            String ip = getCol(cols, ipIdx);
            String hostname = getCol(cols, hostIdx);
            if (ip.isEmpty() && hostname.isEmpty()) {
                throw invalid("第 " + (i + 1) + " 行 IP 与主机名不能同时为空");
            }
            if (!ip.isEmpty() && !IPV4.matcher(ip).matches()) {
                throw invalid("第 " + (i + 1) + " 行 IPv4 格式非法: " + ip);
            }
            String env = getCol(cols, envIdx);
            if (!env.isEmpty() && !VALID_ENVS.contains(env)) {
                throw invalid("第 " + (i + 1) + " 行环境值非法（仅允许生产/测试/开发）: " + env);
            }
            out.add(new InventoryRow(i + 1, ip, hostname, getCol(cols, appIdx), getCol(cols, ownerIdx), env, getCol(cols, remarkIdx)));
        }
        return out;
    }

    private static List<BucketImportRow> parseBucketRows(List<List<String>> rows) {
        Map<String, Integer> idx = headerIndex(rows.get(0));
        Integer providerIdx = findCol(idx, "厂商", "provider");
        Integer regionIdx = findCol(idx, "地域", "region");
        Integer nameIdx = findCol(idx, "桶名称", "bucket", "bucket_name");
        if (nameIdx == null) {
            throw invalid("对象存储桶表缺少必填列：桶名称");
        }
        Integer countIdx = findCol(idx, "对象数", "object_count");
        Integer sizeIdx = findCol(idx, "容量(字节)", "容量", "size_bytes");
        Integer classIdx = findCol(idx, "存储类型", "storage_class");

        if (rows.size() - 1 > MAX_ROWS) {
            throw invalid("对象存储桶清单超过 " + MAX_ROWS + " 行");
        }
        List<BucketImportRow> out = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> cols = rows.get(i);
            String name = getCol(cols, nameIdx);
            if (name.isEmpty()) {
                continue;
            }
            out.add(new BucketImportRow(
                    i + 1,
                    getCol(cols, providerIdx).toLowerCase(Locale.ROOT),
                    getCol(cols, regionIdx),
                    name,
                    parseLongOrNull(getCol(cols, countIdx), i + 1, "对象数"),
                    parseLongOrNull(getCol(cols, sizeIdx), i + 1, "容量(字节)"),
                    getCol(cols, classIdx)
            ));
        }
        return out;
    }

    private static Long parseLongOrNull(String val, int rowNum, String col) {
        if (val == null || val.isEmpty()) {
            return null;
        }
        try {
            long n = Long.parseLong(val.replace(",", ""));
            if (n < 0) {
                throw invalid("第 " + rowNum + " 行" + col + "不能为负数");
            }
            return n;
        } catch (NumberFormatException e) {
            throw invalid("第 " + rowNum + " 行" + col + "不是有效整数: " + val);
        }
    }

    public static String sanitizeFormula(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        char first = s.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + s;
        }
        return s;
    }

    private static Map<String, Integer> headerIndex(List<String> header) {
        Map<String, Integer> map = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String key = header.get(i).trim().toLowerCase(Locale.ROOT);
            if (!key.isEmpty()) {
                map.putIfAbsent(key, i);
            }
        }
        return map;
    }

    private static Integer findCol(Map<String, Integer> map, String... candidates) {
        for (String c : candidates) {
            Integer i = map.get(c.toLowerCase(Locale.ROOT));
            if (i != null) {
                return i;
            }
        }
        return null;
    }

    private static String getCol(List<String> cols, Integer idx) {
        if (idx == null || idx < 0 || idx >= cols.size()) {
            return "";
        }
        return sanitizeFormula(cols.get(idx).trim());
    }

    private static List<List<String>> splitCsvLines(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> current = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == ',') {
                    current.add(field.toString().trim());
                    field.setLength(0);
                } else if (ch == '\n') {
                    current.add(field.toString().trim());
                    field.setLength(0);
                    if (current.stream().anyMatch(s -> !s.isEmpty())) {
                        rows.add(current);
                    }
                    current = new ArrayList<>();
                } else if (ch != '\r') {
                    field.append(ch);
                }
            }
        }
        if (field.length() > 0 || !current.isEmpty()) {
            current.add(field.toString().trim());
            if (current.stream().anyMatch(s -> !s.isEmpty())) {
                rows.add(current);
            }
        }
        return rows;
    }

    private static BizException invalid(String msg) {
        return new BizException(ErrorCode.INVALID_INVENTORY, msg);
    }

    private InventoryFileParser() {}
}
