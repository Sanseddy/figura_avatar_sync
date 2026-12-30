package dev.mirka.figura_avatar_sync;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One writer per world. Only the newest pending snapshot per path needs to reach disk. */
final class PublicationWriter implements AutoCloseable {
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("Figura Avatar Sync storage").factory());
    private final LinkedHashMap<Path, byte[]> pending = new LinkedHashMap<>();
    private boolean draining;

    /** Bytes must be immutable after submission. Null is an ordered deletion. */
    synchronized void submit(Path target, byte[] snapshot) {
        pending.put(target, snapshot);
        if (draining) return;
        draining = true;
        worker.execute(this::drain);
    }

    private void drain() {
        while (true) {
            Path target;
            byte[] snapshot;
            synchronized (this) {
                var entry = pending.pollFirstEntry();
                if (entry == null) {
                    draining = false;
                    return;
                }
                target = entry.getKey();
                snapshot = entry.getValue();
            }
            try {
                if (snapshot == null) Files.deleteIfExists(target);
                else replace(target, snapshot);
            } catch (IOException | RuntimeException e) {
                com.mojang.logging.LogUtils.getLogger().warn("Could not update {}", target, e);
            }
        }
    }

    private static void replace(Path target, byte[] snapshot) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "relay-", ".tmp");
        try {
            Files.write(temp, snapshot);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override public void close() {
        worker.close(); // server stopped: flush outstanding writes before another world opens
    }
}
