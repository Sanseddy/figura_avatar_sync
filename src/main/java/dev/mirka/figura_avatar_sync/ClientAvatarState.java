package dev.mirka.figura_avatar_sync;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Compact, bounded client-only persistence: local selection and explicit publications per
 * world/server scope and player profile. Avatar paths are relative to Figura's local avatar
 * directory and validated again on load. It never stores avatar bytes, other players' data,
 * or accepts paths from the network.
 */
final class ClientAvatarState {
    static final int MAX_RECORDS = 128;
    static final int MAX_PATH_LENGTH = 512;
    static final int MAX_SCOPE_LENGTH = 1024;
    static final int MAX_FILE_BYTES = 256 * 1024;
    private static final String HEADER = "figura_avatar_sync state v2";
    private static final String HEADER_V1 = "figura_avatar_sync selection v1";

    record Publication(UUID profile, String scope, String relative, String fingerprint) {}

    private record PubKey(UUID profile, String scope) {}

    private final Path file;
    private final Map<UUID, String> selected = new LinkedHashMap<>();
    private final Map<PubKey, Publication> published = new LinkedHashMap<>();

    private ClientAvatarState(Path file) {
        this.file = file;
    }

    static ClientAvatarState load(Path file) {
        ClientAvatarState state = new ClientAvatarState(file);
        try {
            if (!Files.isRegularFile(file)) return state;
            byte[] bytes;
            try (InputStream in = Files.newInputStream(file)) {
                bytes = in.readNBytes(MAX_FILE_BYTES + 1);
            }
            if (bytes.length > MAX_FILE_BYTES) return state;
            String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n", -1);
            if (lines.length == 0) return state;
            String header = stripCr(lines[0]);
            if (HEADER_V1.equals(header)) {
                // Legacy v1 files stored only local selections as: <uuid>\t<base64url path>.
                for (int i = 1; i < lines.length && state.selected.size() < MAX_RECORDS; i++) {
                    String line = stripCr(lines[i]);
                    if (line.isEmpty()) continue;
                    int tab = line.indexOf('\t');
                    if (tab <= 0 || tab != line.lastIndexOf('\t')) continue;
                    UUID profile = parseUuid(line.substring(0, tab));
                    String relative = decodeRelative(line.substring(tab + 1));
                    if (profile != null && relative != null) state.selected.put(profile, relative);
                }
                return state;
            }
            if (!HEADER.equals(header)) return state;
            for (int i = 1; i < lines.length; i++) {
                String line = stripCr(lines[i]);
                if (line.isEmpty()) continue;
                String[] parts = line.split("\t", -1);
                if (parts.length == 3 && "S".equals(parts[0]) && state.selected.size() < MAX_RECORDS) {
                    UUID profile = parseUuid(parts[1]);
                    String relative = decodeRelative(parts[2]);
                    if (profile != null && relative != null) state.selected.put(profile, relative);
                } else if (parts.length == 5 && "P".equals(parts[0]) && state.published.size() < MAX_RECORDS) {
                    UUID profile = parseUuid(parts[1]);
                    String scope = decodeText(parts[2], MAX_SCOPE_LENGTH);
                    String relative = decodeRelative(parts[3]);
                    String fingerprint = parts[4];
                    if (profile != null && scope != null && relative != null && isValidFingerprint(fingerprint)) {
                        state.published.put(new PubKey(profile, scope),
                                new Publication(profile, scope, relative, fingerprint));
                    }
                } else {
                    // Unknown records (including legacy "O" records) are safely ignored.
                }
            }
        } catch (IOException | RuntimeException e) {
            state.selected.clear();
            state.published.clear();
        }
        return state;
    }

    /** Store one avatar path relative to Figura's local avatar directory. */
    boolean remember(UUID profile, String relative) {
        if (profile == null || !isValidRelative(relative)) return false;
        String old = selected.get(profile);
        if (relative.equals(old)) return true;
        if (old == null && selected.size() >= MAX_RECORDS) return false;
        selected.put(profile, relative);
        return save();
    }

    /** Explicit unselect removes this profile's persisted selection. */
    boolean forget(UUID profile) {
        if (profile == null) return true;
        if (selected.remove(profile) == null) return true;
        return save();
    }

    String relative(UUID profile) {
        return profile == null ? null : selected.get(profile);
    }

    Publication publication(UUID profile, String scope) {
        if (profile == null || !isValidScope(scope)) return null;
        return published.get(new PubKey(profile, scope));
    }

    /** Remember an explicitly published avatar for one world/server scope and profile. */
    boolean publish(UUID profile, String scope, String relative, String fingerprint) {
        if (profile == null || !isValidScope(scope) || !isValidRelative(relative)
                || !isValidFingerprint(fingerprint)) return false;
        PubKey key = new PubKey(profile, scope);
        Publication record = new Publication(profile, scope, relative, fingerprint);
        if (record.equals(published.get(key))) return true;
        if (!published.containsKey(key) && published.size() >= MAX_RECORDS) return false;
        published.put(key, record);
        return save();
    }

    /** Delete/clear/new selection forgets publication restoration for this scope only. */
    boolean unpublish(UUID profile, String scope) {
        if (profile == null || scope == null) return true;
        if (published.remove(new PubKey(profile, scope)) == null) return true;
        return save();
    }

    /** Resolve a persisted relative path strictly inside the current Figura avatar directory. */
    Path resolve(UUID profile, Path avatarRoot) {
        String relative = profile == null ? null : selected.get(profile);
        return relative == null ? null : resolve(avatarRoot, relative);
    }

    static Path resolve(Path avatarRoot, String relative) {
        if (avatarRoot == null || !isValidRelative(relative)) return null;
        try {
            Path root = avatarRoot.toRealPath();
            if (!Files.isDirectory(root)) return null;
            Path candidate = root.resolve(Path.of(relative)).normalize();
            if (candidate.equals(root) || !candidate.startsWith(root)) return null;
            Path real = candidate.toRealPath();
            return !real.equals(root) && real.startsWith(root) ? real : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static String relativize(Path avatarRoot, Path avatarPath) {
        if (avatarRoot == null || avatarPath == null) return null;
        try {
            Path root = avatarRoot.toRealPath();
            if (!Files.isDirectory(root)) return null;
            Path path = avatarPath.toRealPath();
            if (path.equals(root) || !path.startsWith(root)) return null;
            String relative = root.relativize(path).toString().replace('\\', '/');
            return isValidRelative(relative) ? relative : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static boolean isValidRelative(String relative) {
        if (relative == null || relative.isEmpty() || relative.length() > MAX_PATH_LENGTH) return false;
        if (relative.indexOf('\0') >= 0 || relative.indexOf('\\') >= 0 || relative.indexOf(':') >= 0
                || relative.charAt(0) == '/') return false;
        String[] segments = relative.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        }
        try {
            Path path = Path.of(relative);
            return !path.isAbsolute() && path.getNameCount() == segments.length;
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private boolean save() {
        try {
            Path target = file.toAbsolutePath();
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            StringBuilder out = new StringBuilder(HEADER).append('\n');
            for (Map.Entry<UUID, String> entry : selected.entrySet()) {
                if (!isValidRelative(entry.getValue())) continue;
                out.append("S\t").append(entry.getKey()).append('\t').append(encodeText(entry.getValue()))
                        .append('\n');
            }
            for (Publication publication : published.values()) {
                if (!isValidScope(publication.scope()) || !isValidRelative(publication.relative())
                        || !isValidFingerprint(publication.fingerprint())) continue;
                out.append("P\t").append(publication.profile()).append('\t')
                        .append(encodeText(publication.scope())).append('\t')
                        .append(encodeText(publication.relative())).append('\t')
                        .append(publication.fingerprint()).append('\n');
            }
            byte[] body = out.toString().getBytes(StandardCharsets.UTF_8);
            if (body.length > MAX_FILE_BYTES) return false;
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(temp, body, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isValidScope(String scope) {
        return isValidText(scope, MAX_SCOPE_LENGTH);
    }

    private static boolean isValidText(String text, int maxLength) {
        return text != null && !text.isEmpty() && text.length() <= maxLength && text.indexOf('\0') < 0;
    }

    private static boolean isValidFingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            char c = fingerprint.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    private static String encodeText(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeText(String encoded, int maxLength) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > maxLength * 8) return null;
        try {
            byte[] raw = Base64.getUrlDecoder().decode(encoded);
            if (raw.length == 0 || raw.length > maxLength * 4) return null;
            String text = new String(raw, StandardCharsets.UTF_8);
            return isValidText(text, maxLength) ? text : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String decodeRelative(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_PATH_LENGTH * 8) return null;
        try {
            byte[] raw = Base64.getUrlDecoder().decode(encoded);
            if (raw.length == 0 || raw.length > MAX_PATH_LENGTH * 4) return null;
            String relative = new String(raw, StandardCharsets.UTF_8);
            return isValidRelative(relative) ? relative : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
