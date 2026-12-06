package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.storage.AtomicFileWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Durable offline queue for pending encrypted profile uploads when the server is unreachable.
 */
public final class OfflineSyncQueue {
    public record QueuedUpload(
            String profileId,
            String baseSnapshotId,
            boolean isFullSnapshot,
            String payloadJson,
            Instant queuedAt
    ) {
    }

    private final Path queueFile;

    public OfflineSyncQueue(Path queueFile) {
        this.queueFile = Objects.requireNonNull(queueFile, "queueFile");
    }

    public static OfflineSyncQueue forGameDir(Path gameDir) {
        return new OfflineSyncQueue(gameDir.resolve("config").resolve("qloudsettings").resolve("sync-queue.json"));
    }

    public synchronized void enqueue(QueuedUpload upload) throws IOException {
        Objects.requireNonNull(upload, "upload");
        List<QueuedUpload> items = new ArrayList<>(list());
        items.add(upload);
        save(items);
    }

    @SuppressWarnings("unchecked")
    public synchronized List<QueuedUpload> list() throws IOException {
        if (!Files.isRegularFile(queueFile)) {
            return List.of();
        }
        Map<String, Object> root = MiniJson.parseObject(Files.readString(queueFile, StandardCharsets.UTF_8));
        List<QueuedUpload> out = new ArrayList<>();
        if (root.get("items") instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> m = (Map<String, Object>) o;
                out.add(new QueuedUpload(
                        (String) m.get("profileId"),
                        (String) m.get("baseSnapshotId"),
                        Boolean.TRUE.equals(m.get("isFullSnapshot")),
                        (String) m.get("payloadJson"),
                        Instant.parse((String) m.get("queuedAt"))
                ));
            }
        }
        return List.copyOf(out);
    }

    public synchronized void replaceAll(List<QueuedUpload> remaining) throws IOException {
        save(remaining);
    }

    public synchronized void clear() throws IOException {
        save(List.of());
    }

    private void save(List<QueuedUpload> items) throws IOException {
        List<Map<String, Object>> serialized = new ArrayList<>(items.size());
        for (QueuedUpload item : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("profileId", item.profileId());
            m.put("baseSnapshotId", item.baseSnapshotId());
            m.put("isFullSnapshot", item.isFullSnapshot());
            m.put("payloadJson", item.payloadJson());
            m.put("queuedAt", item.queuedAt().toString());
            serialized.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("items", serialized);
        AtomicFileWriter.writeString(queueFile, MiniJson.stringify(root));
    }
}
