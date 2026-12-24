package com.hotpotato.command;

import com.hotpotato.HotPotatoPlugin;
import com.hotpotato.data.PlayerStats;
import com.hotpotato.data.StatsRepository;
import com.hotpotato.game.MatchOutcome;
import com.hotpotato.matchmaking.MatchMapDefinition;
import com.hotpotato.matchmaking.MatchmakingManager;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class HotPotatoCommand implements TabExecutor {
    private static final List<String> PLAYER_SUBCOMMANDS =
            List.of("join", "leave", "spectate-exit", "list", "stats", "help");
    private static final List<String> ADMIN_SUBCOMMANDS = List.of(
            "wait", "return", "waittime", "reload", "check", "map", "instance");

    private final HotPotatoPlugin plugin;
    private final StatsRepository statsRepository;
    private final MatchmakingManager matchmaking;

    public HotPotatoCommand(
            HotPotatoPlugin plugin, StatsRepository statsRepository, MatchmakingManager matchmaking) {
        this.plugin = plugin;
        this.statsRepository = statsRepository;
        this.matchmaking = matchmaking;
    }

    static List<String> playerSubcommands() {
        return PLAYER_SUBCOMMANDS;
    }

    static List<String> adminSubcommands() {
        return ADMIN_SUBCOMMANDS;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            return help(sender);
        }
        String subcommand = args[0].toLowerCase(Locale.ROOT);
        return switch (subcommand) {
            case "join" -> join(sender, args);
            case "leave" -> leave(sender, args);
            case "spectate-exit" -> spectateExit(sender, args);
            case "list" -> list(sender, args);
            case "stats" -> stats(sender, args);
            case "help" -> help(sender);
            case "wait" -> waitCommand(sender, args);
            case "return" -> returnPoint(sender, args);
            case "waittime" -> waitTime(sender, args);
            case "reload" -> reload(sender, args);
            case "check" -> check(sender, args);
            case "map" -> map(sender, args);
            case "instance" -> instance(sender, args);
            default -> {
                plugin.messages().send(sender, "unknown-command");
                yield true;
            }
        };
    }

    private boolean join(CommandSender sender, String[] args) {
        if (!requirePlay(sender)) {
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "player-only");
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl join");
            return true;
        }
        if (matchmaking == null) {
            plugin.messages().send(sender, "matchmaking-not-ready");
            return true;
        }
        matchmaking.requestJoin(player, outcome -> {
            if (!outcome.success()) {
                sendOutcomeFailure(sender, outcome);
                return;
            }
            plugin.messages().send(sender, "joined", Map.of(
                    "arena", "随机对局",
                    "players", matchmaking.waitingPlayerCount(player.getUniqueId()),
                    "maximum", plugin.settings().rules().maximumPlayers()
            ));
        });
        return true;
    }

    private boolean leave(CommandSender sender, String[] args) {
        if (!requirePlay(sender)) {
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "player-only");
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl leave");
            return true;
        }
        boolean directSpectatorExit = matchmaking != null && matchmaking.isEliminatedSpectator(player);
        MatchOutcome outcome = matchmaking == null
                ? MatchOutcome.failure("not-in-matchmaking") : matchmaking.leave(player);
        if (!outcome.success()) {
            if (outcome.reason().startsWith("restore-")) {
                plugin.messages().send(sender, "restore-pending");
            } else {
                plugin.messages().send(sender, "not-in-arena");
            }
            return true;
        }
        if (!directSpectatorExit) {
            plugin.messages().send(sender, "left", Map.of("arena", "随机对局"));
        }
        return true;
    }

    private boolean spectateExit(CommandSender sender, String[] args) {
        if (!requirePlay(sender)) {
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "player-only");
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl spectate-exit");
            return true;
        }
        MatchOutcome outcome = matchmaking == null
                ? MatchOutcome.failure("not-spectator") : matchmaking.exitSpectator(player);
        String messageKey = spectatorExitMessageKey(outcome);
        if (messageKey != null) {
            plugin.messages().send(sender, messageKey);
        }
        return true;
    }

    static String spectatorExitMessageKey(MatchOutcome outcome) {
        if (outcome.success()) {
            return null;
        }
        if ("restore-awaiting-respawn".equals(outcome.reason())
                || "restore-failed".equals(outcome.reason())) {
            return "spectate-exit-restore-pending";
        }
        return "spectate-exit-not-available";
    }

    private boolean list(CommandSender sender, String[] args) {
        if (!requirePlay(sender)) {
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl list");
            return true;
        }
        listMatchmaking(sender);
        return true;
    }

    private void listMatchmaking(CommandSender sender) {
        plugin.messages().send(sender, "instance-list-header");
        if (matchmaking == null) {
            plugin.messages().sendWithoutPrefix(sender, "instance-list-empty", Map.of());
            return;
        }
        List<String> descriptions = matchmaking.instanceDescriptions();
        for (String description : descriptions) {
            plugin.messages().sendWithoutPrefix(sender, "instance-list-line", Map.of("line", description));
        }
        if (descriptions.isEmpty()) {
            plugin.messages().sendWithoutPrefix(sender, "instance-list-empty", Map.of());
        }
    }

    private boolean stats(CommandSender sender, String[] args) {
        if (!requirePlay(sender)) {
            return true;
        }
        if (args.length > 2) {
            usage(sender, "/hpl stats [玩家]");
            return true;
        }
        UUID uuid;
        String name;
        if (args.length == 1) {
            if (!(sender instanceof Player player)) {
                plugin.messages().send(sender, "player-only");
                return true;
            }
            uuid = player.getUniqueId();
            name = player.getName();
        } else {
            Player online = Bukkit.getPlayerExact(args[1]);
            if (online != null) {
                uuid = online.getUniqueId();
                name = online.getName();
            } else {
                uuid = statsRepository.findByName(args[1]);
                if (uuid == null) {
                    plugin.messages().send(sender, "stats-player-not-found", Map.of("player", args[1]));
                    return true;
                }
                name = args[1];
            }
        }
        PlayerStats stats = statsRepository.get(uuid);
        plugin.messages().send(sender, "stats-header", Map.of("player", name));
        plugin.messages().sendWithoutPrefix(sender, "stats-wins", Map.of("wins", stats.wins()));
        plugin.messages().sendWithoutPrefix(sender, "stats-losses", Map.of("losses", stats.losses()));
        plugin.messages().sendWithoutPrefix(sender, "stats-games", Map.of("games", stats.games()));
        plugin.messages().sendWithoutPrefix(sender, "stats-rate", Map.of(
                "rate", String.format(Locale.ROOT, "%.2f", stats.winRate())));
        return true;
    }

    private boolean help(CommandSender sender) {
        if (!requirePlay(sender)) {
            return true;
        }
        plugin.messages().send(sender, "help.header", Map.of());
        for (String line : plugin.messages().list("help.lines")) {
            plugin.messages().sendTemplateWithoutPrefix(sender, line, Map.of());
        }
        return true;
    }

    private boolean waitCommand(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl wait");
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "player-only");
            return true;
        }
        adminResult(sender, matchmaking != null && matchmaking.setWait(player),
                "已同时设置等待模板和等待大厅点", "当前位置的世界未由世界服务管理");
        return true;
    }

    private boolean returnPoint(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl return");
            return true;
        }
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "player-only");
            return true;
        }
        adminResult(sender, matchmaking != null && matchmaking.setReturnPoint(player),
                "已设置随机对局返回点", "位置无效");
        return true;
    }

    private boolean waitTime(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length != 2) {
            usage(sender, "/hpl waittime <秒>");
            return true;
        }
        try {
            int seconds = Integer.parseInt(args[1]);
            adminResult(sender, matchmaking != null && matchmaking.setSecondWait(seconds),
                    "已设置第二轮等待", "秒数无效");
        } catch (NumberFormatException exception) {
            usage(sender, "/hpl waittime <秒>");
        }
        return true;
    }

    private boolean reload(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl reload");
            return true;
        }
        try {
            plugin.reloadPluginFiles();
            plugin.messages().send(sender, "reload-success");
        } catch (IllegalStateException exception) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, exception.getMessage(), exception);
            sender.sendMessage("重载失败：配置文件无法读取，请修正后重试。详情见控制台。");
        }
        return true;
    }

    private boolean check(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length != 1) {
            usage(sender, "/hpl check");
            return true;
        }
        String result = matchmaking == null ? "随机对局尚未加载" : matchmaking.validate();
        plugin.messages().send(sender, "check-result", Map.of("result", result));
        return true;
    }

    private boolean map(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (matchmaking == null || args.length < 2) {
            usage(sender, "/hpl map <add|lobby|spawn|pos1|pos2|list|enable|disable|remove> [世界]");
            return true;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "add" -> {
                if (args.length != 2 || !(sender instanceof Player player)) {
                    if (args.length != 2) {
                        usage(sender, "/hpl map add");
                    } else {
                        plugin.messages().send(sender, "player-only");
                    }
                    return true;
                }
                adminResult(sender, matchmaking.addMap(player),
                        "已登记当前地图", "地图已存在或当前世界未由世界服务管理");
            }
            case "lobby", "spawn", "pos1", "pos2" -> {
                if (args.length != 2 || !(sender instanceof Player player)) {
                    if (args.length != 2) {
                        usage(sender, "/hpl map " + action);
                    } else {
                        plugin.messages().send(sender, "player-only");
                    }
                    return true;
                }
                MatchmakingManager.MapLocation type = switch (action) {
                    case "lobby" -> MatchmakingManager.MapLocation.LOBBY;
                    case "spawn" -> MatchmakingManager.MapLocation.SPAWN;
                    case "pos1" -> MatchmakingManager.MapLocation.POS1;
                    default -> MatchmakingManager.MapLocation.POS2;
                };
                adminResult(sender, matchmaking.setCurrentMapLocation(type, player),
                        "已设置地图位置", "当前世界尚未登记为地图或位置无效");
            }
            case "remove", "enable", "disable" -> {
                if (args.length != 2 && args.length != 3) {
                    usage(sender, "/hpl map " + action + " [世界]");
                    return true;
                }
                String reference;
                if (args.length == 3) {
                    reference = args[2];
                } else if (sender instanceof Player player) {
                    reference = matchmaking.currentManagedWorld(player);
                    if (reference == null) {
                        adminResult(sender, false, "", "当前位置的世界未由世界服务管理");
                        return true;
                    }
                } else {
                    usage(sender, "/hpl map " + action + " <世界>");
                    return true;
                }
                boolean success = action.equals("remove")
                        ? matchmaking.removeMap(reference)
                        : matchmaking.enableMap(reference, action.equals("enable"));
                adminResult(sender, success,
                        action.equals("remove") ? "已移除地图" : "已更新地图启用状态",
                        "地图不存在");
            }
            case "list" -> {
                if (args.length != 2) {
                    usage(sender, "/hpl map list");
                    return true;
                }
                plugin.messages().send(sender, "map-list-header");
                List<MatchMapDefinition> maps = matchmaking.maps();
                for (MatchMapDefinition map : maps) {
                    plugin.messages().sendWithoutPrefix(sender, "map-list-line", Map.of(
                            "map", matchmaking.displayMapName(map),
                            "status", map.enabled() ? "on" : "off"));
                }
                if (maps.isEmpty()) {
                    plugin.messages().sendWithoutPrefix(sender, "map-list-empty", Map.of());
                }
            }
            default -> usage(sender, "/hpl map <add|lobby|spawn|pos1|pos2|list|enable|disable|remove> [世界]");
        }
        return true;
    }

    private boolean instance(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (matchmaking == null || args.length < 2) {
            usage(sender, "/hpl instance <list|stop|cleanup> [世界]");
            return true;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "list" -> {
                if (args.length != 2) {
                    usage(sender, "/hpl instance list");
                    return true;
                }
                plugin.messages().send(sender, "instance-list-header");
                List<String> descriptions = matchmaking.instanceDescriptions();
                for (String line : descriptions) {
                    plugin.messages().sendWithoutPrefix(sender, "instance-list-line", Map.of("line", line));
                }
                if (descriptions.isEmpty()) {
                    plugin.messages().sendWithoutPrefix(sender, "instance-list-empty", Map.of());
                }
            }
            case "stop" -> {
                if (args.length != 3) {
                    usage(sender, "/hpl instance stop <世界>");
                    return true;
                }
                matchmaking.stopInstance(args[2]);
                plugin.messages().send(sender, "instance-stop-requested", Map.of("world", args[2]));
            }
            case "cleanup" -> {
                if (args.length != 2) {
                    usage(sender, "/hpl instance cleanup");
                    return true;
                }
                matchmaking.cleanupStaleInstances();
                plugin.messages().send(sender, "instance-cleanup-success");
            }
            default -> usage(sender, "/hpl instance <list|stop|cleanup> [世界]");
        }
        return true;
    }

    private void adminResult(CommandSender sender, boolean success, String ok, String failure) {
        plugin.messages().send(sender, success ? "admin-success" : "admin-failure",
                Map.of("message", success ? ok : failure));
    }

    private boolean requirePlay(CommandSender sender) {
        if (!sender.hasPermission("hotpotato.play")) {
            plugin.messages().send(sender, "no-permission");
            return false;
        }
        return true;
    }

    private boolean requireAdmin(CommandSender sender) {
        if (!sender.hasPermission("hotpotato.admin")) {
            plugin.messages().send(sender, "no-permission");
            return false;
        }
        return true;
    }

    private void usage(CommandSender sender, String usage) {
        plugin.messages().send(sender, "usage", Map.of("usage", usage));
    }

    private void sendOutcomeFailure(CommandSender sender, MatchOutcome outcome) {
        String reason = outcome.reason();
        if (reason.startsWith("already-present:")) {
            plugin.messages().send(sender, "already-in-arena", Map.of(
                    "arena", reason.substring("already-present:".length())));
        } else if ("restore-failed".equals(reason)) {
            sender.sendMessage("无法保存玩家快照，已取消加入，请联系管理员。");
        } else if ("join-teleport-failed".equals(reason)) {
            plugin.messages().send(sender, "join-teleport-failed");
        } else if ("world-service-missing".equals(reason)) {
            plugin.messages().send(sender, reason);
        } else if ("matchmaking-not-ready".equals(reason)) {
            plugin.messages().send(sender, "matchmaking-not-ready");
        } else if ("wait-clone-failed".equals(reason)) {
            plugin.messages().send(sender, "instance-create-failed");
        } else if ("transfer-requires-potato".equals(reason)) {
            plugin.messages().send(sender, "transfer-requires-potato");
        } else if ("already-present".equals(reason)) {
            plugin.messages().send(sender, "already-queued", Map.of("arena", "随机对局"));
        } else {
            usage(sender, "/hpl join");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>(PLAYER_SUBCOMMANDS);
            if (sender.hasPermission("hotpotato.admin")) {
                options.addAll(ADMIN_SUBCOMMANDS);
            }
            return partial(options, args[0]);
        }
        if (args.length == 2) {
            String subcommand = args[0].toLowerCase(Locale.ROOT);
            if ("map".equals(subcommand)) {
                return partial(List.of("add", "lobby", "spawn", "pos1", "pos2",
                        "list", "enable", "disable", "remove"), args[1]);
            }
            if ("instance".equals(subcommand)) {
                return partial(List.of("list", "stop", "cleanup"), args[1]);
            }
            if ("stats".equals(subcommand)) {
                return partial(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
            }
        }
        if (args.length == 3 && matchmaking != null
                && args[0].equalsIgnoreCase("map")
                && List.of("remove", "enable", "disable").contains(args[1].toLowerCase(Locale.ROOT))) {
            return partial(matchmaking.configuredMapReferences(), args[2]);
        }
        return List.of();
    }

    private List<String> partial(List<String> values, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower))
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }
}
