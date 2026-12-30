package dev.mirka.figura_avatar_sync;

/**
 * Bounded accounting for relay avatar bytes and incomplete transfers.
 * Not thread-safe: both the dedicated server and the client use it from one logical thread
 * (server: main server thread, client: render/client thread).
 */
final class MemoryBudget {
    private final long limit;
    private final int maxPending;
    private long used;
    private int pending;

    MemoryBudget(long limit, int maxPending) {
        if (limit < 1 || maxPending < 1) throw new IllegalArgumentException("Invalid budget");
        this.limit = limit;
        this.maxPending = maxPending;
    }

    long limit() { return limit; }
    int maxPending() { return maxPending; }
    long used() { return used; }
    int pending() { return pending; }
    long remaining() { return limit - used; }
    boolean hasPendingSlot() { return pending < maxPending; }

    /** Reserve memory for one new incomplete transfer. Returns false without changing state if any limit is hit. */
    boolean reservePending(int bytes) {
        if (bytes < 1 || pending >= maxPending || bytes > limit - used) return false;
        used += bytes;
        pending++;
        return true;
    }

    /** Turn the reservation of a completed transfer into stored memory (pending slot is freed, bytes stay used). */
    void completePending() {
        if (pending < 1) throw new IllegalStateException("No pending reservation");
        pending--;
    }

    /** Free a stored publication. */
    void releaseStored(int bytes) {
        if (bytes < 0 || bytes > used) throw new IllegalStateException("Stored byte accounting underflow");
        used -= bytes;
    }

    /** Cancel an incomplete transfer and free its reservation. */
    void releasePending(int bytes) {
        if (bytes < 0 || bytes > used || pending < 1) throw new IllegalStateException("Pending byte accounting underflow");
        used -= bytes;
        pending--;
    }

    void reset() {
        used = 0;
        pending = 0;
    }
}
