package dev.mirka.figura_avatar_sync;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Dependency-free negative and boundary validation tests. Run with gradlew validationTest. */
public final class ValidationTests {
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError("FAILED: " + message);
    }

    private static void eq(Object actual, Object expected, String message) {
        check(java.util.Objects.equals(actual, expected), message + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void testDelivery() {
        var queue = new DeliveryQueue();
        UUID viewer = UUID.randomUUID();
        for (int i = 0; i < 50; i++) {
            UUID owner = new UUID(0, i);
            queue.offer(viewer, owner, false);
            queue.offer(viewer, owner, false);
        }
        Map<UUID, Integer> offsets = new LinkedHashMap<>();
        for (int tick = 0; tick < 1100; tick++) {
            int[] chunks = {0};
            queue.tick((key, offset, limit) -> {
                eq(offset, offsets.getOrDefault(key.owner(), 0), "ordered delivery");
                chunks[0] += limit;
                int next = Math.min(Wire.MAX_AVATAR, offset + limit * Wire.CHUNK);
                offsets.put(key.owner(), next);
                return next == Wire.MAX_AVATAR ? 0 : next;
            });
            check(chunks[0] <= 16, "global chunks per tick");
        }
        eq(offsets.size(), 50, "all owners delivered");
        for (int size : offsets.values()) eq(size, Wire.MAX_AVATAR, "full avatar delivered");
        UUID owner = UUID.randomUUID();
        queue.offer(viewer, owner, false);
        queue.tick((key, off, limit) -> 1);
        queue.cancelOwner(owner);
        queue.offer(viewer, owner, false);
        queue.offer(viewer, UUID.randomUUID(), true);
        queue.offer(viewer, owner, true);
        int[] sent = {0};
        queue.tick((key, off, limit) -> {
            eq(off, 0, "replacement starts from zero");
            eq(key.owner(), owner, "newest preview");
            sent[0]++;
            return 1;
        });
        eq(sent[0], 2, "independent public and preview transfers");
        queue.cancelViewer(viewer);
        queue.tick((key, off, limit) -> { throw new AssertionError("disconnected viewer"); });
    }

    private static void testWriter() throws IOException {
        Path dir = Files.createTempDirectory("figura-writer");
        Path a = dir.resolve("a.nbt"), b = dir.resolve("b.nbt");
        try {
            try (var writer = new PublicationWriter()) {
                for (int i = 0; i < 500; i++) {
                    writer.submit(a, new byte[]{(byte) i});
                    writer.submit(b, new byte[]{(byte) i});
                    writer.submit(a, null);
                }
            }
            check(!Files.exists(a), "last delete wins");
            eq(Files.readAllBytes(b)[0], (byte) 499, "flush latest version on shutdown");
            try (var entries = Files.list(dir)) {
                eq(entries.count(), 1L, "no leftover temp files");
            }
        } finally {
            Files.deleteIfExists(a);
            Files.deleteIfExists(b);
            Files.deleteIfExists(dir);
        }
    }

    private static void testMemoryBudget() {
        MemoryBudget b = new MemoryBudget(100, 2);
        check(!b.reservePending(0), "zero-size upload rejected");
        check(!b.reservePending(-5), "negative-size upload rejected");
        check(b.reservePending(40), "first reservation fits");
        eq(b.used(), 40L, "used after first");
        eq(b.pending(), 1, "pending after first");
        check(b.reservePending(60), "exact limit fits");
        eq(b.used(), 100L, "used at exact limit");
        check(!b.reservePending(1), "over memory limit rejected");
        check(!b.reservePending(10), "pending limit rejected");
        b.completePending();
        eq(b.pending(), 1, "completePending keeps bytes and frees slot");
        eq(b.used(), 100L, "used stays after complete");
        check(!b.reservePending(1), "no memory even with freed pending slot");
        b.releasePending(60);
        eq(b.used(), 40L, "releasePending frees bytes");
        eq(b.pending(), 0, "pending back to zero");
        check(b.reservePending(60), "freed memory can be reused");
        b.releaseStored(40);
        eq(b.used(), 60L, "releaseStored frees published bytes");
        check(b.reservePending(40), "remaining memory reusable");
        b.releasePending(40);
        b.releasePending(60);
        eq(b.used(), 0L, "budget empty");
        boolean underflow = false;
        try { b.releaseStored(1); } catch (IllegalStateException expected) { underflow = true; }
        check(underflow, "underflow is rejected");
        b.reservePending(10);
        b.reset();
        eq(b.used(), 0L, "reset used");
        eq(b.pending(), 0, "reset pending");

        // Simulate the server-wide relay memory / 4 pending defaults.
        MemoryBudget server = new MemoryBudget(Wire.MAX_TOTAL_BYTES, Wire.MAX_PENDING_UPLOADS);
        for (int i = 0; i < 4; i++) check(server.reservePending(Wire.MAX_AVATAR), "pending slot " + i);
        check(!server.reservePending(Wire.MAX_AVATAR), "fifth pending upload rejected");
        for (int i = 0; i < 4; i++) {
            server.completePending();
            if (i < 3) check(server.reservePending(Wire.MAX_AVATAR), "stored+staging within total budget " + i);
        }
        long room = Wire.MAX_TOTAL_BYTES - server.used();
        check(room > 0 && server.reservePending((int) room), "fill to the global relay budget");
        check(!server.reservePending(1), "global memory limit enforced across uploads");
    }

    private static void testClientAvatarState() throws IOException {
        Path dir = Files.createTempDirectory("figura_avatar_sync_test_");
        try {
            Path root = dir.resolve("avatars");
            Files.createDirectories(root.resolve("folder"));
            Path stateFile = dir.resolve("config").resolve("client_state.tsv");
            UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000002");

            ClientAvatarState state = ClientAvatarState.load(stateFile);
            Path avatar = root.resolve("folder").resolve("my avatar");
            Files.write(avatar, new byte[]{1});
            Path outsideDir = dir.resolve("outside");
            Files.createDirectories(outsideDir);
            Path outsideAvatar = outsideDir.resolve("evil");
            Files.write(outsideAvatar, new byte[]{1});
            String relative = ClientAvatarState.relativize(root, avatar);
            eq(relative, "folder/my avatar", "selection is stored relative to the Figura avatars directory");
            Path zippedAvatar = root.resolve("folder").resolve("packed.zip");
            Files.write(zippedAvatar, new byte[]{1});
            eq(ClientAvatarState.relativize(root, zippedAvatar), "folder/packed.zip",
                    "zip avatar file is stored relative to the Figura avatars directory");
            eq(ClientAvatarState.resolve(root, "folder/packed.zip"), zippedAvatar.toRealPath(),
                    "zip avatar file resolves when restoring a selection");
            eq(ClientAvatarState.relativize(root, outsideAvatar), null, "path outside avatars directory rejected");
            eq(ClientAvatarState.relativize(root, root), null, "avatars directory itself rejected");
            eq(ClientAvatarState.relativize(root, root.resolve("folder").resolve("..").resolve("..").resolve("outside").resolve("evil")), null,
                    "escaping path rejected");
            eq(ClientAvatarState.relativize(root, root.resolve("folder").resolve("missing")), null,
                    "missing avatar path rejected");

            Path link = root.resolve("link-out");
            boolean linked = false;
            try {
                Files.createSymbolicLink(link, outsideDir);
                linked = true;
            } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            }
            if (linked) {
                eq(ClientAvatarState.relativize(root, link.resolve("evil")), null,
                        "symlink/junction escape rejected when saving");
                eq(ClientAvatarState.resolve(root, "link-out/evil"), null,
                        "symlink/junction escape rejected when restoring");
            }

            check(state.remember(alice, relative), "selection saved");
            check(Files.isRegularFile(stateFile), "client state file written");
            check(!Files.exists(stateFile.resolveSibling(stateFile.getFileName() + ".tmp")),
                    "temporary state file moved atomically");
            check(!new String(Files.readAllBytes(stateFile), StandardCharsets.UTF_8).contains(dir.toString()),
                    "absolute local path is not written to state file");
            check(!hasLegacyO(Files.readString(stateFile, StandardCharsets.UTF_8)),
                    "state file never writes legacy O records");

            ClientAvatarState reloaded = ClientAvatarState.load(stateFile);
            eq(reloaded.resolve(alice, root), avatar.toRealPath(), "selection resolves for the same profile");
            eq(reloaded.resolve(bob, root), null, "other profile has no selection");
            check(!reloaded.remember(alice, "../escape"), "parent traversal rejected");
            check(!reloaded.remember(alice, "C:/absolute"), "drive path rejected");
            check(!reloaded.remember(alice, "/rooted"), "rooted path rejected");
            check(!reloaded.remember(alice, "a\\b"), "backslash path rejected");
            eq(ClientAvatarState.resolve(root, "a/../../escape"), null, "resolve rejects escaping relative path");
            eq(ClientAvatarState.resolve(root, "a//b"), null, "resolve rejects empty segment");
            eq(reloaded.resolve(alice, root), avatar.toRealPath(),
                    "invalid replacement did not alter record");

            Path unicodeDir = root.resolve("папка");
            Files.createDirectories(unicodeDir);
            Path unicodeFile = unicodeDir.resolve("a b.zip");
            Files.write(unicodeFile, new byte[]{1});
            String unicode = ClientAvatarState.relativize(root, unicodeFile);
            eq(unicode, "папка/a b.zip", "unicode relative path accepted");
            check(reloaded.remember(alice, unicode), "unicode selection saved");
            eq(ClientAvatarState.load(stateFile).resolve(alice, root),
                    unicodeFile.toRealPath(), "unicode selection restored");

            check(reloaded.forget(alice), "unselect saves state");
            eq(ClientAvatarState.load(stateFile).resolve(alice, root), null, "explicit unselect clears persisted record");
            check(!Files.exists(stateFile.resolveSibling(stateFile.getFileName() + ".tmp")),
                    "no temp file remains after save");

            Path legacyAvatar = root.resolve("folder").resolve("legacy.zip");
            Files.write(legacyAvatar, new byte[]{1});
            String legacyPath = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("folder/legacy.zip".getBytes(StandardCharsets.UTF_8));
            Path legacyFile = dir.resolve("client_state_v1.tsv");
            Files.write(legacyFile, ("figura_avatar_sync selection v1\n" + bob + "\t" + legacyPath + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            ClientAvatarState legacy = ClientAvatarState.load(legacyFile);
            eq(legacy.resolve(bob, root), legacyAvatar.toRealPath(), "v1 selection state is still read");

            ClientAvatarState bounded = ClientAvatarState.load(dir.resolve("bounded.tsv"));
            for (int i = 0; i < ClientAvatarState.MAX_RECORDS; i++) {
                check(bounded.remember(new UUID(0, i + 1), "folder/avatar-" + i), "record within bound " + i);
            }
            check(!bounded.remember(new UUID(0, ClientAvatarState.MAX_RECORDS + 1), "folder/overflow"),
                    "record count bound enforced");

            Files.write(stateFile, new byte[ClientAvatarState.MAX_FILE_BYTES + 1]);
            eq(ClientAvatarState.load(stateFile).resolve(alice, root), null, "oversized state file ignored");
            Files.write(stateFile, "not a state file\n".getBytes(StandardCharsets.UTF_8));
            eq(ClientAvatarState.load(stateFile).resolve(alice, root), null, "corrupt state file ignored");
        } finally {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            }
        }
    }

    private static void deleteTree(Path dir) {
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static String base64Url(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean hasLegacyO(String stateText) {
        for (String line : stateText.split("\n", -1)) {
            String clean = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (clean.equals("O") || clean.startsWith("O\t")) return true;
        }
        return false;
    }

    private static void testAvatarFingerprint() {
        CompoundTag first = new CompoundTag();
        first.putString("name", "avatar");
        CompoundTag inner = new CompoundTag();
        inner.putInt("z", 2);
        inner.putInt("a", 1);
        first.put("metadata", inner);
        first.putInt("version", 3);
        CompoundTag second = new CompoundTag();
        second.putInt("version", 3);
        CompoundTag inner2 = new CompoundTag();
        inner2.putInt("a", 1);
        inner2.putInt("z", 2);
        second.put("metadata", inner2);
        second.putString("name", "avatar");
        String a = AvatarFingerprint.sha256(first);
        String b = AvatarFingerprint.sha256(second);
        check(a != null && a.length() == 64 && a.matches("[0-9a-f]{64}"), "canonical lowercase SHA-256 fingerprint");
        eq(a, b, "fingerprint is independent of compound key insertion order");
        second.putString("name", "avatar2");
        check(!a.equals(AvatarFingerprint.sha256(second)), "fingerprint changes with avatar content");
        ListTag l1 = new ListTag();
        l1.add(IntTag.valueOf(1));
        l1.add(IntTag.valueOf(2));
        CompoundTag c1 = new CompoundTag();
        c1.put("list", l1);
        ListTag l2 = new ListTag();
        l2.add(IntTag.valueOf(2));
        l2.add(IntTag.valueOf(1));
        CompoundTag c2 = new CompoundTag();
        c2.put("list", l2);
        check(!AvatarFingerprint.sha256(c1).equals(AvatarFingerprint.sha256(c2)),
                "list order changes fingerprint");
        eq(AvatarFingerprint.sha256(null), null, "null NBT has no fingerprint");
    }

    private static void testClientPublicationState() throws IOException {
        Path dir = Files.createTempDirectory("figura_avatar_sync_pub_test_");
        try {
            Path file = dir.resolve("client_state.tsv");
            UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000011");
            UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000012");
            String scopeA = "sp:C:\\worlds\\world1";
            String scopeB = "sp:C:\\worlds\\world2";
            String scopeServer = "mp:9:127.0.0.1Example";
            String otherServer = "mp:15:127.0.0.1Other";
            String fp = AvatarFingerprint.sha256(validTag());
            check(fp != null && fp.matches("[0-9a-f]{64}"), "valid avatar has fingerprint");

            ClientAvatarState state = ClientAvatarState.load(file);
            check(state.remember(alice, "folder/a"), "selection remembered");
            eq(state.publication(alice, scopeA), null, "local selection alone has no publication record");
            check(state.publish(alice, scopeA, "folder/a", fp), "explicit publication remembered for one world");
            check(state.publish(alice, scopeServer, "folder/a", fp), "publication remembered for one server");

            ClientAvatarState reloaded = ClientAvatarState.load(file);
            ClientAvatarState.Publication pub = reloaded.publication(alice, scopeA);
            check(pub != null, "publication survives restart");
            eq(pub.profile(), alice, "publication bound to profile");
            eq(pub.scope(), scopeA, "publication bound to world");
            eq(pub.relative(), "folder/a", "publication bound to local avatar path");
            eq(pub.fingerprint(), fp, "publication bound to avatar fingerprint");
            eq(reloaded.publication(alice, scopeB), null, "publication does not carry to another world");
            eq(reloaded.publication(alice, otherServer), null, "publication does not carry to another server");
            eq(reloaded.publication(bob, scopeA), null, "publication does not carry to another profile");
            eq(reloaded.relative(alice), "folder/a", "selection remains after publication reload");

            check(!reloaded.publish(alice, scopeB, "../escape", fp), "escaping publication path rejected");
            check(!reloaded.publish(alice, "", "folder/a", fp), "empty publication scope rejected");
            check(!reloaded.publish(alice, "x".repeat(ClientAvatarState.MAX_SCOPE_LENGTH + 1), "folder/a", fp),
                    "oversized publication scope rejected");
            check(!reloaded.publish(alice, scopeB, "folder/a", "deadbeef"), "invalid fingerprint rejected");

            check(reloaded.unpublish(alice, scopeA), "delete forgets publication for current world");
            ClientAvatarState afterDelete = ClientAvatarState.load(file);
            eq(afterDelete.publication(alice, scopeA), null, "delete stops publication restore for that context");
            check(afterDelete.publication(alice, scopeServer) != null, "delete keeps other server context");
            eq(afterDelete.relative(alice), "folder/a", "delete keeps local selection");

            check(afterDelete.publish(alice, scopeB, "folder/a", fp), "publication saved for another world");
            check(afterDelete.publish(bob, scopeA, "folder/b", fp), "publication saved for another profile");

            // Delete/clear forgets only the current scope; other scopes and profiles stay persisted.
            check(afterDelete.unpublish(alice, scopeB), "delete forgets publication for the second world");
            ClientAvatarState afterScopedDelete = ClientAvatarState.load(file);
            eq(afterScopedDelete.publication(alice, scopeB), null, "delete stops restoration for the second world");
            check(afterScopedDelete.publication(bob, scopeA) != null, "delete keeps another profile's publication");
            check(afterScopedDelete.forget(alice), "unselect removes local selection");
            ClientAvatarState afterUnselect = ClientAvatarState.load(file);
            eq(afterUnselect.relative(alice), null, "unselect survives restart");
            eq(afterUnselect.publication(alice, scopeB), null, "unselect leaves no publication for that world");

            check(afterUnselect.publish(alice, scopeA, "folder/a", fp), "publication saved before unselect");
            check(afterUnselect.unpublish(alice, scopeA), "unselect withdraws current-scope publication record");
            check(afterUnselect.remember(alice, "folder/a"), "selection saved before unselect");
            check(afterUnselect.forget(alice), "unselect clears selection");
            ClientAvatarState afterWithdraw = ClientAvatarState.load(file);
            eq(afterWithdraw.relative(alice), null, "unselect selection removed");
            eq(afterWithdraw.publication(alice, scopeA), null, "unselect stops publication restoration");
            check(afterWithdraw.publication(bob, scopeA) != null, "unselect keeps another profile's publication");

            // Legacy "O" records are tolerated on load, ignored, and never written back.
            Path legacyOFile = dir.resolve("client_state_legacy_o.tsv");
            String legacyO = "figura_avatar_sync state v2\n"
                    + "O\t" + bob + "\n"
                    + "S\t" + alice + "\t" + base64Url("folder/a") + "\n"
                    + "P\t" + alice + "\t" + base64Url(scopeA) + "\t" + base64Url("folder/a") + "\t" + fp + "\n"
                    + "O\tnot-a-uuid\n";
            Files.writeString(legacyOFile, legacyO, StandardCharsets.UTF_8);
            ClientAvatarState legacyOState = ClientAvatarState.load(legacyOFile);
            eq(legacyOState.relative(alice), "folder/a", "legacy O record does not prevent selection load");
            check(legacyOState.publication(alice, scopeA) != null, "legacy O record does not prevent publication load");
            eq(legacyOState.publication(alice, scopeB), null, "legacy O record is not restored as a publication");
            check(legacyOState.publish(alice, scopeB, "folder/a", fp), "new publication rewrites legacy state");
            String rewritten = Files.readString(legacyOFile, StandardCharsets.UTF_8);
            check(!hasLegacyO(rewritten), "legacy O records are not written back");
            check(rewritten.contains("S\t" + alice), "selection survives rewrite without legacy O");
            check(rewritten.contains("P\t" + alice), "publication survives rewrite without legacy O");

            Files.write(file, new byte[ClientAvatarState.MAX_FILE_BYTES + 1]);
            eq(ClientAvatarState.load(file).publication(alice, scopeServer), null, "oversized state ignored for publications");

            ClientAvatarState bounded = ClientAvatarState.load(dir.resolve("bounded_pub.tsv"));
            for (int i = 0; i < ClientAvatarState.MAX_RECORDS; i++) {
                check(bounded.publish(bob, "scope-" + i, "folder/a", fp), "publication within bound " + i);
            }
            check(!bounded.publish(bob, "scope-overflow", "folder/a", fp), "publication record bound enforced");
        } finally {
            deleteTree(dir);
        }
    }

    private static void skipWhitespace(String text, int[] pos) {
        while (pos[0] < text.length() && Character.isWhitespace(text.charAt(pos[0]))) pos[0]++;
    }

    private static String readJsonString(String json, int[] pos, String code) {
        check(pos[0] < json.length() && json.charAt(pos[0]) == '"', code + " expected JSON string");
        int i = pos[0] + 1;
        StringBuilder out = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') {
                pos[0] = i;
                return out.toString();
            }
            if (c != '\\') {
                check(c >= 0x20, code + " string contains a raw control character");
                out.append(c);
                continue;
            }
            check(i < json.length(), code + " has an incomplete escape");
            char escaped = json.charAt(i++);
            switch (escaped) {
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case '/' -> out.append('/');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    check(i + 4 <= json.length(), code + " has an incomplete unicode escape");
                    try {
                        out.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                    } catch (NumberFormatException e) {
                        check(false, code + " has an invalid unicode escape");
                    }
                    i += 4;
                }
                default -> check(false, code + " has an invalid escape");
            }
        }
        check(false, code + " has an unterminated JSON string");
        return "";
    }

    private static Map<String, String> readLang(String code) throws IOException {
        String resource = "/assets/figura_avatar_sync/lang/" + code + ".json";
        Map<String, String> entries = new LinkedHashMap<>();
        try (InputStream in = ValidationTests.class.getResourceAsStream(resource)) {
            check(in != null, "translation resource exists: " + resource);
            if (in == null) return entries;
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int[] pos = {0};
            skipWhitespace(json, pos);
            check(pos[0] < json.length() && json.charAt(pos[0]) == '{', code + " language file is a JSON object");
            pos[0]++;
            skipWhitespace(json, pos);
            if (pos[0] < json.length() && json.charAt(pos[0]) == '}') {
                pos[0]++;
            } else {
                while (true) {
                    skipWhitespace(json, pos);
                    String key = readJsonString(json, pos, code);
                    skipWhitespace(json, pos);
                    check(pos[0] < json.length() && json.charAt(pos[0]) == ':', code + " key has a colon: " + key);
                    pos[0]++;
                    skipWhitespace(json, pos);
                    String value = readJsonString(json, pos, code);
                    check(!value.isBlank(), "translation is not blank: " + key);
                    check(entries.put(key, value) == null, "translation key is unique: " + key);
                    skipWhitespace(json, pos);
                    check(pos[0] < json.length(), code + " JSON is not truncated");
                    char separator = json.charAt(pos[0]++);
                    if (separator == '}') break;
                    check(separator == ',', code + " entries are separated by commas: " + key);
                }
            }
            skipWhitespace(json, pos);
            check(pos[0] == json.length(), code + " language file has no trailing data");
        }
        return entries;
    }

    private static int countPlaceholders(String text) {
        int count = 0;
        for (int i = 0; i + 1 < text.length(); i++) {
            if (text.charAt(i) == '%' && text.charAt(i + 1) == 's') count++;
        }
        return count;
    }

    private static void testLocalization() throws IOException {
        Map<String, String> en = readLang("en_us");
        Map<String, String> ru = readLang("ru_ru");
        eq(en.keySet(), new HashSet<>(Messages.ALL), "en_us has exactly the declared translation keys");
        eq(ru.keySet(), en.keySet(), "ru_ru matches every English translation key");
        for (String key : Messages.ALL) {
            check(en.get(key) != null && !en.get(key).isBlank(), "English translation present: " + key);
            check(ru.get(key) != null && !ru.get(key).isBlank(), "Russian translation present: " + key);
        }
        eq(countPlaceholders(en.get(Messages.PUBLISH_ERROR)), 1, "English error template has one placeholder");
        eq(countPlaceholders(ru.get(Messages.PUBLISH_ERROR)), 1, "Russian error template has one placeholder");
    }

    private static void testAssembly() {
        boolean threw = false;
        try { new Assembly(0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "assembly size 0 rejected");
        threw = false;
        try { new Assembly(Wire.MAX_AVATAR + 1); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "assembly size > MAX_AVATAR rejected");
        Assembly a = new Assembly(Wire.CHUNK + 5, 5_000_000_000L);
        byte[] first = new byte[Wire.CHUNK];
        byte[] second = new byte[5];
        check(!a.append(1, first), "wrong position rejected");
        check(!a.append(0, new byte[Wire.CHUNK - 1]), "short chunk rejected");
        check(!a.append(0, new byte[Wire.CHUNK + 1]), "oversized chunk rejected");
        check(a.append(0, first), "first chunk accepted");
        check(!a.complete(), "not complete after first chunk");
        check(!a.append(Wire.CHUNK, new byte[6]), "wrong final length rejected");
        check(!a.append(Wire.CHUNK + 1, second), "wrong offset rejected");
        check(a.append(Wire.CHUNK, second), "final chunk accepted");
        check(a.complete(), "complete after final chunk");
        check(!a.append(Wire.CHUNK + 5, new byte[0]), "empty chunk rejected");
        Assembly exp = new Assembly(10, 1);
        check(exp.expired(System.nanoTime() + 10_000_000L), "expiry reported");
        check(!exp.append(0, new byte[10], System.nanoTime() + 10_000_000L), "append after expiry rejected");
    }

    private static byte[] pngHeader(int width, int height) {
        ByteBuffer b = ByteBuffer.allocate(24);
        b.putLong(0x89504e470d0a1a0aL);
        b.putInt(13);
        b.putInt(0x49484452);
        b.putInt(width);
        b.putInt(height);
        return b.array();
    }

    private static CompoundTag avatarWithTextures(CompoundTag src) {
        CompoundTag tag = new CompoundTag();
        tag.put("models", new CompoundTag());
        CompoundTag textures = new CompoundTag();
        textures.put("src", src);
        tag.put("textures", textures);
        return tag;
    }

    private static CompoundTag validTag() {
        CompoundTag src = new CompoundTag();
        src.putByteArray("skin.png", pngHeader(64, 64));
        return avatarWithTextures(src);
    }

    private static void expectDecodeNull(CompoundTag tag, String label) throws IOException {
        eq(AvatarBytes.decode(AvatarBytes.encode(tag)), null, label);
    }

    private static void testAvatarBytes() throws IOException {
        byte[] good = AvatarBytes.encode(validTag());
        check(good.length >= 2 && (good[0] & 0xff) == 0x1f && (good[1] & 0xff) == 0x8b, "avatar encoded as gzip");
        check(AvatarBytes.decode(good) != null, "valid minimal avatar accepted");
        var legacyOut = new ByteArrayOutputStream();
        try (var legacyData = new DataOutputStream(legacyOut)) {
            NbtIo.write(validTag(), legacyData);
        }
        check(AvatarBytes.decode(legacyOut.toByteArray()) != null, "legacy uncompressed avatar still accepted");
        eq(RelayClient.formatSize(0), "0 B", "admin section formats zero bytes");
        eq(RelayClient.formatSize(1024), "1.0 KiB", "admin section formats KiB");
        eq(RelayClient.formatSize(8 * 1024 * 1024), "8.0 MiB", "admin section formats MiB");
        eq(AvatarBytes.decode(new byte[0]), null, "empty avatar rejected");
        eq(AvatarBytes.decode(new byte[Wire.MAX_AVATAR + 1]), null, "avatar over 8 MiB rejected before parsing");
        eq(AvatarBytes.decode(new byte[]{1, 2, 3}), null, "garbage NBT rejected");
        byte[] trailing = new byte[good.length + 1];
        System.arraycopy(good, 0, trailing, 0, good.length);
        eq(AvatarBytes.decode(trailing), null, "trailing bytes rejected");
        CompoundTag noModels = avatarWithTextures(new CompoundTag());
        noModels.remove("models");
        expectDecodeNull(noModels, "missing models rejected");
        CompoundTag notCompound = new CompoundTag();
        notCompound.put("models", StringTag.valueOf("x"));
        expectDecodeNull(notCompound, "models of wrong NBT type rejected");

        CompoundTag tooMany = new CompoundTag();
        for (int i = 0; i < 257; i++) tooMany.putByteArray("t" + i, pngHeader(1, 1));
        expectDecodeNull(avatarWithTextures(tooMany), "more than 256 textures rejected");
        CompoundTag exactly64 = new CompoundTag();
        for (int i = 0; i < 256; i++) exactly64.putByteArray("t" + i, pngHeader(1, 1));
        check(AvatarBytes.decode(AvatarBytes.encode(avatarWithTextures(exactly64))) != null, "256 textures accepted");

        CompoundTag wrongType = new CompoundTag();
        wrongType.put("x", IntTag.valueOf(1));
        expectDecodeNull(avatarWithTextures(wrongType), "non-byte-array texture rejected");
        CompoundTag missingSrc = new CompoundTag();
        check(AvatarBytes.decode(AvatarBytes.encode(missingSrc)) == null, "textures without src/model rejected");
        CompoundTag texturesNotCompound = new CompoundTag();
        texturesNotCompound.put("models", new CompoundTag());
        texturesNotCompound.put("textures", StringTag.valueOf("x"));
        expectDecodeNull(texturesNotCompound, "non-compound textures rejected");

        CompoundTag shortPng = new CompoundTag();
        shortPng.putByteArray("s", new byte[23]);
        expectDecodeNull(avatarWithTextures(shortPng), "PNG shorter than 24 bytes rejected");
        byte[] badSig = pngHeader(1, 1);
        badSig[0] = 0;
        CompoundTag badSignature = new CompoundTag();
        badSignature.putByteArray("s", badSig);
        expectDecodeNull(avatarWithTextures(badSignature), "bad PNG signature rejected");
        byte[] badLen = pngHeader(1, 1);
        badLen[11] = 0;
        CompoundTag badLength = new CompoundTag();
        badLength.putByteArray("s", badLen);
        expectDecodeNull(avatarWithTextures(badLength), "bad IHDR length rejected");
        byte[] badType = pngHeader(1, 1);
        badType[12] = 0;
        CompoundTag badChunk = new CompoundTag();
        badChunk.putByteArray("s", badType);
        expectDecodeNull(avatarWithTextures(badChunk), "bad PNG chunk type rejected");

        for (int[] dims : new int[][]{{0, 1}, {1, 0}, {2049, 1}, {1, 2049}, {-1, 5}}) {
            CompoundTag src = new CompoundTag();
            src.putByteArray("s", pngHeader(dims[0], dims[1]));
            expectDecodeNull(avatarWithTextures(src), "invalid texture dimensions " + dims[0] + "x" + dims[1]);
        }
        CompoundTag maxDims = new CompoundTag();
        for (int i = 0; i < 4; i++) maxDims.putByteArray("s" + i, pngHeader(2048, 2048));
        check(AvatarBytes.decode(AvatarBytes.encode(avatarWithTextures(maxDims))) != null, "4 x 2048x2048 = 16,777,216 pixels accepted");
        CompoundTag overPixels = new CompoundTag();
        for (int i = 0; i < 5; i++) overPixels.putByteArray("s" + i, pngHeader(2048, 2048));
        expectDecodeNull(avatarWithTextures(overPixels), "pixel budget over 16,777,216 rejected");

        CompoundTag huge = new CompoundTag();
        huge.put("models", new CompoundTag());
        huge.put("textures", new CompoundTag());
        CompoundTag src = new CompoundTag();
        src.putByteArray("huge", new byte[Wire.MAX_AVATAR]);
        CompoundTag tex = new CompoundTag();
        tex.put("src", src);
        huge.put("textures", tex);
        boolean rejected = false;
        try { AvatarBytes.encode(huge); } catch (IOException e) { rejected = true; }
        check(rejected, "encode stops at the 8 MiB wire bound");

        // NBT depth / accounter abuse must return null, not crash.
        CompoundTag deep = new CompoundTag();
        CompoundTag cur = deep;
        for (int i = 0; i < 512; i++) {
            CompoundTag next = new CompoundTag();
            cur.put("a", next);
            cur = next;
        }
        cur.put("models", new CompoundTag());
        byte[] deepBytes = null;
        try { deepBytes = AvatarBytes.encode(deep); } catch (IOException ignored) {}
        if (deepBytes != null) eq(AvatarBytes.decode(deepBytes), null, "missing/abusive nested layout rejected");
    }

    private static void testWireConstantsAndSenderShape() {
        eq(Wire.TYPE.id().getNamespace(), LocalRelay.MOD_ID, "network channel uses the mod ID");
        eq(Wire.CHUNK, 24000, "chunk size retained");
        eq(Wire.MAX_AVATAR, 8 * 1024 * 1024, "avatar limit retained");
        eq(Wire.MAX_PING, 1024, "ping limit retained");
        eq(Wire.MAX_TOTAL_BYTES, 96 * 1024 * 1024, "global memory limit");
        eq(Wire.MAX_PENDING_UPLOADS, 4, "pending upload limit");
        Wire ready = Wire.ready();
        eq(ready.op(), Wire.READY, "ready opcode");
        eq(ready.value(), Wire.MODE_SESSION, "ready mode");
        eq(ready.owner(), Wire.NONE, "ready owner");
        Wire failed = Wire.failed(Wire.FAIL_MEMORY);
        eq(failed.op(), Wire.FAILED, "failed opcode");
        eq(failed.value(), Wire.FAIL_MEMORY, "failed reason");
        eq(Wire.RELOAD_REQUEST, 15, "reload request opcode");
        eq(Wire.ADMIN_RESEND, 16, "admin resend opcode");
        eq(Wire.ADMIN_BLOCK, 17, "admin block opcode");
        eq(Wire.ADMIN_RESEND_ALL, 18, "admin resend-all opcode");
        for (int action : new int[]{Wire.BEGIN, Wire.CHUNK_DATA, Wire.PING, Wire.SYNC_PING, Wire.REMOVE, Wire.RELOAD_REQUEST})
            check(Wire.blockedAction(action), "block prevents outgoing action " + action);
        for (int action : new int[]{Wire.HELLO, Wire.OFF, Wire.ADMIN_REQUEST, Wire.ADMIN_BLOCK, Wire.ADMIN_PREVIEW})
            check(!Wire.blockedAction(action), "session and permission-checked actions remain available " + action);
        eq(Wire.ADMIN_CLEAR_ALL, 19, "admin clear-all opcode");
        eq(RelayServer.ADMIN_NODE_NAME, "figura_avatar_sync.admin", "admin permission node name");
        eq(RelayServer.ADMIN_NODE.getNodeName(), "figura_avatar_sync.admin", "admin permission node id");
    }

    public static void main(String[] args) throws Exception {
        List<String> groups = new ArrayList<>();
        FrameEvents frame = new FrameEvents();
        Object avatar = new Object();
        for (int limb = 0; limb < 6; limb++)
            eq(frame.claim(avatar), limb == 0, "one Lua render pair per frame for limb " + limb);
        check(frame.claim(new Object()), "a second avatar gets its own render events");
        frame.beginFrame();
        check(frame.claim(avatar), "new frame permits animation again");
        groups.add("ragdoll frame events");
        for (double size : new double[]{.6, .7, .8, .9, 1, 1.5}) {
            double foot = RigSupport.shift(size, 1, 0, 0) - size * 23.9 * .9375 / 16;
            check(Math.abs(foot + 23.9 * .9375 / 16) < 1e-8, "upright foot height " + size);
            check(Math.abs(RigSupport.shift(size, 0, 0, 1)) < .13, "prone support " + size);
        }
        groups.add("ragdoll support plane");
        var limbs = new LimbBudget();
        var owner = new Object();
        eq(limbs.remaining(owner, Integer.MAX_VALUE), 100_000, "cap infinity");
        eq(limbs.remaining(owner, 0), 0, "blocked");
        eq(limbs.remaining(owner, 512), 512, "low trust");
        for (int i = 0; i < 6; i++) {
            eq(limbs.remaining(owner, 100_000), 100_000 - i * 16_000, "shared across limbs");
            limbs.charge(owner, 16_000);
        }
        eq(limbs.remaining(owner, 100_000), 4000, "six limbs charged");
        eq(limbs.remaining(owner, 50_000), 0, "reduced trust within frame");
        limbs.charge(owner, Integer.MAX_VALUE);
        eq(limbs.remaining(owner, 100_000), 0, "no overflow");
        eq(limbs.remaining(new Object(), 100_000), 100_000, "other avatar");
        limbs.beginFrame();
        eq(limbs.remaining(owner, 100_000), 100_000, "next frame");
        groups.add("Sable complexity");
        testDelivery(); groups.add("paced delivery");
        testWriter(); groups.add("background storage");
        testMemoryBudget(); groups.add("memory budget");
        testClientAvatarState(); groups.add("client avatar selection state");
        testAvatarFingerprint(); groups.add("avatar fingerprint");
        testClientPublicationState(); groups.add("client publication state");
        testAssembly(); groups.add("assembly/timeouts");
        testAvatarBytes(); groups.add("avatar NBT/texture limits");
        testWireConstantsAndSenderShape(); groups.add("wire constants");
        testLocalization(); groups.add("en/ru localization");
        System.out.println("VALIDATION_TESTS_PASS groups=" + groups.size() + " checks=" + checks + " [" + String.join(", ", groups) + "]");
    }
}
