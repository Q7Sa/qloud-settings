package net.q7sa.qloudsettings.core.sync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OfflineSyncQueueTest {
    @TempDir
    Path tempDir;

    @Test
    void persistsAndClearsQueuedUploads() throws IOException {
        OfflineSyncQueue queue = OfflineSyncQueue.forGameDir(tempDir);
        assertTrue(queue.list().isEmpty());

        queue.enqueue(new OfflineSyncQueue.QueuedUpload(
                "pvp",
                "snap-1",
                true,
                "{\"ciphertextB64\":\"abc\"}",
                Instant.parse("2026-12-06T12:00:00Z")
        ));
        List<OfflineSyncQueue.QueuedUpload> items = queue.list();
        assertEquals(1, items.size());
        assertEquals("pvp", items.get(0).profileId());
        assertTrue(items.get(0).isFullSnapshot());

        queue.clear();
        assertTrue(queue.list().isEmpty());
    }
}
