package com.cma.discovery.domain;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

public final class InventoryTemplateBuilder {
    public static final String FILENAME = "cma-inventory-template.xlsx";

    public static byte[] build() {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet hostSheet = wb.createSheet("资产清单");
            Row header = hostSheet.createRow(0);
            String[] cols = {"IP", "主机名", "所属应用", "业务负责人", "环境", "备注"};
            for (int i = 0; i < cols.length; i++) {
                header.createCell(i).setCellValue(cols[i]);
            }
            Row sample = hostSheet.createRow(1);
            sample.createCell(0).setCellValue("10.0.1.10");
            sample.createCell(1).setCellValue("example-app-01");
            sample.createCell(2).setCellValue("核心交易");
            sample.createCell(3).setCellValue("张三");
            sample.createCell(4).setCellValue("生产");
            sample.createCell(5).setCellValue("示例行（导入前请删除）");

            Sheet bucketSheet = wb.createSheet("对象存储桶");
            Row bHeader = bucketSheet.createRow(0);
            String[] bCols = {"厂商", "地域", "桶名称", "对象数", "容量(字节)", "存储类型"};
            for (int i = 0; i < bCols.length; i++) {
                bHeader.createCell(i).setCellValue(bCols[i]);
            }
            Row bSample = bucketSheet.createRow(1);
            bSample.createCell(0).setCellValue("tencent");
            bSample.createCell(1).setCellValue("ap-guangzhou");
            bSample.createCell(2).setCellValue("example-bucket-1250000");
            bSample.createCell(3).setCellValue(1024);
            bSample.createCell(4).setCellValue(536870912L);
            bSample.createCell(5).setCellValue("STANDARD");

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成资产清单模板失败", e);
        }
    }

    private InventoryTemplateBuilder() {}
}
