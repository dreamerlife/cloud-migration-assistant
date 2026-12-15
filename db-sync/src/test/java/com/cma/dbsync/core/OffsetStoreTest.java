package com.cma.dbsync.core;

import com.cma.dbsync.engine.DebeziumPropertiesBuilder;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.util.TestSpecs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OffsetStoreTest {

    @Test
    void propertiesPointToFileOffsetStoreAndHistory(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.mysql(dir);
        var p = DebeziumPropertiesBuilder.build(spec);
        assertEquals("org.apache.kafka.connect.storage.FileOffsetBackingStore", p.getProperty("offset.storage"));
        assertEquals(dir.resolve("offsets.dat").toString(), p.getProperty("offset.storage.file.filename"));
        assertEquals("io.debezium.storage.file.history.FileSchemaHistory", p.getProperty("schema.history.internal"));
        assertTrue(Long.parseLong(p.getProperty("offset.flush.interval.ms")) >= 1);
    }

    @Test
    void offsetFileIsReadableAfterRestart(@TempDir Path dir) throws Exception {
        Path offsetFile = dir.resolve("offsets.dat");
        Map<String, String> workerConfig = new HashMap<>();
        workerConfig.put("bootstrap.servers", "localhost:9092");
        workerConfig.put("key.converter", "org.apache.kafka.connect.storage.StringConverter");
        workerConfig.put("value.converter", "org.apache.kafka.connect.storage.StringConverter");
        workerConfig.put("offset.storage.file.filename", offsetFile.toString());
        workerConfig.put("offset.storage.topic", "connect-offsets");
        workerConfig.put("offset.storage.partitions", "1");
        workerConfig.put("offset.storage.replication.factor", "1");
        workerConfig.put("config.storage.topic", "connect-configs");
        workerConfig.put("status.storage.topic", "connect-status");
        workerConfig.put("status.storage.partitions", "1");
        workerConfig.put("status.storage.replication.factor", "1");
        workerConfig.put("config.storage.replication.factor", "1");
        workerConfig.put("group.id", "test");
        workerConfig.put("offset.flush.interval.ms", "1000");
        workerConfig.put("offset.flush.timeout.ms", "5000");

        org.apache.kafka.connect.runtime.standalone.StandaloneConfig cfg =
                new org.apache.kafka.connect.runtime.standalone.StandaloneConfig(workerConfig);
        org.apache.kafka.connect.json.JsonConverter kv = new org.apache.kafka.connect.json.JsonConverter(false);
        kv.configure(Map.of("converter.type", "value", "schemas.enable", "false"));
        org.apache.kafka.connect.storage.FileOffsetBackingStore store =
                new org.apache.kafka.connect.storage.FileOffsetBackingStore(kv);
        store.configure(cfg);
        store.start();
        try {
            ByteBuffer key = ByteBuffer.wrap("[\"cma\",{\"file\":\"mysql-bin.000001\",\"pos\":1234}]".getBytes(StandardCharsets.UTF_8));
            ByteBuffer value = ByteBuffer.wrap("{\"file\":\"mysql-bin.000001\",\"pos\":1234}".getBytes(StandardCharsets.UTF_8));
            Future<Void> set = store.set(Map.of(key, value), (error, result) -> {
            });
            set.get();
            assertTrue(Files.exists(offsetFile));
            Map<ByteBuffer, ByteBuffer> got = store.get(List.of(key)).get();
            Map<ByteBuffer, ByteBuffer> copy = new HashMap<>(got);
            ByteBuffer storedKey = copy.keySet().iterator().next();
            ByteBuffer storedValue = copy.get(storedKey);
            String s = StandardCharsets.UTF_8.decode(storedValue.duplicate()).toString();
            assertTrue(s.contains("mysql-bin.000001"));
            assertEquals("[\"cma\",{\"file\":\"mysql-bin.000001\",\"pos\":1234}]",
                    StandardCharsets.UTF_8.decode(storedKey.duplicate()).toString());
        } finally {
            store.stop();
        }
        // Reload from disk with a fresh backing store (simulates process restart)
        org.apache.kafka.connect.storage.FileOffsetBackingStore reopened =
                new org.apache.kafka.connect.storage.FileOffsetBackingStore(kv);
        reopened.configure(cfg);
        reopened.start();
        try {
            ByteBuffer key = ByteBuffer.wrap("[\"cma\",{\"file\":\"mysql-bin.000001\",\"pos\":1234}]".getBytes(StandardCharsets.UTF_8));
            Map<ByteBuffer, ByteBuffer> got = reopened.get(List.of(key)).get();
            assertEquals(1, got.size());
            ByteBuffer storedValue = new HashMap<>(got).values().iterator().next();
            assertTrue(StandardCharsets.UTF_8.decode(storedValue.duplicate()).toString().contains("1234"));
        } finally {
            reopened.stop();
        }
    }
}
