package dev.mirka.figura_avatar_sync;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.UUID;

/** Server-thread only. Pending entries hold no packets, player objects or avatar bytes. */
final class DeliveryQueue {
    record Key(UUID viewer, UUID owner, boolean preview) {}
    interface Sender {
        /** Return the next offset, or zero to finish/cancel. */
        int send(Key key, int offset, int maxChunks);
    }

    private final LinkedHashSet<Key> normal = new LinkedHashSet<>();
    private final LinkedHashSet<Key> urgent = new LinkedHashSet<>();
    private final LinkedHashMap<Key, Integer> active = new LinkedHashMap<>();
    private boolean preferUrgent = true;

    void offer(UUID viewer, UUID owner, boolean preview) {
        Key key = new Key(viewer, owner, preview);
        if (active.containsKey(key)) return;
        if (preview) {
            urgent.removeIf(k -> k.preview && k.viewer.equals(viewer) && !k.equals(key));
            active.keySet().removeIf(k -> k.preview && k.viewer.equals(viewer));
        }
        (preview || viewer.equals(owner) ? urgent : normal).add(key);
    }

    void tick(Sender sender) {
        // Finish each started transfer without preemption to stay inside the assembly timeout.
        while (active.size() < 2 && !(urgent.isEmpty() && normal.isEmpty())) {
            boolean priority = normal.isEmpty() || (preferUrgent && !urgent.isEmpty());
            active.put((priority ? urgent : normal).removeFirst(), 0);
            preferUrgent = !priority;
        }
        var it = active.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            int next = sender.send(entry.getKey(), entry.getValue(), 8);
            if (next == 0) it.remove();
            else entry.setValue(next);
        }
    }

    void cancelViewer(UUID viewer) { cancel(k -> k.viewer.equals(viewer)); }
    void cancelOwner(UUID owner) { cancel(k -> k.owner.equals(owner)); }
    private void cancel(java.util.function.Predicate<Key> predicate) {
        normal.removeIf(predicate);
        urgent.removeIf(predicate);
        active.keySet().removeIf(predicate);
    }
    void clear() {
        normal.clear();
        urgent.clear();
        active.clear();
        preferUrgent = true;
    }
}
