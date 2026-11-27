package net.cnkd.titles;

import java.nio.file.*;
import java.util.List;
import java.util.Objects;

public final class TitleStoreTest {
    public static void main(String[] args) throws Exception {
        Path folder = Files.createTempDirectory("cnkd-title-store-");
        try {
            long now = System.currentTimeMillis();
            String a = TitleStore.key("device-a"), b = TitleStore.key("device-b");
            var store = new TitleStore(folder);
            equal(null, store.resolve(a, now));
            store.configure("enabled", "true", "fixture");
            store.configure("self", "MEMBERS", "fixture");
            store.putStyle("pioneer", "先锋", "8", "6", "fixture");
            store.grant(List.of(a, b), "pioneer", now + 10_000, "fixture");
            store.putStyle("pioneer", "新版", "3", "4", "fixture");
            equal("先锋", store.resolve(a, now).title());
            equal(8, store.resolve(a, now).nameColor());
            equal(null, store.resolve(a, now + 10_000));
            store.manage(a, "member", "1", "", "fixture", now);
            rejected(() -> store.player(a, "set", "官​方", now));
            rejected(() -> store.player(a, "set", "［管理员］", now));
            rejected(() -> store.player(b, "set", "拒绝", now));
            store.player(a, "set", "远航", now);
            rejected(() -> store.player(a, "set", "重试", now + 500));
            store.player(a, "nick", "新昵称", now);
            store.player(a, "color", "2 9", now);
            store.player(a, "use", "admin", now);
            equal("先锋", store.resolve(a, now).title());
            store.player(a, "use", "self", now);
            store.manage(a, "rank", "黄金", "4", "fixture", now);
            store.configure("color-priority", "RANK_FIRST", "fixture");
            equal(4, store.resolve(a, now).nameColor());
            store.player(a, "hide-rank", "", now);
            equal(2, store.resolve(a, now).nameColor());
            store.player(a, "hide", "", now);
            equal("", store.resolve(a, now).title());
            equal(9, store.resolve(a, now).chatColor());
            store.player(a, "show", "", now);
            equal("远航", store.resolve(a, now).title());
            store.manage(a, "freeze", "", "", "fixture", now);
            equal("先锋", store.resolve(a, now).title());
            equal("", store.resolve(a, now).nickname());
            store.manage(a, "unfreeze", "", "", "fixture", now);
            store.configure("blocked", "远航", "fixture");
            equal("先锋", store.resolve(a, now).title());
            var restored = new TitleStore(folder);
            equal(store.revision(), restored.revision());
            equal("新昵称", restored.resolve(a, now).nickname());
            equal("", restored.resolve(b, now).nickname());
            restored.styleEnabled("pioneer", false, "fixture");
            equal(null, restored.resolve(b, now));
            restored.styleEnabled("pioneer", true, "fixture");
            equal("先锋", restored.resolve(b, now).title());
            restored.manage(b, "revoke", "", "", "fixture", now);
            equal(null, restored.resolve(b, now));
            long beforeRollback = restored.revision();
            restored.restore("fixture rollback");
            equal(beforeRollback+1, restored.revision());
            equal("先锋", restored.resolve(b, now).title());
            if (restored.audit().contains("暂无审计")) throw new AssertionError("Audit not recorded");
            System.out.println("PASS: authorization, expiry, style revision, two colors, precedence, visibility, moderation, freeze, persistence and audit");
        } finally {
            try (var files = Files.list(folder)) { for (Path file : files.toArray(Path[]::new)) Files.deleteIfExists(file); }
            Files.deleteIfExists(folder);
        }
    }

    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    @FunctionalInterface private interface Action { void apply() throws Exception; }
    private static void rejected(Action command) throws Exception {
        try { command.apply(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected command to be rejected");
    }
}
