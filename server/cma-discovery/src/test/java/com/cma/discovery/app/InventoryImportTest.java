package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.InventoryFileParser;
import com.cma.discovery.domain.InventoryImportModels.DiffPayload;
import com.cma.discovery.domain.InventoryImportModels.ExistingHost;
import com.cma.discovery.domain.InventoryImportModels.ParsedInventory;
import com.cma.discovery.domain.InventoryTemplateBuilder;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryImportTest {

    @Test
    void parsesAndDiffsFixture10DiffCsvExactly() throws Exception {
        Path fixture = Path.of("../../deploy/testlab/fixtures/asset-import-10-diff.csv");
        byte[] bytes = Files.readAllBytes(fixture);
        ParsedInventory parsed = InventoryFileParser.parse("asset-import-10-diff.csv", bytes);
        assertEquals(10, parsed.hostRows().size());

        List<ExistingHost> existing = List.of(
                // 4 matched
                new ExistingHost(UUID.randomUUID(), "172.30.0.11", "cma-lab-linux-11", "核心交易", List.of("ssh"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.12", "cma-lab-linux-12", "核心交易", List.of("ssh"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.13", "cma-lab-linux-13", "核心交易", List.of("ssh"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.14", "cma-lab-linux-14", "核心交易", List.of("ssh"), List.of(), "{}"),
                // 4 conflicts (hostname & app_name differ)
                new ExistingHost(UUID.randomUUID(), "172.30.0.15", "collected-15", "核心交易", List.of("agent"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.16", "collected-16", "核心交易", List.of("agent"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.17", "collected-17", "核心交易", List.of("agent"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.18", "collected-18", "核心交易", List.of("agent"), List.of(), "{}"),
                // 2 extra (collected, not in CSV)
                new ExistingHost(UUID.randomUUID(), "172.30.0.91", "extra-91", "监控", List.of("ssh"), List.of(), "{}"),
                new ExistingHost(UUID.randomUUID(), "172.30.0.92", "extra-92", "监控", List.of("ssh"), List.of(), "{}")
        );

        DiffPayload diff = InventoryImportService.computeDiff(parsed.hostRows(), existing, parsed.bucketRows());
        assertEquals(4, diff.matched().size());
        assertEquals(4, diff.conflicts().size());
        assertEquals(2, diff.uncollected().size());
        assertEquals(2, diff.extra().size());
        assertTrue(diff.conflicts().get(0).conflicts().size() >= 1);
    }

    @Test
    void rejectsMoreThan2000RowsAndInvalidInputsWith40003() {
        StringBuilder sb = new StringBuilder("IP,主机名,所属应用,业务负责人,环境,备注\n");
        for (int i = 1; i <= 2001; i++) {
            sb.append("10.0.").append(i / 250).append(".").append((i % 250) + 1)
                    .append(",h-").append(i).append(",app,owner,生产,\n");
        }
        BizException tooMany = assertThrows(BizException.class,
                () -> InventoryFileParser.parse("big.csv", sb.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(40003, tooMany.code());

        BizException badExt = assertThrows(BizException.class,
                () -> InventoryFileParser.parse("bad.txt", "abc".getBytes(StandardCharsets.UTF_8)));
        assertEquals(40003, badExt.code());

        String badEnv = "IP,主机名,所属应用,业务负责人,环境,备注\n10.0.0.1,h1,app,owner,预发,\n";
        BizException envErr = assertThrows(BizException.class,
                () -> InventoryFileParser.parse("env.csv", badEnv.getBytes(StandardCharsets.UTF_8)));
        assertEquals(40003, envErr.code());

        assertEquals("'=CMD()", InventoryFileParser.sanitizeFormula("=CMD()"));
        assertEquals("'@SUM(A1)", InventoryFileParser.sanitizeFormula("@SUM(A1)"));

        // 表头只有列名、无数据行同样视为格式非法
        BizException empty = assertThrows(BizException.class,
                () -> InventoryFileParser.parse("empty.csv",
                        "IP,主机名,所属应用,业务负责人,环境,备注\n".getBytes(StandardCharsets.UTF_8)));
        assertEquals(40003, empty.code());

        // CSV 公式注入防护：解析结果对 =/+/-/@ 开头的单元格加前导单引号
        String formulaCsv = "IP,主机名,所属应用,业务负责人,环境,备注\n"
                + "10.0.0.8,h8,app,owner,生产,=HYPERLINK(\"http://evil\",\"x\")\n";
        ParsedInventory formulaParsed = InventoryFileParser.parse("formula.csv",
                formulaCsv.getBytes(StandardCharsets.UTF_8));
        assertTrue(formulaParsed.hostRows().get(0).remark().startsWith("'="),
                "remark should be sanitized: " + formulaParsed.hostRows().get(0).remark());
        String atCsv = "IP,主机名,所属应用,业务负责人,环境,备注\n"
                + "10.0.0.9,h9,@app,owner,生产,-1+2\n";
        ParsedInventory atParsed = InventoryFileParser.parse("at.csv", atCsv.getBytes(StandardCharsets.UTF_8));
        assertEquals("'@app", atParsed.hostRows().get(0).appName());
        assertEquals("'-1+2", atParsed.hostRows().get(0).remark());
    }

    @Test
    void templateRoundTripIncludesHostAndBucketSheets() {
        byte[] xlsx = InventoryTemplateBuilder.build();
        assertTrue(xlsx.length > 0);
        ParsedInventory parsed = InventoryFileParser.parse("cma-inventory-template.xlsx", xlsx);
        assertEquals(1, parsed.hostRows().size());
        assertEquals(1, parsed.bucketRows().size());
        assertEquals("tencent", parsed.bucketRows().get(0).provider());
        assertEquals(1024L, parsed.bucketRows().get(0).objectCount());
    }
}
