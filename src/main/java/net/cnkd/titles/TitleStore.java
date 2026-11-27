package net.cnkd.titles;

import net.rwhps.server.plugin.api.PlayerAppearance;
import net.rwhps.server.plugin.api.PlayerAppearance.Order;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.*;
import java.util.function.Consumer;

final class TitleStore {
    private static final int MAX_FILE = 4 * 1024 * 1024;
    private static final long MAX_DURATION_HOURS = 24L * 365 * 5;
    private static final int AUDIT_LIMIT = 400;
    private static final Set<String> SETTINGS = Set.of("enabled", "self", "cooldown", "blocked", "order", "color-priority");
    private final Path file;
    private final Path previous;
    private Properties data;

    TitleStore(Path directory) throws IOException {
        Files.createDirectories(directory);
        file = directory.resolve("titles.properties");
        previous = directory.resolve("titles.previous.properties");
        data = Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? load(file) : defaults();
    }

    private static Properties defaults() {
        var properties = new Properties();
        properties.setProperty("schema", "1");
        properties.setProperty("revision", "0");
        return properties;
    }

    static String key(String identity) {
        if (identity.isBlank() || identity.length() > 256 || identity.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("无效游戏 UID");
        return hash(identity.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            var result = new StringBuilder(64);
            for (byte b : digest) result.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static String styleId(String id) {
        if (!id.matches("[a-z0-9_-]{1,32}")) throw new IllegalArgumentException("样式 ID 使用 1～32 个小写字母、数字、下划线或短横线");
        return id;
    }

    private static String subject(String key) {
        if (!key.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("无效玩家引用");
        return "player." + key + ".";
    }

    static Integer color(String value) {
        if (value.equals("auto")) return null;
        if (!value.matches("[0-9]")) throw new IllegalArgumentException("颜色使用 auto 或原版色号 0～9");
        return Integer.valueOf(value);
    }

    static long expiry(String value, long now) {
        if (value.equals("permanent")) return 0;
        long hours = Long.parseLong(value);
        if (hours < 1 || hours > MAX_DURATION_HOURS) throw new IllegalArgumentException("期限使用 1～43800 小时或 permanent");
        return now + hours * 3_600_000L;
    }

    static String text(String value, boolean nickname) {
        var checked = new PlayerAppearance(nickname ? "" : value, "", nickname ? value : "", null, null, Order.RANK_THEN_MANUAL);
        return nickname ? checked.nickname() : checked.title();
    }

    private static String value(Properties p, String key, String fallback) { return p.getProperty(key, fallback); }
    private static boolean on(Properties p, String key) { return value(p, key, "false").equals("true"); }
    private static long number(Properties p, String key) { return Long.parseLong(value(p, key, "0")); }
    private static boolean active(long until, long now) { return until == 0 || until > now; }
    private static String fallback(String primary, String alternate) { return primary.isEmpty() ? alternate : primary; }
    private static Integer fallback(Integer primary, Integer alternate) { return primary == null ? alternate : primary; }

    private static String policyText(Properties p, String input, boolean nickname) {
        String checked = text(input, nickname);
        String lower = checked.toLowerCase(Locale.ROOT);
        for (String term : ("管理员,官方,系统消息," + value(p, "settings.blocked", "")).split(",")) {
            String normalized = Normalizer.normalize(term, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty() && lower.contains(normalized)) throw new IllegalArgumentException("包含保留词或禁用词");
        }
        return checked;
    }

    private static String acceptedText(Properties p, String input, boolean nickname) {
        try { return policyText(p, input, nickname); }
        catch (IllegalArgumentException invalid) { return ""; }
    }

    synchronized long revision() { return number(data, "revision"); }

    private void change(String actor, String reason, Consumer<Properties> mutation) throws IOException {
        if (reason.isBlank() || reason.length() > 160 || reason.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("请填写 1～160 字操作原因");
        var next = new Properties();
        next.putAll(data);
        mutation.accept(next);
        long revision = revision() + 1;
        next.setProperty("revision", Long.toString(revision));
        next.setProperty("audit." + revision, java.time.Instant.now() + " " + actor + " " + reason);
        next.remove("audit." + (revision - AUDIT_LIMIT));
        write(previous, data);
        write(file, next);
        data = next;
    }

    private static void write(Path target, Properties properties) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "titles-", ".tmp");
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                properties.store(Channels.newOutputStream(channel), "CNKD single-room titles / schema 1");
                if (channel.size() > MAX_FILE) throw new IOException("Title store capacity reached");
                channel.force(true);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temp); }
    }

    private static Properties load(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_FILE)
            throw new IOException("Title configuration is unavailable or too large");
        var result = new Properties();
        try (var input = Files.newInputStream(path)) { result.load(input); }
        try {
            if (!"1".equals(result.getProperty("schema")) || !result.containsKey("revision") || number(result, "revision") < 0)
                throw new IllegalArgumentException("Unknown title configuration revision");
            for (String key : result.stringPropertyNames()) validateStored(key, result.getProperty(key));
            return result;
        } catch (IllegalArgumentException invalid) { throw new IOException("称号配置格式无效", invalid); }
    }

    private static void validateStored(String key, String input) {
        if (Set.of("schema", "revision").contains(key) || key.matches("audit\\.[0-9]+")) return;
        if (key.startsWith("settings.")) { validateConfig(key.substring(9), input); return; }
        if (!key.matches("(?:player\\.[a-f0-9]{64}|style\\.[a-z0-9_-]{1,32}(?:\\.[0-9]+)?)\\.[a-z-]+"))
            throw new IllegalArgumentException("未知配置字段");
        switch (key.substring(key.lastIndexOf('.') + 1)) {
            case "frozen": case "hide-title": case "hide-rank": case "disabled":
                if (!Set.of("true", "false").contains(input)) throw new IllegalArgumentException("无效开关");break;
            case "member": case "until": case "style-revision": case "latest": case "set-changed": case "nick-changed":
                if (Long.parseLong(input)<0) throw new IllegalArgumentException("无效时间或版本");break;
            case "title": case "rank": text(input,false);break;
            case "nickname": case "admin-nickname": text(input,true);break;
            case "style": styleId(input);break;
            case "name": case "chat": case "name-color": case "chat-color": case "rank-color": color(input);break;
            case "source":
                if (!Set.of("SELF","ADMIN","AUTO").contains(input)) throw new IllegalArgumentException("无效称号来源");break;
            default: throw new IllegalArgumentException("未知配置字段");
        }
    }

    synchronized void requireBackup() throws IOException { load(previous); }

    synchronized void restore(String reason) throws IOException {
        var old = load(previous);
        change("console", "rollback · " + reason, current -> {
            current.keySet().removeIf(key -> !key.toString().startsWith("audit."));
            old.forEach((key, value) -> {
                if (!key.toString().startsWith("audit.")) current.put(key, value);
            });
        });
    }

    private static String grantedStyle(Properties p, String player, long now) {
        String id = value(p, player + "style", "");
        if (id.isEmpty() || !active(number(p, player + "until"), now) || on(p, "style." + id + ".disabled")) return "";
        return "style." + id + "." + number(p, player + "style-revision") + ".";
    }

    private static boolean mayEdit(Properties p, String player, long now) {
        String audience = value(p, "settings.self", "OFF");
        return on(p, "settings.enabled") && !on(p, player + "frozen") &&
            (audience.equals("ALL") || audience.equals("MEMBERS") && p.containsKey(player + "member") && active(number(p, player + "member"), now));
    }

    synchronized PlayerAppearance resolve(String reference, long now) {
        if (!on(data, "settings.enabled")) return null;
        String p = subject(reference), style = grantedStyle(data, p, now);
        boolean editable = mayEdit(data, p, now);
        String admin = style.isEmpty() ? "" : value(data, style + "title", "");
        String own = editable ? acceptedText(data, value(data, p + "title", ""), false) : "";
        String source = value(data, p + "source", "AUTO");
        String title = on(data, p + "hide-title") ? "" : source.equals("ADMIN") ? admin : fallback(own, admin);
        String rank = on(data, p + "hide-rank") ? "" : value(data, p + "rank", "");
        Order order = Order.valueOf(value(data, "settings.order", "RANK_THEN_MANUAL"));
        if (order == Order.MANUAL_ONLY) rank = "";
        if (order == Order.RANK_ONLY) title = "";
        String nickname = editable ? acceptedText(data, value(data, p + "nickname", ""), true) : "";
        if (!on(data, p + "frozen")) nickname = fallback(nickname, value(data, p + "admin-nickname", ""));
        Integer adminName = style.isEmpty() ? null : color(value(data, style + "name", "auto"));
        Integer adminChat = style.isEmpty() ? null : fallback(color(value(data, style + "chat", "auto")), adminName);
        Integer name = fallback(editable ? color(value(data, p + "name-color", "auto")) : null, adminName);
        Integer chat = fallback(editable ? color(value(data, p + "chat-color", "auto")) : null, adminChat);
        Integer rankColor = rank.isEmpty() ? null : color(value(data, p + "rank-color", "auto"));
        String priority = value(data, "settings.color-priority", "MANUAL_FIRST");
        if (priority.equals("RANK_FIRST")) { name = fallback(rankColor, name); chat = fallback(rankColor, chat); }
        if (priority.equals("MANUAL_FIRST")) { name = fallback(name, rankColor); chat = fallback(chat, rankColor); }
        if (title.isEmpty() && rank.isEmpty() && nickname.isEmpty() && name == null && chat == null) return null;
        return new PlayerAppearance(title, rank, nickname, name, chat, order);
    }

    synchronized void player(String reference, String action, String input, long now) throws IOException {
        String prefix = subject(reference);
        switch (action) {
            case "hide": case "show": case "hide-rank": case "show-rank":
                String field = action.endsWith("-rank") ? "hide-rank" : "hide-title";
                change(reference, action, p -> p.setProperty(prefix + field, Boolean.toString(action.startsWith("hide"))));
                return;
            default: break;
        }
        if (!mayEdit(data, prefix, now)) throw new IllegalArgumentException("当前没有自助外观资格或已被冻结");
        switch (action) {
            case "set": case "nick":
                boolean nickname = action.equals("nick");
                String text = policyText(data, input.equals("-") ? "" : input, nickname);
                if (!nickname && text.isEmpty()) throw new IllegalArgumentException("请填写称号，清除使用 .ch reset");
                String stamp = prefix + action + "-changed";
                if (!text.isEmpty() && now - number(data, stamp) < 1000 * Long.parseLong(value(data, "settings.cooldown", "60")))
                    throw new IllegalArgumentException("修改冷却中，请稍后再试");
                change(reference, action, p -> {
                    p.setProperty(prefix + (nickname ? "nickname" : "title"), text);
                    if (!nickname) p.setProperty(prefix + "source", "SELF");
                    if (!text.isEmpty()) p.setProperty(stamp, Long.toString(now));
                });
                break;
            case "use":
                var preferred = input.toUpperCase(Locale.ROOT);
                if (!Set.of("ADMIN", "SELF", "AUTO").contains(preferred)) throw new IllegalArgumentException("来源使用 admin、self 或 auto");
                if (preferred.equals("ADMIN") && grantedStyle(data, prefix, now).isEmpty()) throw new IllegalArgumentException("当前无管理员称号授权");
                if (preferred.equals("SELF") && acceptedText(data, value(data, prefix + "title", ""), false).isEmpty()) throw new IllegalArgumentException("请先设置有效的个人称号");
                change(reference, action, p -> p.setProperty(prefix + "source", preferred));
                break;
            case "reset": change(reference, action, p -> { p.remove(prefix + "title");p.remove(prefix + "source"); });break;
            case "color":
                String[] colors = input.split("\\s+");
                if (colors.length != 2) throw new IllegalArgumentException("用法 .ch color 名单色 聊天色");
                color(colors[0]);color(colors[1]);
                change(reference, action, p -> {p.setProperty(prefix + "name-color",colors[0]);p.setProperty(prefix + "chat-color",colors[1]);});
                break;
            default: throw new IllegalArgumentException("未知称号指令");
        }
    }

    synchronized void configure(String field, String input, String reason) throws IOException {
        validateConfig(field,input);
        change("console", field + " · " + reason, p -> p.setProperty("settings." + field, input.equals("-") ? "" : input));
    }

    static void validateConfig(String field, String input) {
        if (!SETTINGS.contains(field)) throw new IllegalArgumentException("未知外观设置");
        if (field.equals("enabled") && !Set.of("true", "false").contains(input)
            || field.equals("self") && !Set.of("OFF", "MEMBERS", "ALL").contains(input)
            || field.equals("color-priority") && !Set.of("MANUAL_FIRST", "RANK_FIRST", "MANUAL_ONLY").contains(input))
            throw new IllegalArgumentException("设置项取值无效");
        if (field.equals("order")) Order.valueOf(input);
        if (field.equals("blocked") && (input.length() > 512 || input.codePoints().anyMatch(Character::isISOControl)))
            throw new IllegalArgumentException("禁用词配置无效");
        if (field.equals("cooldown") && (Long.parseLong(input) < 0 || Long.parseLong(input) > 3600)) throw new IllegalArgumentException("冷却秒数范围 0～3600");
    }

    synchronized long putStyle(String id, String title, String name, String chat, String reason) throws IOException {
        String style = "style." + styleId(id) + ".";
        String label = text(title.equals("-") ? "" : title, false);
        color(name); color(chat);
        long next = number(data, style + "latest") + 1;
        change("console", "style " + id + " · " + reason, p -> {
            p.setProperty(style + "latest", Long.toString(next));p.setProperty(style + next + ".title", label);
            p.setProperty(style + next + ".name", name);p.setProperty(style + next + ".chat", chat);
        });
        return next;
    }

    synchronized void styleEnabled(String id, boolean enabled, String reason) throws IOException {
        String style = "style." + styleId(id) + ".";
        requireStyle(id,false);
        change("console", "style " + id + " · " + reason, p -> p.setProperty(style + "disabled", Boolean.toString(!enabled)));
    }

    synchronized void requireStyle(String id,boolean enabled) {
        String style = "style." + styleId(id) + ".";
        if (number(data, style + "latest") == 0 || enabled && on(data,style+"disabled"))
            throw new IllegalArgumentException("样式不存在或已停用");
    }

    synchronized String styles() {
        var rows = new ArrayList<String>();
        for (String key : new TreeSet<>(data.stringPropertyNames())) if (key.startsWith("style.") && key.endsWith(".latest")) {
            String id = key.substring(6, key.length()-7), style = "style." + id + ".";
            long revision = number(data, key);
            rows.add(id + " #" + revision + " " + value(data, style + revision + ".title", "") + (on(data, style + "disabled") ? " [停用]" : ""));
        }
        return rows.isEmpty() ? "暂无样式" : String.join("\n", rows);
    }

    synchronized String status(String reference, long now) {
        var result = resolve(reference, now);
        String prefix = subject(reference);
        String status = result == null ? "当前使用原版外观" : "称号 " + fallback(result.title(),"无") + " · 段位 " + fallback(result.rank(),"无") + " · 昵称 " + fallback(result.nickname(),"客户端原昵称") + " · 颜色 " + result.nameColor() + "/" + result.chatColor();
        return status + " · " + (on(data,prefix+"frozen")?"已冻结":mayEdit(data,prefix,now)?"可自助":"无自助资格");
    }

    synchronized String status() {
        return "修订 " + revision() + " · 外观 " + (on(data, "settings.enabled") ? "启用" : "关闭") + " · 自助 " + value(data, "settings.self", "OFF");
    }

    synchronized void grant(List<String> references, String id, long until, String reason) throws IOException {
        if (references.isEmpty() || references.size() > 100 || new HashSet<>(references).size() != references.size()) throw new IllegalArgumentException("授权目标须为 1～100 个不同玩家");
        var players = new ArrayList<String>();for (String ref : references) players.add(subject(ref));
        String style = "style." + styleId(id) + ".";
        long latest = number(data, style + "latest");
        if (latest == 0 || on(data, style + "disabled")) throw new IllegalArgumentException("样式不存在或已停用");
        change("console", "grant " + id + " · " + reason, p -> {
            for (String player : players) {
                p.setProperty(player + "style", id);p.setProperty(player + "style-revision", Long.toString(latest));
                p.setProperty(player + "until", Long.toString(until));
            }
        });
    }

    synchronized void manage(String reference, String action, String input, String extra, String reason, long now) throws IOException {
        String player = subject(reference);
        switch (action) {
            case "revoke": change("console", action + " · " + reason, p -> {p.remove(player+"style");p.remove(player+"style-revision");p.remove(player+"until");});break;
            case "clear": change("console", action + " · " + reason, p -> {p.remove(player+"title");p.remove(player+"nickname");p.remove(player+"name-color");p.remove(player+"chat-color");p.remove(player+"source");});break;
            case "freeze": case "unfreeze": change("console", action + " · " + reason, p -> p.setProperty(player + "frozen", Boolean.toString(action.equals("freeze"))));break;
            case "member":
                long end = input.equals("off") ? -1 : expiry(input, now);
                change("console", action + " · " + reason, p -> {if (end < 0) p.remove(player + "member");else p.setProperty(player + "member", Long.toString(end));});break;
            case "rank":
                String label = text(input.equals("-") ? "" : input, false);color(extra);
                change("console", action + " · " + reason, p -> {p.setProperty(player + "rank", label);p.setProperty(player + "rank-color", extra);});break;
            case "nickname":
                String nickname = text(input.equals("-") ? "" : input, true);
                change("console", action + " · " + reason, p -> p.setProperty(player + "admin-nickname", nickname));break;
            default: throw new IllegalArgumentException("未知管理动作");
        }
    }

    synchronized String audit() {
        var lines = new ArrayList<String>();
        for(long n=revision();n>Math.max(0,revision()-8);n--) if(data.containsKey("audit."+n))lines.add("#"+n+" "+data.getProperty("audit."+n));
        return lines.isEmpty()?"暂无审计":String.join("\n",lines);
    }
}
