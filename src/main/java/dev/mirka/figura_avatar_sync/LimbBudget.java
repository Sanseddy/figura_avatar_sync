package dev.mirka.figura_avatar_sync;

import java.util.IdentityHashMap;

/** One separate, bounded Sable pass per avatar per frame, shared by all six parts. */
public final class LimbBudget {
    public static final int LIMIT = 100_000;
    private final IdentityHashMap<Object, Integer> spent = new IdentityHashMap<>();

    int remaining(Object avatar, int configured) {
        return Math.max(0, Math.clamp(configured, 0, LIMIT) - spent.getOrDefault(avatar, 0));
    }

    void charge(Object avatar, int cost) {
        int used = spent.getOrDefault(avatar, 0);
        spent.put(avatar, used + Math.clamp(cost, 0, LIMIT - used));
    }

    void beginFrame() { spent.clear(); }
}
