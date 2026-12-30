package dev.mirka.figura_avatar_sync;

/** Approximate the support plane of the neutral rig along gravity, in blocks. */
final class RigSupport {
    static double shift(double size, double upY, double rightY, double forwardY) {
        double vertical = upY >= 0 ? 23.9 * upY : -8 * upY;
        double extent = vertical + 4 * (Math.abs(rightY) + Math.abs(forwardY));
        return (size - 1) * .9375 * extent / 16;
    }

    private RigSupport() {}
}
