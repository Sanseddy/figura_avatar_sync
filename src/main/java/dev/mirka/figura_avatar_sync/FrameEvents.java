package dev.mirka.figura_avatar_sync;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Render-thread only. All parts of one avatar share one pair of Lua render events. */
final class FrameEvents {
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    boolean claim(Object avatar) { return seen.add(avatar); }
    void beginFrame() { seen.clear(); }
}
