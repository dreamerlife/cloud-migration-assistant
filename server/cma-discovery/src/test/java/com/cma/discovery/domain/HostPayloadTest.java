package com.cma.discovery.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** T2-08 payload 主字段提取：字段合同映射、内存换算、主机名规范化、截断与缺失容错 */
class HostPayloadTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void extractsFieldsFromCollectorPayload() {
        String payload = "{\"schema_version\":1,\"source\":\"ssh\","
                + "\"system\":{\"hostname\":\"DB-01.Example.com.\",\"os_name\":\"centos\",\"os_version\":\"7.9\","
                + "\"os_id\":\"centos\",\"arch\":\"amd64\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":17179869184}}";

        HostFields fields = HostPayload.parse(payload, "fallback", mapper);

        assertEquals("db-01.example.com", fields.hostname());
        assertEquals("centos", fields.osName());
        assertEquals("7.9", fields.osVersion());
        assertEquals(4, fields.vcpu());
        assertEquals(16, fields.memGb());
    }

    @Test
    void roundsMemBytesToGigabytesWithMinimumOne() {
        assertEquals(16, HostPayload.parse("{\"resources\":{\"mem_bytes\":16708001792}}", null, mapper).memGb());
        assertEquals(8, HostPayload.parse("{\"resources\":{\"mem_bytes\":8589934592}}", null, mapper).memGb());
        assertEquals(1, HostPayload.parse("{\"resources\":{\"mem_bytes\":268435456}}", null, mapper).memGb());
        assertNull(HostPayload.parse("{\"resources\":{\"mem_bytes\":0}}", null, mapper).memGb());
        assertNull(HostPayload.parse("{\"resources\":{\"mem_bytes\":\"8G\"}}", null, mapper).memGb());
    }

    @Test
    void usesFallbackHostnameWhenPayloadHostnameMissing() {
        HostFields fields = HostPayload.parse("{\"system\":{\"os_name\":\"ubuntu\"}}", "WEB-01.Example.com.",
                mapper);

        assertEquals("web-01.example.com", fields.hostname());
        assertEquals("ubuntu", fields.osName());
        assertNull(fields.osVersion());
        assertNull(fields.vcpu());
        assertNull(fields.memGb());
    }

    @Test
    void truncatesOversizedFields() {
        String longText = "x".repeat(80);
        String payload = "{\"system\":{\"hostname\":\"" + "h".repeat(300) + "\",\"os_name\":\"" + longText
                + "\",\"os_version\":\"" + longText + "\"}}";

        HostFields fields = HostPayload.parse(payload, null, mapper);

        assertEquals(255, fields.hostname().length());
        assertEquals(64, fields.osName().length());
        assertEquals(64, fields.osVersion().length());
    }

    @Test
    void toleratesBlankInvalidOrUnexpectedPayloadShapes() {
        assertEquals(new HostFields("db-01", null, null, null, null),
                HostPayload.parse(" ", "DB-01", mapper));
        assertEquals(new HostFields("db-01", null, null, null, null),
                HostPayload.parse("not-json", "db-01", mapper));
        assertEquals(new HostFields("db-01", null, null, null, null),
                HostPayload.parse("[]", "db-01", mapper));
        assertEquals(new HostFields(null, null, null, null, null),
                HostPayload.parse("{\"system\":\"oops\",\"resources\":[]}", null, mapper));
        assertNull(HostPayload.parse("{\"resources\":{\"vcpu\":0}}", null, mapper).vcpu());
        assertNull(HostPayload.parse("{\"resources\":{\"vcpu\":\"4\"}}", null, mapper).vcpu());
        assertEquals(new HostFields("db-01", null, null, null, null),
                HostPayload.parse("{\"system\":{\"hostname\":\"  \"}}", "db-01", mapper));
    }

    @Test
    void parsesPublicIpsWithNormalizeDedupeAndInvalidFilter() {
        String payload = "{\"cloud\":{\"public_ips\":[\"47.1.2.3\",\" 47.1.2.3 \",\"bad\",\"47.1.2.4\"]}}";
        assertEquals(List.of("47.1.2.3", "47.1.2.4"), HostPayload.parsePublicIps(payload, mapper));
    }

    @Test
    void publicIpsKeyMissingKeepsNullAndEmptyArrayClears() {
        assertNull(HostPayload.parsePublicIps("{\"cloud\":{\"provider\":\"aliyun\"}}", mapper));
        assertNull(HostPayload.parsePublicIps("{}", mapper));
        assertNull(HostPayload.parsePublicIps("not-json", mapper));
        assertNull(HostPayload.parsePublicIps(null, mapper));
        assertNull(HostPayload.parsePublicIps("{\"cloud\":{\"public_ips\":\"47.1.2.3\"}}", mapper));
        assertEquals(List.of(), HostPayload.parsePublicIps("{\"cloud\":{\"public_ips\":[]}}", mapper));
    }
}
