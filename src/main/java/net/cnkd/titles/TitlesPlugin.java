package net.cnkd.titles;

import net.rwhps.server.plugin.api.CnkdPlugin;
import net.rwhps.server.plugin.api.PlayerAppearance;
import net.rwhps.server.plugin.api.PluginContext;
import net.rwhps.server.plugin.api.PluginPlayerPresentation;
import net.rwhps.server.plugin.api.command.CommandInvocation;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public final class TitlesPlugin implements CnkdPlugin {
    private static final String PLAYER_HELP = ".ch set 称号 | .ch use self/admin/auto | .ch reset | .ch hide/show | .ch nick 昵称/- | .ch color 名单色 聊天色";
    private static final String ADMIN_HELP = "titles players/styles/status/audit | titles inspect 目标 | titles preview 动作… | titles apply 确认码";
    private final ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(64);
    private final AtomicBoolean running = new AtomicBoolean();
    private final Map<String, Preview> previews = new LinkedHashMap<>();
    private PluginContext context;
    private PluginPlayerPresentation presentation;
    private TitleStore store;
    private PluginPlayerPresentation.Result lastResult = PluginPlayerPresentation.Result.DEFERRED;

    @FunctionalInterface private interface Change { void apply() throws IOException; }
    private static final class Preview {
        final long revision, expires;
        final Change change;
        Preview(long revision, long expires, Change change) { this.revision=revision;this.expires=expires;this.change=change; }
    }

    @Override public void onEnable(PluginContext context) throws IOException {
        this.context = context;
        store = new TitleStore(context.dataDirectory());
        presentation = context.playerPresentation();
        context.commands().registerPlayer("ch", "[操作] [内容...]", "个人称号与昵称", invocation -> enqueue(invocation, () -> player(invocation, false)));
        context.commands().registerPlayer("dw", "[操作]", "查看或隐藏段位前缀", invocation -> enqueue(invocation, () -> player(invocation, true)));
        context.commands().registerConsole("titles", "[操作] [参数...]", "单房间称号管理", invocation -> enqueue(invocation, () -> console(invocation)));
    }

    @Override public void onReady() {
        context.scheduler().scheduleRepeating("titles-refresh", 0, 500, this::tick);
        context.logger().info("单房间称号已加载 · " + store.status());
    }

    @Override public void onDisable() { queue.clear(); }

    private void enqueue(CommandInvocation invocation, Change command) {
        if (!queue.offer(() -> {
            try { command.apply(); }
            catch (IllegalArgumentException | IllegalStateException rejected) { invocation.reply("称号操作未完成：" + rejected.getMessage()); }
            catch (IOException error) { context.logger().error("称号数据保存失败", error);invocation.reply("称号数据保存失败，原配置仍有效"); }
        })) invocation.reply("称号系统繁忙，请稍后重试");
    }

    private void tick() {
        if (!running.compareAndSet(false, true)) return;
        try {
            for (int i = 0; i < 4; i++) {
                Runnable task = queue.poll();
                if (task == null) break;
                task.run();
            }
            refresh();
        } finally { running.set(false); }
    }

    private void refresh() {
        var appearances = new HashMap<String, PlayerAppearance>();
        long now = System.currentTimeMillis();
        for (var player : context.server().players()) {
            if (!player.connected() || player.id().isBlank()) continue;
            var display = store.resolve(TitleStore.key(player.id()), now);
            if (display != null) appearances.put(player.id(), display);
        }
        lastResult = presentation.replace(appearances);
    }

    private void player(CommandInvocation invocation, boolean rank) throws IOException {
        var identity = invocation.player().orElseThrow().id();
        // A queued command can outlive its connection. Never act for a different UID occupying the slot.
        if (context.server().players().stream().noneMatch(p -> p.connected() && p.id().equals(identity))) return;
        String ref = TitleStore.key(identity);
        var args = invocation.arguments();
        String action = args.isEmpty() ? "help" : args.get(0).toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        if (action.equals("help")) {
            invocation.reply(store.status(ref, now) + "\n" + (rank ? ".dw hide/show · 只控制段位前缀" : PLAYER_HELP));
            return;
        }
        if (rank && !Set.of("hide", "show").contains(action)) throw new IllegalArgumentException("用法 .dw hide/show");
        store.player(ref, rank ? action + "-rank" : action, args.size() == 2 ? args.get(1).strip() : "", now);
        refresh();
        invocation.reply("已保存 · " + phase(lastResult));
    }

    private static String phase(PluginPlayerPresentation.Result result) {
        switch (result) {
            case APPLIED: return "战役室外观已应用";
            case REFRESH_PENDING: return "正在刷新战役室名单";
            default: return "返回战役室后生效";
        }
    }

    private void console(CommandInvocation invocation) throws IOException {
        var args = invocation.arguments();
        String command = args.isEmpty() ? "help" : args.get(0);
        String payload = args.size() > 1 ? args.get(1).strip() : "";
        long now = System.currentTimeMillis();
        switch (command) {
            case "help": invocation.reply(ADMIN_HELP);break;
            case "status": invocation.reply(store.status() + " · " + phase(lastResult));break;
            case "styles": invocation.reply(store.styles());break;
            case "audit": invocation.reply(store.audit());break;
            case "players":
                var rows = new ArrayList<String>();
                for (var player : context.server().players()) if (player.connected() && !player.id().isBlank())
                    rows.add("#" + (player.slot() + 1) + " " + player.name() + " ref:" + TitleStore.key(player.id()));
                invocation.reply(rows.isEmpty() ? "暂无在线真人" : String.join("\n", rows));break;
            case "inspect": invocation.reply(store.status(target(payload), now));break;
            case "preview": preview(invocation, payload, now);break;
            case "apply":
                var item = previews.remove(payload);
                if (item == null || item.expires <= now || item.revision != store.revision())
                    throw new IllegalArgumentException("预览已过期或有其他修改，请重新预览");
                item.change.apply();refresh();invocation.reply("已保存 · 修订 " + store.revision() + " · " + phase(lastResult));break;
            default: throw new IllegalArgumentException(ADMIN_HELP);
        }
    }

    private String target(String token) {
        if (token.startsWith("uid:")) return TitleStore.key(token.substring(4));
        if (token.startsWith("ref:") && token.substring(4).matches("[a-f0-9]{64}")) return token.substring(4);
        if (token.matches("#[0-9]{1,3}")) {
            int slot = Integer.parseInt(token.substring(1)) - 1;
            return context.server().players().stream().filter(p -> p.connected() && p.slot() == slot && !p.id().isBlank())
                .map(p -> TitleStore.key(p.id())).findFirst().orElseThrow(() -> new IllegalArgumentException("该位置没有在线真人"));
        }
        throw new IllegalArgumentException("目标使用 #位置、ref:玩家引用或 uid:游戏UID");
    }

    private void preview(CommandInvocation invocation, String payload, long now) throws IOException {
        int separator = payload.indexOf(" -- ");
        if (separator < 1) throw new IllegalArgumentException("用法 titles preview <动作参数> -- <原因>");
        String reason = payload.substring(separator + 4).strip();
        if (reason.isBlank() || reason.length() > 100) throw new IllegalArgumentException("请填写 1～100 字原因");
        String[] values = payload.substring(0, separator).strip().split("\\s+");
        String command = values[0];
        Change work;
        String summary;
        switch (command) {
            case "rollback":
                exactly(values, 1);store.requireBackup();
                work = () -> store.restore(reason);summary="恢复上一个已保存状态，审计记录保留";break;
            case "config":
                atLeast(values, 3);
                String setting = String.join(" ", Arrays.copyOfRange(values, 2, values.length));
                TitleStore.validateConfig(values[1], setting);
                work = () -> store.configure(values[1], setting, reason);summary=values[1]+" → "+setting;break;
            case "style":
                exactly(values, 5);TitleStore.styleId(values[1]);TitleStore.text(values[2].equals("-")?"":values[2],false);TitleStore.color(values[3]);TitleStore.color(values[4]);
                work = () -> store.putStyle(values[1], values[2], values[3], values[4], reason);summary=values[1]+" · "+values[2]+" · "+values[3]+"/"+values[4];break;
            case "style-on": case "style-off":
                exactly(values, 2);store.requireStyle(values[1], false);
                work = () -> store.styleEnabled(values[1], command.equals("style-on"), reason);summary=command+" "+values[1];break;
            case "grant":
                exactly(values, 4);
                List<String> refs = Arrays.stream(values[1].split(",",-1)).map(this::target).collect(java.util.stream.Collectors.toList());
                store.requireStyle(values[2], true);
                long until = TitleStore.expiry(values[3], now);
                work = () -> store.grant(refs, values[2], until, reason);summary=refs.size()+" 名 · "+values[2]+" · "+values[3];break;
            case "revoke": case "freeze": case "unfreeze": case "clear": case "member": case "rank": case "nickname":
                exactly(values, command.equals("rank") ? 4 : Set.of("member","nickname").contains(command) ? 3 : 2);
                String ref = target(values[1]), input = values.length > 2 ? values[2] : "", extra = values.length > 3 ? values[3] : "";
                if (command.equals("member") && !input.equals("off")) TitleStore.expiry(input, now);
                if (command.equals("nickname") || command.equals("rank")) TitleStore.text(input.equals("-")?"":input,command.equals("nickname"));
                if (command.equals("rank")) TitleStore.color(extra);
                work = () -> store.manage(ref, command, input, extra, reason, now);summary=command+" · "+ref.substring(0,12)+" · "+input;break;
            default: throw new IllegalArgumentException("动作 config/style/style-on/style-off/grant/revoke/clear/freeze/unfreeze/member/rank/nickname/rollback");
        }
        previews.values().removeIf(item -> item.expires <= now);
        if (previews.size() >= 16) previews.remove(previews.keySet().iterator().next());
        String token=UUID.randomUUID().toString();previews.put(token,new Preview(store.revision(),now+60_000,work));
        invocation.reply("预览 · "+summary+"\n60 秒内确认：titles apply "+token);
    }

    private static void exactly(String[] items, int expected) {
        if (items.length != expected) throw new IllegalArgumentException("操作参数数量不正确");
    }
    private static void atLeast(String[] items, int expected) {
        if (items.length < expected) throw new IllegalArgumentException("操作参数不足");
    }
}
