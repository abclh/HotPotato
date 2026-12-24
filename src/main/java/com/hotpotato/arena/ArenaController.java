package com.hotpotato.arena;

import com.hotpotato.config.MessageService;
import com.hotpotato.GameNotifications;
import com.hotpotato.config.PluginSettings;
import com.hotpotato.data.ArenaDefinition;
import com.hotpotato.data.StatsRepository;
import com.hotpotato.game.ArenaState;
import com.hotpotato.game.EliminationReason;
import com.hotpotato.game.HotPotatoMatch;
import com.hotpotato.game.MatchEvent;
import com.hotpotato.game.MatchOutcome;
import com.hotpotato.player.PlayerSnapshot;
import com.hotpotato.player.PendingRestoreRepository;
import com.hotpotato.player.RestoreRequest;
import com.hotpotato.ui.SidebarService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.random.RandomGenerator;

public final class ArenaController {
    private final JavaPlugin plugin;
    private MessageService messages;
    private final StatsRepository statsRepository;
    private final SidebarService sidebar;
    private final PendingRestoreRepository restoreRepository;
    private final RandomGenerator random = new SplittableRandom();
    private final NamespacedKey potatoKey;

    private final Map<UUID, PlayerSnapshot> snapshots = new HashMap<>();
    private final Map<UUID, RestoreRequest> pendingRestores = new HashMap<>();
    private final Map<UUID, Scoreboard> originalScoreboards = new HashMap<>();
    private final Map<UUID, Location> queueOriginalLocations = new HashMap<>();
    private final Map<UUID, String> playerNames = new HashMap<>();
    private final Set<UUID> internalTeleports = new HashSet<>();
    private final Set<UUID> detachedPlayers = new HashSet<>();
    private final Set<UUID> tntVisualPlayers = new HashSet<>();
    /**
     * 仅保存本插件实际覆盖 TNT 前的头盔；对局最终恢复仍由 PlayerSnapshot 负责。
     */
    private final Map<UUID, ItemStack> originalHelmets = new HashMap<>();
    private final Map<UUID, Integer> lastReturn = new HashMap<>();
    private boolean prepared;

    private ArenaDefinition definition;
    /** Internal instance name remains the restore/cleanup key; this is player-facing map text. */
    private String displayName;
    private PluginSettings settings;
    private PluginSettings matchSettings;
    private HotPotatoMatch match;
    private BukkitTask tickerTask;
    private BukkitTask visualTask;
    private BukkitTask finishTask;
    private boolean finishInProgress;
    private Runnable idleListener = () -> {
    };
    private long transferCooldownUntilMillis;
    private boolean statsRecorded;
    private final MatchSummary summary = new MatchSummary();
    private String potatoToken;

    public ArenaController(
            JavaPlugin plugin,
            ArenaDefinition definition,
            PluginSettings settings,
            MessageService messages,
            StatsRepository statsRepository,
            SidebarService sidebar
    ) {
        this(plugin, definition, settings, messages, statsRepository, sidebar, null);
    }

    public ArenaController(
            JavaPlugin plugin,
            ArenaDefinition definition,
            PluginSettings settings,
            MessageService messages,
            StatsRepository statsRepository,
            SidebarService sidebar,
            PendingRestoreRepository restoreRepository
    ) {
        this.plugin = plugin;
        this.definition = definition;
        this.settings = settings;
        this.messages = messages;
        this.statsRepository = statsRepository;
        this.sidebar = sidebar;
        this.restoreRepository = restoreRepository;
        this.potatoKey = new NamespacedKey(plugin, "potato_token");
        this.displayName = playerDisplayName(null, definition.name());
        this.match = new HotPotatoMatch(settings.rules(), random);
    }

    public String name() {
        return definition.name();
    }

    public String displayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = playerDisplayName(displayName, definition.name());
    }

    static String playerDisplayName(String displayName, String fallback) {
        return displayName == null || displayName.isBlank() ? fallback : displayName;
    }

    public ArenaDefinition definition() {
        return definition;
    }

    public void setIdleListener(Runnable idleListener) {
        this.idleListener = Objects.requireNonNull(idleListener, "idleListener");
    }

    public ArenaState state() {
        return match.state();
    }

    public Set<UUID> allPlayers() {
        LinkedHashSet<UUID> players = new LinkedHashSet<>();
        players.addAll(match.queue());
        players.addAll(match.participants());
        return players;
    }

    public Set<UUID> currentPlayers() {
        Set<UUID> players = allPlayers();
        players.removeAll(detachedPlayers);
        return Set.copyOf(players);
    }

    public boolean containsPlayer(UUID uuid) {
        return (match.contains(uuid) && !detachedPlayers.contains(uuid))
                || pendingRestores.containsKey(uuid)
                || hasPendingQueueRestore(uuid);
    }

    public boolean isActiveParticipant(UUID uuid) {
        return match.participants().contains(uuid)
                && !detachedPlayers.contains(uuid)
                && (match.state() == ArenaState.RUNNING || match.state() == ArenaState.ENDING);
    }

    /** Whether external teleportation and command restrictions still apply. */
    public boolean isExternalTeleportLocked(UUID uuid) {
        return match.participants().contains(uuid)
                && !detachedPlayers.contains(uuid)
                && externalTeleportLocked(match.state());
    }

    static boolean externalTeleportLocked(ArenaState state) {
        return state == ArenaState.RUNNING || state == ArenaState.ENDING;
    }

    public boolean isEliminatedSpectator(UUID uuid) {
        return match.participants().contains(uuid)
                && !detachedPlayers.contains(uuid)
                && !match.isAlive(uuid)
                && (match.state() == ArenaState.RUNNING || match.state() == ArenaState.ENDING);
    }

    public boolean isAlive(UUID uuid) {
        return match.isAlive(uuid);
    }

    public boolean isQueued(UUID uuid) {
        return match.queue().contains(uuid);
    }

    public UUID holder() {
        return match.holder();
    }

    public int aliveCount() {
        return match.alive().size();
    }

    public int playerCount() {
        return match.state() == ArenaState.RUNNING || match.state() == ArenaState.ENDING
                ? match.participants().size()
                : match.queue().size();
    }

    public int minimumPlayers() {
        return match.rules().minimumPlayers();
    }

    public int maximumPlayers() {
        return match.rules().maximumPlayers();
    }

    public int countdownRemaining() {
        return match.countdownRemaining();
    }

    public int roundRemaining() {
        return match.roundRemaining();
    }

    public boolean canJoin() {
        return (match.state() == ArenaState.WAITING || match.state() == ArenaState.COUNTDOWN)
                && match.queue().size() < match.rules().maximumPlayers()
                && definition.isReady(plugin.getServer());
    }

    public boolean canDelete() {
        return match.canDelete()
                && pendingRestores.isEmpty()
                && snapshots.isEmpty()
                && originalScoreboards.isEmpty()
                && queueOriginalLocations.isEmpty()
                && originalHelmets.isEmpty()
                && tntVisualPlayers.isEmpty()
                && detachedPlayers.isEmpty()
                && internalTeleports.isEmpty()
                && !finishInProgress
                && finishTask == null
                && tickerTask == null
                && visualTask == null
                && potatoToken == null;
    }

    public void applyReload(PluginSettings newSettings) {
        applyReload(newSettings, messages);
    }

    public void applyReload(PluginSettings newSettings, MessageService newMessages) {
        this.settings = newSettings;
        this.messages = Objects.requireNonNull(newMessages, "newMessages");
        if (match.state() == ArenaState.WAITING && match.queue().isEmpty() && match.participants().isEmpty()) {
            this.match = new HotPotatoMatch(settings.rules(), random);
            return;
        }
        if (match.state() == ArenaState.WAITING || match.state() == ArenaState.COUNTDOWN) {
            MatchOutcome outcome = match.reloadWaitingRules(settings.rules());
            if (outcome.success()) {
                processEvents(outcome.events());
            }
        }
    }

    public MatchOutcome join(Player player) {
        UUID uuid = player.getUniqueId();
        MatchOutcome outcome = match.join(uuid);
        if (!outcome.success()) {
            return outcome;
        }

        rememberPlayerName(player);
        if (!originalScoreboards.containsKey(uuid)) {
            originalScoreboards.put(uuid, player.getScoreboard());
            queueOriginalLocations.put(uuid, player.getLocation().clone());
        }
        boolean startsImmediately = outcome.events().stream()
                .anyMatch(MatchEvent.MatchStarted.class::isInstance);
        if (!startsImmediately) {
            Location lobby = definition.lobby(plugin.getServer());
            boolean teleported = false;
            try {
                teleported = lobby != null && teleportInternal(player, lobby);
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("传送玩家 " + player.getName() + " 到竞技场等待点失败：" + exception.getMessage());
            }
            if (!teleported) {
                MatchOutcome rollback = match.leave(uuid);
                if (rollback.success()) {
                    processEvents(rollback.events());
                    restoreQueuedPlayer(uuid, player);
                    updateSidebars();
                    maybeStopTicker();
                } else {
                    plugin.getLogger().warning("玩家 " + player.getName()
                            + " 加入竞技场后传送失败，且无法回滚排队状态：" + rollback.reason());
                }
                return MatchOutcome.failure("join-teleport-failed");
            }
        }
        processEvents(outcome.events());
        ensureTicker();
        return outcome;
    }

    /**
     * Joins a roster that was already captured by a matchmaking waiting room. The
     * matchmaking layer owns the first-round snapshot, so the controller must not recapture
     * the temporary waiting-lobby state as the player's restore point.
     */
    public MatchOutcome joinWithSnapshot(Player player, PlayerSnapshot snapshot) {
        if (player == null || snapshot == null || !player.isOnline()) {
            return MatchOutcome.failure("player-not-online");
        }
        UUID uuid = player.getUniqueId();
        MatchOutcome outcome = match.joinLocked(uuid);
        if (!outcome.success()) {
            return outcome;
        }
        rememberPlayerName(player);
        snapshots.put(uuid, snapshot);
        return outcome;
    }

    public MatchOutcome leave(Player player) {
        UUID uuid = player.getUniqueId();
        if (pendingRestores.containsKey(uuid)) {
            if (player.isDead()) {
                return MatchOutcome.failure("restore-awaiting-respawn");
            }
            restorePending(uuid, player);
            return pendingRestores.containsKey(uuid)
                    ? MatchOutcome.failure("restore-failed")
                    : MatchOutcome.success(List.of());
        }
        if (hasPendingQueueRestore(uuid) && !match.queue().contains(uuid)) {
            boolean restored = restoreQueuedPlayer(uuid, player);
            if (restored
                    && match.participants().contains(uuid)
                    && !snapshots.containsKey(uuid)) {
                detachedPlayers.add(uuid);
            }
            return restored
                    ? MatchOutcome.success(List.of())
                    : MatchOutcome.failure("restore-failed");
        }
        if (isEliminatedSpectator(uuid)) {
            return completeSpectatorExit(player);
        }
        MatchOutcome outcome = match.leave(uuid);
        if (!outcome.success()) {
            if (match.participants().contains(uuid)
                    && match.state() == ArenaState.ENDING
                    && match.isAlive(uuid)) {
                detachParticipant(player);
                updateSidebars();
                maybeStopTicker();
                return MatchOutcome.success(List.of());
            }
            return outcome;
        }
        processEvents(outcome.events());
        if (!match.participants().contains(uuid) && match.state() != ArenaState.RUNNING) {
            restoreQueuedPlayer(uuid, player);
        } else if (match.participants().contains(uuid)) {
            clearVisuals(player);
            removeSidebar(uuid, player);
            boolean restored = restorePlayer(uuid, definition.returnPoint(plugin.getServer()));
            detachedPlayers.add(uuid);
            if (!restored) return MatchOutcome.failure("restore-failed");
        }
        updateSidebars();
        maybeStopTicker();
        return outcome;
    }

    /** Handles the one-click or typed manual spectator exit. */
    public MatchOutcome exitSpectator(Player player) {
        UUID uuid = player.getUniqueId();
        if (!isEliminatedSpectator(uuid)) {
            return MatchOutcome.failure("not-spectator");
        }
        return completeSpectatorExit(player);
    }

    private MatchOutcome completeSpectatorExit(Player player) {
        UUID uuid = player.getUniqueId();
        if (!match.detachEliminatedParticipant(uuid)) {
            return MatchOutcome.failure("not-spectator");
        }
        clearVisuals(player);
        removeSidebar(uuid, player);
        Location returnPoint = definition.returnPoint(plugin.getServer());
        // Mark this participant detached even if the actual Bukkit restore
        // must wait for a respawn/reconnect. This makes a repeated exit event
        // a no-op while the persisted restore request is retried.
        detachedPlayers.add(uuid);
        if (!restorePlayer(uuid, returnPoint)) {
            return MatchOutcome.failure(player.isDead()
                    ? "restore-awaiting-respawn"
                    : "restore-failed");
        }
        updateSidebars();
        maybeStopTicker();
        return MatchOutcome.success(List.of());
    }

    public MatchOutcome forceStart() {
        if (!prepared && !prepareRoster(this::teleportInternal)) return MatchOutcome.failure("prepare-failed");
        MatchOutcome outcome = match.forceStart();
        if (outcome.success()) {
            processEvents(outcome.events());
            ensureTicker();
        }
        return outcome;
    }

    public MatchOutcome stop() {
        MatchOutcome outcome = match.stop();
        if (!outcome.success()) {
            return outcome;
        }
        processEvents(outcome.events());
        return outcome;
    }

    public void handleQuit(Player player) {
        UUID uuid = player.getUniqueId();
        if (match.queue().contains(uuid)) {
            MatchOutcome outcome = match.leave(uuid);
            processEvents(outcome.events());
            if (player != null && player.isOnline()) {
                restoreQueuedPlayer(uuid, player);
            }
            updateSidebars();
            maybeStopTicker();
            return;
        }

        if (!match.participants().contains(uuid)) {
            return;
        }

        if (match.isAlive(uuid) && match.state() == ArenaState.RUNNING) {
            MatchOutcome outcome = match.eliminate(uuid, EliminationReason.DISCONNECT);
            processEvents(outcome.events());
        }
        if (player != null) {
            if (player.isOnline()) {
                clearVisuals(player);
            }
        }
        if (player != null) {
            removeSidebar(uuid, player);
        }
        match.detachEliminatedParticipant(uuid);
        restorePlayer(uuid, definition.returnPoint(plugin.getServer()));
        detachedPlayers.add(uuid);
        updateSidebars();
        maybeStopTicker();
    }

    public void handleDeath(Player player) {
        UUID uuid = player.getUniqueId();
        if (match.queue().contains(uuid)) {
            MatchOutcome outcome = match.leave(uuid);
            if (outcome.success()) {
                processEvents(outcome.events());
                maybeStopTicker();
            }
            return;
        }
        if (!isActiveParticipant(uuid) || !match.isAlive(uuid) || match.state() != ArenaState.RUNNING) {
            return;
        }
        MatchOutcome outcome = match.eliminate(uuid, EliminationReason.DEATH);
        processEvents(outcome.events());
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && !player.isDead()
                    && match.participants().contains(uuid) && !match.isAlive(uuid)) {
                clearVisuals(player);
                enterSpectator(player);
            }
        });
    }

    public void handleRespawn(Player player) {
        UUID uuid = player.getUniqueId();
        if (pendingRestores.containsKey(uuid)) {
            Bukkit.getScheduler().runTask(plugin, () -> restorePending(uuid, player));
            return;
        }
        if (hasPendingQueueRestore(uuid) && !match.queue().contains(uuid)) {
            Bukkit.getScheduler().runTask(plugin, () -> restoreQueued(uuid, player));
            return;
        }
        if (match.participants().contains(uuid) && !match.isAlive(uuid)) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && match.participants().contains(uuid) && !match.isAlive(uuid)) {
                    enterSpectator(player);
                }
            });
        }
    }

    public Location respawnLocation(UUID uuid) {
        if (uuid == null
                || pendingRestores.containsKey(uuid)
                || hasPendingQueueRestore(uuid)
                || !match.participants().contains(uuid)
                || match.isAlive(uuid)) {
            return null;
        }
        return definition.spawn(plugin.getServer());
    }

    public boolean isInternalTeleport(UUID uuid) {
        return internalTeleports.contains(uuid);
    }

    public void handleMove(Player player) {
        if (!isActiveParticipant(player.getUniqueId()) || !match.isAlive(player.getUniqueId())
                || match.state() != ArenaState.RUNNING) {
            return;
        }
        enforceBoundary(player);
    }

    public boolean isCommandAllowed(String commandRoot) {
        return activeSettings().commandWhitelist().contains(commandRoot.toLowerCase());
    }

    public boolean tryTransfer(Player attacker, Player target) {
        UUID from = attacker.getUniqueId();
        UUID to = target.getUniqueId();
        PluginSettings gameSettings = activeSettings();
        if (!transferStateAllows(match.state(), match.isAlive(from), match.isAlive(to))) {
            messages.send(attacker, "transfer-invalid-target");
            return false;
        }
        if (!from.equals(match.holder())) {
            return false;
        }
        if (!attacker.getWorld().equals(target.getWorld())) {
            messages.send(attacker, "transfer-too-far");
            return false;
        }
        if (attacker.getLocation().distanceSquared(target.getLocation())
                > gameSettings.maximumTransferDistance() * gameSettings.maximumTransferDistance()) {
            messages.send(attacker, "transfer-too-far");
            return false;
        }
        if (System.currentTimeMillis() < transferCooldownUntilMillis) {
            messages.send(attacker, "transfer-cooldown");
            return false;
        }

        if (attacker.getInventory().getHeldItemSlot() != 0
                || !isCurrentPotato(attacker.getInventory().getItemInMainHand())) {
            messages.send(attacker, "transfer-requires-potato");
            return false;
        }

        MatchOutcome outcome = match.transfer(from, to, true);
        if (!outcome.success()) {
            messages.send(attacker, switch (outcome.reason()) {
                case "missing-potato" -> "transfer-requires-potato";
                default -> "transfer-invalid-target";
            });
            return false;
        }
        transferCooldownUntilMillis = System.currentTimeMillis()
                + Math.round(gameSettings.protection().cooldown(match.roundRemaining(),
                        gameSettings.transferCooldownSeconds()) * 1000.0);
        processEvents(outcome.events());
        return true;
    }

    /** Match-state gate for passing the potato; target invulnerability is not a game-state rejection. */
    static boolean transferStateAllows(ArenaState state, boolean attackerAlive, boolean targetAlive) {
        return state == ArenaState.RUNNING && attackerAlive && targetAlive;
    }

    public void restorePending(UUID uuid, Player player) {
        RestoreRequest request = pendingRestores.get(uuid);
        if (request == null) {
            return;
        }
        restoreRequest(player, request);
        maybeStopTicker();
        notifyIdleListener();
    }

    public boolean hasPendingRestore(UUID uuid) {
        return pendingRestores.containsKey(uuid);
    }

    public boolean hasPendingQueueRestore(UUID uuid) {
        return originalScoreboards.containsKey(uuid) || queueOriginalLocations.containsKey(uuid);
    }

    public void restoreQueued(UUID uuid, Player player) {
        if (restoreQueuedPlayer(uuid, player)
                && match.participants().contains(uuid)
                && !snapshots.containsKey(uuid)) {
            // 玩家在开局准备阶段已从队列转为参与者，但尚未成功捕获快照；
            // 重连时只能恢复排队前状态，并必须从当前对局中脱离。
            detachedPlayers.add(uuid);
        }
        maybeStopTicker();
    }

    public String stateText() {
        return switch (state()) {
            case WAITING -> messages.raw("state-waiting");
            case COUNTDOWN -> messages.raw("state-countdown");
            case RUNNING -> messages.raw("state-running");
            case ENDING -> messages.raw("state-ending");
        };
    }

    private void processEvents(List<MatchEvent> events) {
        for (MatchEvent event : events) {
            long elapsed = match.playedSeconds();
            if (event instanceof MatchEvent.CountdownStarted countdown) {
                broadcastQueue("countdown-start", Map.of("arena", displayName(), "seconds", countdown.seconds()));
            } else if (event instanceof MatchEvent.CountdownCancelled) {
                broadcastQueue("countdown-cancel", Map.of("arena", displayName()));
            } else if (event instanceof MatchEvent.CountdownTick tick) {
                if (tick.seconds() <= 5 || tick.seconds() % 5 == 0) {
                    broadcastQueue("countdown-tick", Map.of("arena", displayName(), "seconds", tick.seconds()));
                    playSoundToQueue(settings.countdownSound());
                }
            } else if (event instanceof MatchEvent.MatchStarted started) {
                matchSettings = settings;
                statsRecorded = false;
                potatoToken = UUID.randomUUID().toString();
                lastReturn.clear();
                if (!prepared && !preparePlayers(started.players(), this::teleportInternal)) {
                    stop();
                    return;
                }
                prepared = false;
                broadcastParticipants("game-start", Map.of("arena", displayName()));
                applyHolderVisual(started.holder());
            } else if (event instanceof MatchEvent.PotatoTransferred transferred) {
                restoreHotbarSlot(transferred.from());
                Player from = Bukkit.getPlayer(transferred.from());
                if (from != null) {
                    clearVisuals(from);
                }
                applyHolderVisual(transferred.to());
                broadcastParticipants("transfer-success", Map.of(
                        "from", playerName(transferred.from()),
                        "to", playerName(transferred.to())
                ));
                playSoundToParticipants(activeSettings().transferSound());
            } else if (event instanceof MatchEvent.PlayerEliminated eliminated) {
                restoreHotbarSlot(eliminated.player());
                Player player = Bukkit.getPlayer(eliminated.player());
                if (player != null) {
                    clearVisuals(player);
                    if (eliminated.reason() != EliminationReason.LEFT
                            && eliminated.reason() != EliminationReason.DISCONNECT
                            && player.isOnline() && !player.isDead()) {
                        enterSpectator(player);
                    }
                }
                String key = switch (eliminated.reason()) {
                    case TIMEOUT -> "timeout-eliminated";
                    case LEFT, DISCONNECT -> "left-eliminated";
                    case DEATH -> "death-eliminated";
                    case BOUNDARY -> "boundary-eliminated";
                };
                broadcastParticipants(key, Map.of("player", playerName(eliminated.player())));
                playSoundToParticipants(activeSettings().eliminationSound());
            } else if (event instanceof MatchEvent.HolderChanged changed) {
                transferCooldownUntilMillis = 0L;
                applyHolderVisual(changed.holder());
                broadcastParticipants("holder-change", Map.of("holder", playerName(changed.holder())));
            } else if (event instanceof MatchEvent.WinnerDeclared winner) {
                boolean abandoned = match.abandoned();
                recordStats(winner.winner(), !abandoned);
                if (!abandoned) {
                    broadcastParticipants("winner", Map.of("winner", playerName(winner.winner())));
                    playSoundToParticipants(activeSettings().victorySound());
                } else {
                    broadcastParticipants("no-winner", Map.of());
                }
                scheduleFinish(true);
            } else if (event instanceof MatchEvent.NoWinner) {
                recordStats(null, false);
                broadcastParticipants("no-winner", Map.of());
                scheduleFinish(true);
            } else if (event instanceof MatchEvent.MatchStopped) {
                MatchEvent.MatchStopped stopped = (MatchEvent.MatchStopped) event;
                broadcastPlayers(stopped.players(), "match-stopped", Map.of("arena", displayName()));
                finishStoppedMatch(stopped.players());
            }
            MatchEvent.Settled settled = summary.accept(event, elapsed, match.abandoned());
            // A quit that ends play is not a victory in the public result or the statistics.
            MatchEvent notification = event instanceof MatchEvent.WinnerDeclared && match.abandoned()
                    ? new MatchEvent.NoWinner() : event;
            GameNotifications.publish(name(), notification);
            if (settled != null) GameNotifications.publish(name(), settled);
        }
        updateSidebars();
    }

    /** The transition remains responsible for rollback until every player is ready. */
    public boolean prepareRoster(java.util.function.BiPredicate<Player, Location> teleport) {
        prepared = match.queue().size() >= match.rules().minimumPlayers()
                && preparePlayers(new LinkedHashSet<>(match.queue()), teleport);
        return prepared;
    }

    private boolean preparePlayers(Set<UUID> players, java.util.function.BiPredicate<Player, Location> teleport) {
        Location spawn = definition.spawn(plugin.getServer());
        if (spawn == null) {
            plugin.getLogger().warning("竞技场 " + name() + " 缺少游戏出生点，正在安全停止。");
            return false;
        }

        PluginSettings gameSettings = activeSettings();
        for (UUID uuid : players) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline() || player.isDead()) {
                return false;
            }
            rememberPlayerName(player);
            Scoreboard originalScoreboard = originalScoreboards.get(uuid);
            Location originalLocation = queueOriginalLocations.get(uuid);
            if (originalLocation == null) {
                originalLocation = player.getLocation();
            }
            try {
                if (!snapshots.containsKey(uuid)) {
                    snapshots.put(uuid, PlayerSnapshot.capture(player, originalScoreboard, originalLocation));
                }
                originalScoreboards.remove(uuid);
                queueOriginalLocations.remove(uuid);
                ensureAdventure(player);
                player.setFlying(false);
                player.setAllowFlight(false);
                for (PotionEffect active : new ArrayList<>(player.getActivePotionEffects())) {
                    player.removePotionEffect(active.getType());
                }
                if (gameSettings.speedEnabled()) {
                    player.addPotionEffect(new PotionEffect(
                            PotionEffectType.SPEED,
                            20 * 60 * 60,
                            gameSettings.speedAmplifier(),
                            false,
                            false,
                            false
                    ));
                }
                player.setHealth(player.getMaxHealth());
                player.setFoodLevel(20);
                player.setSaturation(20);
                player.setFireTicks(0);
                player.setFreezeTicks(0);
                player.setFallDistance(0);
                if (!teleport.test(player, spawn)) {
                    throw new IllegalStateException("传送被取消");
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("准备玩家 " + player.getName() + " 进入竞技场失败：" + exception.getMessage());
                return false;
            }
        }
        for (UUID uuid : players) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline() || player.isDead()
                    || player.getGameMode() != GameMode.ADVENTURE || !spawn.getWorld().equals(player.getWorld())
                    || player.getLocation().distanceSquared(spawn) > 0.01) return false;
        }
        return true;
    }

    private void applyHolderVisual(UUID uuid) {
        Player holder = Bukkit.getPlayer(uuid);
        if (holder == null || !match.isAlive(uuid) || match.state() != ArenaState.RUNNING) {
            return;
        }
        holder.getInventory().setItem(0, createPotato());
        holder.getInventory().setHeldItemSlot(0);
        if (activeSettings().tntHelmetEnabled()) {
            if (!tntVisualPlayers.contains(uuid)) {
                ItemStack originalHelmet = holder.getInventory().getHelmet();
                ItemStack savedHelmet = originalHelmet == null ? null : originalHelmet.clone();
                holder.getInventory().setHelmet(new ItemStack(Material.TNT));
                originalHelmets.put(uuid, savedHelmet);
                tntVisualPlayers.add(uuid);
            } else {
                holder.getInventory().setHelmet(new ItemStack(Material.TNT));
            }
        }
        messages.send(holder, "holder-start");
    }

    public boolean isCurrentPotato(ItemStack item) {
        if (item == null
                || item.getType() != Material.POTATO
                || item.getAmount() != 1
                || potatoToken == null
                || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        String token = meta.getPersistentDataContainer().get(potatoKey, PersistentDataType.STRING);
        return potatoToken.equals(token);
    }

    private ItemStack createPotato() {
        ItemStack potato = new ItemStack(Material.POTATO);
        ItemMeta meta = potato.getItemMeta();
        meta.displayName(Component.text("烫手山芋", NamedTextColor.GOLD));
        meta.getPersistentDataContainer().set(potatoKey, PersistentDataType.STRING, potatoToken);
        potato.setItemMeta(meta);
        return potato;
    }

    private void restoreHotbarSlot(UUID uuid) {
        PlayerSnapshot snapshot = snapshots.get(uuid);
        Player player = Bukkit.getPlayer(uuid);
        if (snapshot == null || player == null || !player.isOnline()) {
            return;
        }
        try {
            player.getInventory().setItem(0, snapshot.firstHotbarItem());
            player.getInventory().setHeldItemSlot(snapshot.heldItemSlot());
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("恢复玩家 " + player.getName() + " 的第一格物品失败：" + exception.getMessage());
        }
    }

    private void clearVisuals(Player player) {
        UUID uuid = player.getUniqueId();
        if (!tntVisualPlayers.remove(uuid)) {
            return;
        }
        ItemStack originalHelmet = originalHelmets.remove(uuid);
        // 离线时由 PlayerSnapshot/RestoreRequest 在玩家可恢复时还原完整装备。
        if (player.isOnline()) {
            player.getInventory().setHelmet(originalHelmet == null ? null : originalHelmet.clone());
        }
    }

    private void enterSpectator(Player player) {
        if (player == null || !isEliminatedSpectator(player.getUniqueId())) {
            return;
        }
        player.setGameMode(GameMode.SPECTATOR);
        messages.send(player, "spectate-eliminated");
    }

    private static void ensureAdventure(Player player) {
        if (player != null && player.getGameMode() != GameMode.ADVENTURE) {
            player.setGameMode(GameMode.ADVENTURE);
        }
    }

    private void recordStats(UUID winnerUuid, boolean countWinner) {
        if (statsRecorded) {
            return;
        }
        statsRecorded = true;
        Set<UUID> statisticsPlayers = new LinkedHashSet<>(match.participants());
        statisticsPlayers.addAll(detachedPlayers);
        for (UUID uuid : statisticsPlayers) {
            if (!countWinner && uuid.equals(winnerUuid)) continue;
            try {
                String playerName = knownPlayerName(uuid);
                if (winnerUuid != null && uuid.equals(winnerUuid)) {
                    if (playerName == null) {
                        statsRepository.recordWin(uuid);
                    } else {
                        statsRepository.recordWin(uuid, playerName);
                    }
                } else {
                    if (playerName == null) {
                        statsRepository.recordLoss(uuid);
                    } else {
                        statsRepository.recordLoss(uuid, playerName);
                    }
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("保存玩家统计失败：" + exception.getMessage());
            }
        }
        try {
            statsRepository.save();
        } catch (RuntimeException error) {
            plugin.getLogger().warning("保存本局统计失败 " + error);
        }
    }

    private void scheduleFinish(boolean useReturnPoint) {
        if (finishTask != null || finishInProgress) {
            return;
        }
        finishTask = Bukkit.getScheduler().runTaskLater(plugin, () -> finishMatch(useReturnPoint), 60L);
    }

    private void finishMatch(boolean useReturnPoint) {
        if (finishInProgress) {
            return;
        }
        if (finishTask != null) {
            finishTask.cancel();
            finishTask = null;
        }
        Set<UUID> participants = new LinkedHashSet<>(match.participants());
        Location destination = useReturnPoint ? definition.returnPoint(plugin.getServer()) : null;
        finishInProgress = true;
        stopTicker();
        finishMatchNow(participants, destination);
    }

    private void finishMatchNow(Set<UUID> participants, Location destination) {
        if (!finishInProgress) {
            return;
        }
        for (UUID uuid : participants) {
            if (detachedPlayers.contains(uuid)) {
                continue;
            }
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                clearVisuals(player);
            }
            if (player != null) {
                removeSidebar(uuid, player);
            }
            if (snapshots.containsKey(uuid)) {
                restorePlayer(uuid, destination);
            } else if (player != null && player.isOnline()) {
                restoreQueuedPlayer(uuid, player);
            }
        }
        for (UUID uuid : new LinkedHashSet<>(match.queue())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                restoreQueuedPlayer(uuid, player);
            }
        }
        snapshots.clear();
        internalTeleports.clear();
        detachedPlayers.clear();
        tntVisualPlayers.clear();
        originalHelmets.clear();
        lastReturn.clear();
        playerNames.clear();
        transferCooldownUntilMillis = 0L;
        statsRecorded = false;
        potatoToken = null;
        if (match.state() == ArenaState.ENDING) {
            match.finish();
        }
        finishInProgress = false;
        match = new HotPotatoMatch(settings.rules(), random);
        matchSettings = null;
        notifyIdleListener();
    }

    private void finishStoppedMatch(Set<UUID> players) {
        if (finishInProgress) {
            return;
        }
        if (finishTask != null) {
            finishTask.cancel();
            finishTask = null;
        }
        Set<UUID> stoppedPlayers = new LinkedHashSet<>(players);
        finishInProgress = true;
        stopTicker();
        finishStoppedMatchNow(stoppedPlayers);
    }

    private void finishStoppedMatchNow(Set<UUID> players) {
        if (!finishInProgress) {
            return;
        }
        for (UUID uuid : players) {
            if (detachedPlayers.contains(uuid)) {
                continue;
            }
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                clearVisuals(player);
                removeSidebar(uuid, player);
            }
            if (snapshots.containsKey(uuid)) {
                restorePlayer(uuid, definition.returnPoint(plugin.getServer()));
            } else if (player != null && player.isOnline()) {
                restoreQueuedPlayer(uuid, player);
            }
        }
        snapshots.clear();
        internalTeleports.clear();
        detachedPlayers.clear();
        tntVisualPlayers.clear();
        originalHelmets.clear();
        lastReturn.clear();
        playerNames.clear();
        transferCooldownUntilMillis = 0L;
        statsRecorded = false;
        potatoToken = null;
        if (match.state() == ArenaState.ENDING) {
            match.finish();
        }
        finishInProgress = false;
        match = new HotPotatoMatch(settings.rules(), random);
        matchSettings = null;
        notifyIdleListener();
    }

    private boolean restorePlayer(UUID uuid, Location destination) {
        PlayerSnapshot snapshot = snapshots.remove(uuid);
        if (snapshot == null) {
            return !pendingRestores.containsKey(uuid);
        }
        Player player = Bukkit.getPlayer(uuid);
        RestoreRequest request = new RestoreRequest(snapshot, destination == null ? snapshot.location() : destination);
        if (player == null || !player.isOnline()) {
            rememberPendingRestore(uuid, request);
            return false;
        }
        if (player.isDead()) {
            rememberPendingRestore(uuid, request);
            try {
                player.spigot().respawn();
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("无法立即重生玩家 " + player.getName() + "，将在重生事件后恢复：" + exception.getMessage());
            }
            if (!player.isDead()) {
                RestoreRequest ready = pendingRestores.get(uuid);
                if (ready != null) {
                    return restoreRequest(player, ready);
                }
            }
            return false;
        }
        return restoreRequest(player, request);
    }

    static Location resolveRestoreDestination(Location requested, Location snapshot, org.bukkit.Server server) {
        return PlayerSnapshot.resolveLocation(requested == null ? snapshot : requested, server);
    }

    private boolean restoreRequest(Player player, RestoreRequest request) {
        try {
            Location destination = resolveRestoreDestination(
                    request.destination(), request.snapshot().location(), plugin.getServer());
            if (destination == null) {
                throw new IllegalStateException("恢复目标世界尚未加载");
            }
            internalTeleports.add(player.getUniqueId());
            if (player.getGameMode() == GameMode.SPECTATOR && player.getSpectatorTarget() != null) player.setSpectatorTarget(null);
            player.setFallDistance(0);
            if (!player.teleport(destination) || !destination.getWorld().equals(player.getWorld())
                    || player.getLocation().distanceSquared(destination) > 0.01) {
                throw new IllegalStateException("传送被取消");
            }
            request.snapshot().restore(player);
            player.saveData();
            forgetPendingRestore(player.getUniqueId());
            return true;
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("恢复玩家 " + player.getName() + " 状态失败，将在下次加入时重试：" + exception.getMessage());
            rememberPendingRestore(player.getUniqueId(), request);
            return false;
        } finally {
            internalTeleports.remove(player.getUniqueId());
        }
    }

    private void rememberPendingRestore(UUID uuid, RestoreRequest request) {
        pendingRestores.put(uuid, request);
        if (restoreRepository != null && !restoreRepository.put(name(), request)) {
            plugin.getLogger().warning("玩家 " + uuid + " 的恢复请求暂未写入磁盘，将在插件关闭时重试。");
        }
    }

    private void forgetPendingRestore(UUID uuid) {
        pendingRestores.remove(uuid);
        if (restoreRepository == null) {
            return;
        }
        if (!restoreRepository.remove(uuid)) {
            throw new IllegalStateException("未能清除恢复记录");
        }
    }

    private boolean restoreQueuedPlayer(UUID uuid, Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        Scoreboard original = originalScoreboards.get(uuid);
        Location originalLocation = queueOriginalLocations.get(uuid);
        try {
            if (original != null) {
                player.setScoreboard(original);
            }
            if (originalLocation != null && !teleportInternal(player, originalLocation)) {
                throw new IllegalStateException("传送被取消");
            }
            sidebar.remove(player, original);
            originalScoreboards.remove(uuid);
            queueOriginalLocations.remove(uuid);
            if (!match.participants().contains(uuid)) {
                playerNames.remove(uuid);
            }
            notifyIdleListener();
            return true;
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("恢复排队玩家 " + player.getName() + " 状态失败，将在下次加入时重试：" + exception.getMessage());
            return false;
        }
    }

    private void removeSidebar(UUID uuid, Player player) {
        Scoreboard original = snapshots.containsKey(uuid) ? snapshots.get(uuid).scoreboard() : originalScoreboards.get(uuid);
        sidebar.remove(player, original);
    }

    private void detachParticipant(Player player) {
        UUID uuid = player.getUniqueId();
        if (player.isOnline()) {
            clearVisuals(player);
        }
        removeSidebar(uuid, player);
        restorePlayer(uuid, definition.returnPoint(plugin.getServer()));
        detachedPlayers.add(uuid);
    }

    public boolean protectsEnvironment() {
        return activeSettings().protection().environment();
    }

    public void rescueVoid(Player player) {
        if (match.state() == ArenaState.RUNNING && match.isAlive(player.getUniqueId())
                && activeSettings().protection().voidEliminates()) {
            processEvents(match.eliminate(player.getUniqueId(), EliminationReason.BOUNDARY).events());
        } else {
            teleportInternal(player, definition.spawn(plugin.getServer()));
        }
    }

    private void enforceBoundary(Player player) {
        if (!match.isAlive(player.getUniqueId())
                || definition.contains(player.getLocation(), activeSettings().protection().height())) {
            return;
        }
        switch (activeSettings().boundaryMode()) {
            case NONE -> {
            }
            case RETURN_TO_SPAWN -> {
                int now = Bukkit.getCurrentTick();
                Integer last = lastReturn.get(player.getUniqueId());
                if (last != null && now - last < activeSettings().protection().returnTicks()) return;
                lastReturn.put(player.getUniqueId(), now);
                Location spawn = definition.spawn(plugin.getServer());
                if (spawn != null && teleportInternal(player, spawn)) {
                    messages.send(player, "returned-to-spawn");
                }
            }
            case ELIMINATE -> {
                MatchOutcome outcome = match.eliminate(player.getUniqueId(), EliminationReason.BOUNDARY);
                processEvents(outcome.events());
            }
        }
    }

    private void ensureTicker() {
        if (tickerTask == null) {
            tickerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
        }
        if (visualTask == null) {
            visualTask = Bukkit.getScheduler().runTaskTimer(plugin, this::visualTick, 1L, 5L);
        }
    }

    private void tick() {
        if (match.state() != ArenaState.COUNTDOWN && match.state() != ArenaState.RUNNING) {
            maybeStopTicker();
            return;
        }
        List<MatchEvent> events = match.tick();
        processEvents(events);
        if (match.state() == ArenaState.RUNNING) {
            for (UUID uuid : new LinkedHashSet<>(match.alive())) {
                if (match.state() != ArenaState.RUNNING) {
                    break;
                }
                Player player = Bukkit.getPlayer(uuid);
                if (player != null && player.isOnline() && !detachedPlayers.contains(uuid)) {
                    enforceBoundary(player);
                }
            }
        }
        maybeStopTicker();
    }

    private void visualTick() {
        if (match.state() == ArenaState.RUNNING) {
            PluginSettings gameSettings = activeSettings();
            UUID holderUuid = match.holder();
            Player holder = holderUuid == null ? null : Bukkit.getPlayer(holderUuid);
            if (holder != null && !detachedPlayers.contains(holderUuid) && match.isAlive(holderUuid)) {
                if (gameSettings.particlesEnabled()) {
                    holder.getWorld().spawnParticle(
                            gameSettings.particle(),
                            holder.getLocation().add(0.0, 1.7, 0.0),
                            gameSettings.particleAmount(),
                            0.25,
                            0.35,
                            0.25,
                            0.01
                    );
                }
            }
            for (UUID uuid : match.participants()) {
                Player player = Bukkit.getPlayer(uuid);
                if (detachedPlayers.contains(uuid) || player == null || !player.isOnline()) {
                    continue;
                }
                if (match.isAlive(uuid) && uuid.equals(holderUuid)) {
                    player.sendActionBar(messages.component("holder-actionbar", Map.of("seconds", match.roundRemaining())));
                } else if (match.isAlive(uuid)) {
                    player.sendActionBar(messages.component("player-actionbar", Map.of(
                            "holder", playerName(holderUuid),
                            "seconds", match.roundRemaining()
                    )));
                }
            }
        } else if (match.state() == ArenaState.COUNTDOWN) {
            for (UUID uuid : match.queue()) {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null) {
                    player.sendActionBar(messages.component("waiting-actionbar", Map.of("seconds", match.countdownRemaining())));
                }
            }
        }
        updateSidebars();
    }

    private void updateSidebars() {
        if (match.state() == ArenaState.WAITING || match.state() == ArenaState.COUNTDOWN) {
            for (UUID uuid : match.queue()) {
                if (detachedPlayers.contains(uuid)) {
                    continue;
                }
                Player player = Bukkit.getPlayer(uuid);
                if (player == null) {
                    continue;
                }
                String lines = match.state() == ArenaState.COUNTDOWN ? "sidebar.countdown" : "sidebar.waiting";
                Map<String, ?> values = waitingSidebarValues(
                        displayName(),
                        match.queue().size(),
                        match.rules().maximumPlayers(),
                        match.countdownRemaining(),
                        stateText()
                );
                sidebar.show(player, "sidebar.title", lines, values);
            }
            return;
        }

        if (match.state() == ArenaState.RUNNING) {
            for (UUID uuid : match.participants()) {
                if (detachedPlayers.contains(uuid)) {
                    continue;
                }
                Player player = Bukkit.getPlayer(uuid);
                if (player == null) {
                    continue;
                }
                String holderLine = uuid.equals(match.holder()) ? "你是持有者" : "继续躲避";
                sidebar.show(player, "sidebar.title", "sidebar.running", Map.of(
                        "arena", displayName(),
                        "alive", match.alive().size(),
                        "seconds", match.roundRemaining(),
                        "holder_line", holderLine
                ));
            }
            return;
        }

        if (match.state() == ArenaState.ENDING) {
            for (UUID uuid : match.participants()) {
                if (detachedPlayers.contains(uuid)) {
                    continue;
                }
                Player player = Bukkit.getPlayer(uuid);
                if (player != null) {
                    sidebar.show(player, "sidebar.title", "sidebar.ending", Map.of("arena", displayName()));
                }
            }
        }
    }

    private void broadcastQueue(String key, Map<String, ?> values) {
        for (UUID uuid : match.queue()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                messages.send(player, key, values);
            }
        }
    }

    private void broadcastParticipants(String key, Map<String, ?> values) {
        for (UUID uuid : match.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                messages.send(player, key, values);
            }
        }
    }

    private void broadcastPlayers(Set<UUID> players, String key, Map<String, ?> values) {
        for (UUID uuid : players) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                messages.send(player, key, values);
            }
        }
    }

    private void playSoundToQueue(PluginSettings.SoundSetting setting) {
        if (!setting.enabled()) {
            return;
        }
        for (UUID uuid : match.queue()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                player.playSound(player.getLocation(), setting.sound(), setting.volume(), setting.pitch());
            }
        }
    }

    private void playSoundToParticipants(PluginSettings.SoundSetting setting) {
        if (!setting.enabled()) {
            return;
        }
        for (UUID uuid : match.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                player.playSound(player.getLocation(), setting.sound(), setting.volume(), setting.pitch());
            }
        }
    }

    static Map<String, ?> waitingSidebarValues(
            String arena, int players, int maximum, int seconds, String state) {
        return Map.of(
                "arena", arena,
                "players", players,
                "maximum", maximum,
                "seconds", seconds,
                "state", state
        );
    }

    private String playerName(UUID uuid) {
        if (uuid == null) {
            return "-";
        }
        String knownName = knownPlayerName(uuid);
        return knownName == null ? uuid.toString().substring(0, 8) : knownName;
    }

    private void rememberPlayerName(Player player) {
        if (player == null || player.getName() == null || player.getName().isBlank()) {
            return;
        }
        playerNames.put(player.getUniqueId(), player.getName());
    }

    private String knownPlayerName(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        Player player = Bukkit.getPlayer(uuid);
        if (player != null && player.getName() != null && !player.getName().isBlank()) {
            rememberPlayerName(player);
            return player.getName();
        }
        String remembered = playerNames.get(uuid);
        if (remembered != null && !remembered.isBlank()) {
            return remembered;
        }
        return statsRepository.name(uuid);
    }

    private PluginSettings activeSettings() {
        if ((match.state() == ArenaState.RUNNING || match.state() == ArenaState.ENDING)
                && matchSettings != null) {
            return matchSettings;
        }
        return settings;
    }

    private boolean teleportInternal(Player player, Location location) {
        if (location == null || location.getWorld() == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        internalTeleports.add(uuid);
        try {
            player.setFallDistance(0);
            return player.teleport(location) && player.getWorld().equals(location.getWorld())
                    && player.getLocation().distanceSquared(location) <= 0.01;
        } finally {
            internalTeleports.remove(uuid);
        }
    }

    private void maybeStopTicker() {
        if (match.state() == ArenaState.WAITING && finishTask == null) {
            stopTicker();
            notifyIdleListener();
        }
    }

    private void stopTicker() {
        if (tickerTask != null) {
            tickerTask.cancel();
            tickerTask = null;
        }
        if (visualTask != null) {
            visualTask.cancel();
            visualTask = null;
        }
    }

    private void notifyIdleListener() {
        if (canDelete()) {
            idleListener.run();
        }
    }

    public void shutdown() {
        if (finishInProgress) {
            Set<UUID> players = new LinkedHashSet<>(match.participants());
            stopTicker();
            finishStoppedMatchNow(players);
        } else if (match.state() != ArenaState.WAITING
                || !match.queue().isEmpty() || !match.participants().isEmpty()) {
            MatchOutcome outcome = match.stop();
            if (outcome.success()) {
                processEvents(outcome.events());
            }
        }
        for (UUID uuid : new LinkedHashSet<>(pendingRestores.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                restorePending(uuid, player);
            } else {
                plugin.getLogger().info("玩家 " + uuid + " 的结算恢复记录已保存；插件再次启用后会继续处理。");
            }
        }
        LinkedHashSet<UUID> pendingQueuePlayers = new LinkedHashSet<>(originalScoreboards.keySet());
        pendingQueuePlayers.addAll(queueOriginalLocations.keySet());
        for (UUID uuid : pendingQueuePlayers) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                restoreQueuedPlayer(uuid, player);
            } else {
                plugin.getLogger().warning("玩家 " + uuid + " 的排队状态尚未恢复；排队状态不会跨插件重启保存。");
            }
        }
        stopTicker();
        if (finishTask != null) {
            finishTask.cancel();
            finishTask = null;
        }
        sidebar.clearAll();
    }
}
