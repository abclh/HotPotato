package com.hotpotato.matchmaking;

import com.hotpotato.api.WorldService;
import com.hotpotato.api.HotPotatoApi.*;
import com.hotpotato.GameNotifications;
import com.hotpotato.game.MatchEvent;
import com.hotpotato.arena.ArenaController;
import com.hotpotato.config.MessageService;
import com.hotpotato.config.PluginSettings;
import com.hotpotato.data.ArenaDefinition;
import com.hotpotato.data.LocationData;
import com.hotpotato.data.MatchmakingRepository;
import com.hotpotato.data.StatsRepository;
import com.hotpotato.game.MatchOutcome;
import com.hotpotato.player.PendingRestoreRepository;
import com.hotpotato.player.PlayerSnapshot;
import com.hotpotato.player.RestoreRequest;
import com.hotpotato.ui.SidebarService;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.random.RandomGenerator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lifecycle manager for the one global random-map matchmaking queue.
 * All methods are called from the Bukkit main thread.
 */
public final class MatchmakingManager {
    private static final Pattern INSTANCE_ID = Pattern.compile("(?:hpl_wait_(?:.+_)?|hpl_game_.+_)(\\d+)$");
    private static final String WAIT_PREFIX = "hpl_wait_";
    private static final String GAME_PREFIX = "hpl_game_";
    private static final String RANDOM_MATCH = "随机对局";

    private final JavaPlugin plugin;
    private final StatsRepository statsRepository;
    private final SidebarService sidebar;
    private final PendingRestoreRepository restoreRepository;
    private final MatchmakingRepository repository;
    private final WorldAccess worlds;
    private WorldService initializedService;
    private final InstanceRegistry registry;
    private final Set<UUID> internal = new HashSet<>();
    private final Set<String> deletes = new java.util.LinkedHashSet<>();
    private int lastOperation = Integer.MIN_VALUE;
    private BukkitTask cleanupTask;
    private boolean stopping;
    private final RandomGenerator random = new SplittableRandom();
    private final Map<String, WaitingRoom> rooms = new LinkedHashMap<>();
    private final Map<String, Transition> transitions = new LinkedHashMap<>();
    private final Map<String, ArenaController> games = new LinkedHashMap<>();
    private final Map<UUID, RestoreRequest> pendingRestores = new LinkedHashMap<>();
    private MatchmakingConfig config = new MatchmakingConfig();
    private boolean configLoaded;
    private PluginSettings settings;
    private MessageService messages;
    private BukkitTask ticker;
    private long nextId = 1L;

    public MatchmakingManager(
            JavaPlugin plugin,
            StatsRepository statsRepository,
            SidebarService sidebar,
            PendingRestoreRepository restoreRepository,
            PluginSettings settings,
            MessageService messages
    ) {
        this.plugin = plugin;
        this.statsRepository = statsRepository;
        this.sidebar = sidebar;
        this.restoreRepository = restoreRepository;
        this.settings = settings;
        this.messages = messages;
        this.repository = new MatchmakingRepository(plugin.getDataFolder(), plugin.getLogger());
        this.worlds = new WorldAccess(() -> Bukkit.getServicesManager().load(WorldService.class), plugin.getLogger());
        this.registry = new InstanceRegistry(plugin.getDataFolder(), plugin.getLogger());
    }

    public void load() {
        MatchmakingConfig loadedConfig = repository.load();
        config = loadedConfig;
        configLoaded = true;
        pendingRestores.clear();
        pendingRestores.putAll(restoreRepository.forArenaPrefix(GAME_PREFIX));
        pendingRestores.putAll(restoreRepository.forArenaPrefix(WAIT_PREFIX));
        refreshWorldService();
        for (Player online : Bukkit.getOnlinePlayers()) handleJoin(online);
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public boolean worldServiceAvailable() { return worlds.available(); }

    private void refreshWorldService() {
        WorldService service = worlds.current();
        if (initializedService == service) return;
        initializedService = service;
        if (service == null) return;
        normalizeConfiguredWorldReferences();
        for (String worldName : worlds.worldNames()) {
            Matcher matcher = INSTANCE_ID.matcher(worldName);
            if (matcher.find()) {
                try {
                    nextId = Math.max(nextId, Long.parseLong(matcher.group(1)) + 1L);
                } catch (NumberFormatException ignored) {
                    // The managed prefix is sufficient; a fresh numeric id is safe.
                }
            }
        }
        cleanupStaleInstances();
    }

    public void reload(PluginSettings newSettings, MessageService newMessages) {
        MatchmakingConfig loadedConfig = repository.load();
        config = loadedConfig;
        configLoaded = true;
        settings = newSettings;
        messages = newMessages;
        normalizeConfiguredWorldReferences();
    }

    public MatchmakingConfig config() {
        return config;
    }

    public List<String> managedWorldReferences() {
        return worlds.managedWorldReferences();
    }

    /** Returns the canonical managed world name at the player's current location. */
    public String currentManagedWorld(Player player) {
        return player == null ? null : worlds.resolveManagedWorldName(player.getWorld());
    }

    public List<String> configuredMapReferences() {
        return worlds.referencesForWorlds(config.maps().stream()
                .map(MatchMapDefinition::templateWorld)
                .toList());
    }

    public List<MatchMapDefinition> maps() {
        return config.maps().stream().toList();
    }

    public String displayMapName(MatchMapDefinition map) {
        return map == null ? "-" : worlds.displayName(map.templateWorld());
    }

    public List<Room> roomSnapshots() {
        List<Room> result = new ArrayList<>();
        for (WaitingRoom room : rooms.values()) {
            if (room.state() == WaitingRoom.State.LOCKED) continue;
            Phase phase = room.state() == WaitingRoom.State.COUNTDOWN ? Phase.COUNTDOWN : Phase.WAITING;
            result.add(new Room(room.worldName(), phase, room.players(), null, room.countdownRemaining()));
        }
        transitions.forEach((name, t) -> result.add(new Room(name, Phase.SECOND_WAIT,
                t.players.keySet(), null, t.remainingSeconds)));
        games.forEach((name, game) -> result.add(new Room(name, Phase.valueOf(game.state().name()),
                game.currentPlayers(), game.holder(), game.roundRemaining())));
        return List.copyOf(result);
    }

    public PlayerState playerSnapshot(UUID id) {
        ArenaController game = gameFor(id);
        Transition transition = transitionFor(id);
        WaitingRoom room = roomFor(id);
        String name = game != null ? game.name() : transition != null ? transition.gameWorld
                : room != null ? room.worldName() : null;
        return new PlayerState(isMember(id), isQueued(id), game != null && game.isAlive(id),
                game != null && game.isEliminatedSpectator(id), game != null && id.equals(game.holder()), name);
    }

    public MatchOutcome startInstance(String name) {
        if (stopping || !worlds.available()) return MatchOutcome.failure("world-service-missing");
        Transition transition = transitions.get(name);
        WaitingRoom room = rooms.get(name);
        if (transition != null && !transition.preparing) {
            if (transition.players.size() < settings.rules().minimumPlayers()) return MatchOutcome.failure("not-enough-players");
            transition.remainingSeconds = 0;
            GameNotifications.publish(name, new MatchEvent.CountdownTick(0));
        } else if (room != null && room.state() != WaitingRoom.State.LOCKED) {
            if (room.players().size() < settings.rules().minimumPlayers()) return MatchOutcome.failure("not-enough-players");
            room.state(WaitingRoom.State.COUNTDOWN);
            room.countdownRemaining(0);
            GameNotifications.publish(name, new MatchEvent.CountdownTick(0));
        } else {
            return MatchOutcome.failure("not-waiting");
        }
        return MatchOutcome.success(List.of());
    }

    public MatchOutcome requestStop(String name) {
        if (stopping) return MatchOutcome.failure("stopping");
        ArenaController game = games.get(name);
        if (game != null) return game.stop();
        if (!rooms.containsKey(name) && !transitions.containsKey(name)) return MatchOutcome.failure("unknown-instance");
        stopInstance(name);
        return MatchOutcome.success(List.of());
    }

    public List<String> instanceDescriptions() {
        List<String> result = new ArrayList<>();
        for (WaitingRoom room : rooms.values()) {
            result.add(room.worldName() + " [wait " + room.players().size() + "/"
                    + settings.rules().maximumPlayers() + " " + room.state() + "]");
        }
        for (Transition transition : transitions.values()) {
            result.add(transition.gameWorld + " [second-wait " + transition.players.size() + "/"
                    + settings.rules().maximumPlayers() + " seconds=" + transition.remainingSeconds + "]");
        }
        for (Map.Entry<String, ArenaController> entry : games.entrySet()) {
            ArenaController game = entry.getValue();
            result.add(game.displayName() + " [game " + game.stateText() + " "
                    + game.playerCount() + "/" + game.maximumPlayers() + "]");
        }
        return result;
    }

    public int waitingPlayerCount(UUID uuid) {
        WaitingRoom room = roomFor(uuid);
        return room == null ? 0 : room.players().size();
    }

    /** Defer only joins that would need a second clone in the same tick. */
    public void requestJoin(Player player, java.util.function.Consumer<MatchOutcome> result) {
        if (stopping || player == null || !player.isOnline()) {
            result.accept(MatchOutcome.failure(stopping ? "stopping" : "player-not-online"));
            return;
        }
        refreshWorldService();
        if (!worlds.available()) {
            result.accept(MatchOutcome.failure("world-service-missing"));
            return;
        }
        if (lastOperation == Bukkit.getCurrentTick() && selectRoom() == null) {
            Bukkit.getScheduler().runTask(plugin, () -> requestJoin(player, result));
            return;
        }
        result.accept(join(player));
    }

    private MatchOutcome join(Player player) {
        if (player == null || !player.isOnline()) {
            return MatchOutcome.failure("player-not-online");
        }
        UUID uuid = player.getUniqueId();
        if (player.isDead()) return MatchOutcome.failure("player-not-online");
        if (isMember(uuid)) {
            return MatchOutcome.failure("already-present:" + RANDOM_MATCH);
        }
        if (!isReady()) {
            return MatchOutcome.failure("matchmaking-not-ready");
        }

        WaitingRoom room = selectRoom();
        if (room == null) {
            String worldName = WAIT_PREFIX + nextId++;
            if (!cloneInstance(config.waitTemplateWorld(), worldName)) {
                return MatchOutcome.failure("wait-clone-failed");
            }
            room = new WaitingRoom(parseId(worldName), worldName);
            rooms.put(worldName, room);
        }

        player.closeInventory();
        PlayerSnapshot snapshot;
        try {
            snapshot = PlayerSnapshot.capture(player, player.getScoreboard(), player.getLocation());
        } catch (RuntimeException error) {
            deleteRoomIfEmpty(room);
            plugin.getLogger().warning("读取玩家快照失败 " + error);
            return MatchOutcome.failure("restore-failed");
        }
        if (!restoreRepository.checkpoint(room.worldName(), Map.of(uuid, snapshot), null)) {
            deleteRoomIfEmpty(room);
            return MatchOutcome.failure("restore-failed");
        }
        if (!room.add(uuid, snapshot)) {
            return MatchOutcome.failure("already-present");
        }
        if (!teleportToWaiting(player, room)) {
            room.remove(uuid);
            if (!restoreSnapshot(player, snapshot, snapshot.location())) {
                rememberPending(uuid, room.worldName(), snapshot, snapshot.location());
            }
            deleteRoomIfEmpty(room);
            return MatchOutcome.failure("join-teleport-failed");
        }
        if (room.state() == WaitingRoom.State.WAITING
                && room.players().size() >= settings.rules().minimumPlayers()) {
            startWaitingCountdown(room);
        }
        updateWaitingSidebar(room);
        return MatchOutcome.success(List.of());
    }

    public MatchOutcome leave(Player player) {
        if (player == null) {
            return MatchOutcome.failure("not-in-matchmaking");
        }
        UUID uuid = player.getUniqueId();
        RestoreRequest pending = pendingRestores.get(uuid);
        if (pending != null) {
            return restorePending(uuid, player) ? MatchOutcome.success(List.of())
                    : MatchOutcome.failure("restore-failed");
        }

        Transition transition = transitionFor(uuid);
        if (transition != null) {
            PlayerSnapshot snapshot = transition.players.remove(uuid);
            transition.source.remove(uuid);
            if (snapshot != null && !restoreSnapshot(player, snapshot, snapshot.location())) {
                rememberPending(uuid, transition.gameWorld, snapshot, snapshot.location());
                if (transition.players.size() < settings.rules().minimumPlayers()) {
                    cancelTransition(transition, true);
                }
                return MatchOutcome.failure("restore-failed");
            }
            if (transition.players.size() < settings.rules().minimumPlayers()) {
                cancelTransition(transition, true);
            }
            return snapshot == null ? MatchOutcome.failure("not-in-matchmaking") : MatchOutcome.success(List.of());
        }

        WaitingRoom room = roomFor(uuid);
        if (room != null) {
            PlayerSnapshot snapshot = room.remove(uuid);
            if (room.state() == WaitingRoom.State.COUNTDOWN
                    && room.players().size() < settings.rules().minimumPlayers()) {
                room.state(WaitingRoom.State.WAITING);
                room.countdownRemaining(0);
            }
            if (snapshot != null && !restoreSnapshot(player, snapshot, snapshot.location())) {
                rememberPending(uuid, room.worldName(), snapshot, snapshot.location());
                deleteRoomIfEmpty(room);
                return MatchOutcome.failure("restore-failed");
            }
            deleteRoomIfEmpty(room);
            return snapshot == null ? MatchOutcome.failure("not-in-matchmaking") : MatchOutcome.success(List.of());
        }

        ArenaController game = gameFor(uuid);
        return game == null ? MatchOutcome.failure("not-in-matchmaking") : game.leave(player);
    }

    public MatchOutcome exitSpectator(Player player) {
        ArenaController game = gameFor(player == null ? null : player.getUniqueId());
        return game == null ? MatchOutcome.failure("not-spectator") : game.exitSpectator(player);
    }

    public boolean isEliminatedSpectator(Player player) {
        ArenaController game = gameFor(player == null ? null : player.getUniqueId());
        return game != null && game.isEliminatedSpectator(player.getUniqueId());
    }

    public boolean isMember(UUID uuid) {
        return uuid != null && (roomFor(uuid) != null || transitionFor(uuid) != null
                || gameFor(uuid) != null || pendingRestores.containsKey(uuid));
    }

    public boolean isQueued(UUID uuid) {
        return uuid != null && (roomFor(uuid) != null || transitionFor(uuid) != null
                || (gameFor(uuid) != null && gameFor(uuid).isQueued(uuid)));
    }

    /** Whether the player is in a cloned game instance's second waiting phase. */
    public boolean isInSecondWait(UUID uuid) {
        return uuid != null && transitionFor(uuid) != null;
    }

    public ArenaController findByPlayer(UUID uuid) {
        return gameFor(uuid);
    }

    public ArenaController activeArena(Player player) {
        ArenaController game = gameFor(player == null ? null : player.getUniqueId());
        return game != null && game.isActiveParticipant(player.getUniqueId()) ? game : null;
    }

    public boolean handleJoin(Player player) {
        if (player == null) {
            return false;
        }
        RestoreRequest request = pendingRestores.get(player.getUniqueId());
        if (request != null) {
            return restorePending(player.getUniqueId(), player);
        }
        ArenaController game = gameFor(player.getUniqueId());
        if (game != null && game.hasPendingRestore(player.getUniqueId())) {
            game.restorePending(player.getUniqueId(), player);
            return true;
        }
        if (game != null && game.hasPendingQueueRestore(player.getUniqueId())) {
            game.restoreQueued(player.getUniqueId(), player);
            return true;
        }
        return false;
    }

    public boolean handleQuit(Player player) {
        if (player == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        Transition transition = transitionFor(uuid);
        if (transition != null) {
            PlayerSnapshot snapshot = transition.players.remove(uuid);
            transition.source.remove(uuid);
            if (snapshot != null) {
                rememberPending(uuid, transition.gameWorld, snapshot, transition.config.returnPoint(plugin.getServer()));
            }
            if (transition.players.size() < settings.rules().minimumPlayers()) {
                cancelTransition(transition, true);
            }
            return true;
        }
        WaitingRoom room = roomFor(uuid);
        if (room != null) {
            PlayerSnapshot snapshot = room.remove(uuid);
            if (snapshot != null) {
                rememberPending(uuid, room.worldName(), snapshot, config.returnPoint(plugin.getServer()));
            }
            if (room.state() == WaitingRoom.State.COUNTDOWN
                    && room.players().size() < settings.rules().minimumPlayers()) {
                room.state(WaitingRoom.State.WAITING);
                room.countdownRemaining(0);
            }
            deleteRoomIfEmpty(room);
            return true;
        }
        ArenaController game = gameFor(uuid);
        if (game != null) {
            game.handleQuit(player);
            return true;
        }
        return pendingRestores.containsKey(uuid);
    }

    public boolean handleDeath(Player player) {
        if (player != null && (pendingRestores.containsKey(player.getUniqueId())
                || roomFor(player.getUniqueId()) != null || transitionFor(player.getUniqueId()) != null)) {
            return true;
        }
        ArenaController game = gameFor(player == null ? null : player.getUniqueId());
        if (game == null) {
            return false;
        }
        game.handleDeath(player);
        return true;
    }

    public boolean handleRespawn(Player player) {
        if (player == null) {
            return false;
        }
        WaitingRoom room = roomFor(player.getUniqueId());
        if (room != null) {
            Location location = waitingLocation(room);
            if (location != null) {
                player.setRespawnLocation(location, true);
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && room.contains(player.getUniqueId())) {
                    ensureAdventure(player);
                    updateWaitingSidebar(room);
                }
            });
            return true;
        }
        Transition transition = transitionFor(player.getUniqueId());
        if (transition != null) {
            Location location = transition.map.lobby(worlds.loadedWorld(transition.gameWorld));
            if (location != null) {
                player.setRespawnLocation(location, true);
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && transition.players.containsKey(player.getUniqueId())) {
                    ensureAdventure(player);
                    updateTransitionSidebar(transition);
                }
            });
            return true;
        }
        ArenaController game = gameFor(player.getUniqueId());
        if (game == null) {
            UUID uuid = player.getUniqueId();
            if (!pendingRestores.containsKey(uuid)) {
                return false;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) {
                    restorePending(uuid, player);
                }
            });
            return true;
        }
        game.handleRespawn(player);
        return true;
    }

    public boolean handleMove(Player player) {
        if (player == null) {
            return false;
        }
        WaitingRoom room = roomFor(player.getUniqueId());
        if (room != null) {
            keepInInstance(player, room.worldName(), waitingLocation(room));
            return true;
        }
        Transition transition = transitionFor(player.getUniqueId());
        if (transition != null) {
            keepInInstance(player, transition.gameWorld,
                    transition.map.lobby(worlds.loadedWorld(transition.gameWorld)));
            return true;
        }
        ArenaController game = activeArena(player);
        if (game == null) {
            return false;
        }
        game.handleMove(player);
        return true;
    }

    public boolean setReturnPoint(Player player) {
        if (player == null) {
            return false;
        }
        config.setReturnPoint(player.getLocation());
        return save();
    }

    /** Sets both the waiting template and its lobby point from the player's current world. */
    public boolean setWait(Player player) {
        if (player == null) {
            return false;
        }
        String canonicalName = worlds.resolveManagedWorldName(player.getWorld());
        if (canonicalName == null || canonicalName.isBlank()) {
            return false;
        }
        config.setWaitTemplateWorld(canonicalName);
        config.setWaitLobbyData(canonicalName, LocationData.from(player.getLocation()));
        return save();
    }

    public boolean setWaitTemplate(String worldName) {
        if (!configureWaitTemplate(config, worlds, worldName)) {
            return false;
        }
        return save();
    }

    /** Sets the waiting template from the player's current managed world. */
    public boolean setWaitTemplate(Player player) {
        if (player == null) {
            return false;
        }
        String canonicalName = worlds.resolveManagedWorldName(player.getWorld());
        if (canonicalName == null || canonicalName.isBlank()) {
            return false;
        }
        return configureCanonicalWaitTemplate(config, canonicalName) && save();
    }

    public boolean setWaitLobby(Player player) {
        if (player == null || config.waitTemplateWorld() == null
                || !config.waitTemplateWorld().equals(worlds.resolveManagedWorldName(player.getWorld()))) {
            return false;
        }
        config.setWaitLobbyData(config.waitTemplateWorld(), LocationData.from(player.getLocation()));
        return save();
    }

    public boolean setSecondWait(int seconds) {
        if (seconds < 0) {
            return false;
        }
        config.setSecondWaitSeconds(seconds);
        return save();
    }

    public boolean addMap(String templateWorldReference) {
        if (!configureMap(config, worlds, templateWorldReference)) {
            return false;
        }
        return save();
    }

    /** Registers the player's current managed world as a map template. */
    public boolean addMap(Player player) {
        if (player == null) {
            return false;
        }
        String canonicalName = worlds.resolveManagedWorldName(player.getWorld());
        return canonicalName != null
                && !canonicalName.isBlank()
                && configureCanonicalMap(config, canonicalName)
                && save();
    }

    static boolean configureWaitTemplate(
            MatchmakingConfig config, ManagedWorldResolver resolver, String requestedWorldName) {
        if (config == null || resolver == null) {
            return false;
        }
        String canonicalName = resolver.resolveManagedWorldName(requestedWorldName);
        return configureCanonicalWaitTemplate(config, canonicalName);
    }

    static boolean configureCanonicalWaitTemplate(MatchmakingConfig config, String canonicalName) {
        if (config == null || canonicalName == null || canonicalName.isBlank()) {
            return false;
        }
        config.setWaitTemplateWorld(canonicalName);
        return true;
    }

    static boolean configureMap(
            MatchmakingConfig config, ManagedWorldResolver resolver, String requestedTemplateWorld) {
        if (config == null || resolver == null) {
            return false;
        }
        String canonicalTemplateWorld = resolver.resolveManagedWorldName(requestedTemplateWorld);
        return configureCanonicalMap(config, canonicalTemplateWorld);
    }

    static boolean configureCanonicalMap(MatchmakingConfig config, String canonicalTemplateWorld) {
        return config != null
                && canonicalTemplateWorld != null
                && !canonicalTemplateWorld.isBlank()
                && config.addMapForTemplateWorld(canonicalTemplateWorld);
    }

    public boolean removeMap(String templateWorldReference) {
        MatchMapDefinition map = configuredMap(templateWorldReference);
        if (map == null || config.removeMap(map.storageKey()) == null) {
            return false;
        }
        return save();
    }

    public boolean enableMap(String templateWorldReference, boolean enabled) {
        MatchMapDefinition map = configuredMap(templateWorldReference);
        if (map == null) {
            return false;
        }
        map.setEnabled(enabled);
        return save();
    }

    public boolean setMapLocation(String templateWorldReference, MapLocation type, Player player) {
        MatchMapDefinition map = configuredMap(templateWorldReference);
        if (map == null || player == null
                || !map.templateWorld().equals(worlds.resolveManagedWorldName(player.getWorld()))) {
            return false;
        }
        LocationData location = LocationData.from(player.getLocation());
        switch (type) {
            case LOBBY -> map.setLobbyData(location);
            case SPAWN -> map.setSpawnData(location);
            case POS1 -> map.setPos1Data(location);
            case POS2 -> map.setPos2Data(location);
        }
        return save();
    }

    /** Sets a registered map location on the player's current managed world. */
    public boolean setCurrentMapLocation(MapLocation type, Player player) {
        if (player == null) {
            return false;
        }
        String canonicalName = worlds.resolveManagedWorldName(player.getWorld());
        return canonicalName != null && setMapLocation(canonicalName, type, player);
    }

    public String info() {
        return "wait=" + config.waitTemplateWorld() + ", second-wait=" + config.secondWaitSeconds()
                + ", maps=" + config.maps().size() + ", validate=" + validate();
    }

    public String validate() {
        if (!worlds.available()) return "世界管理服务未接入，无法匹配";
        if (config.waitTemplateWorld() == null || !worlds.isManagedWorld(config.waitTemplateWorld())) {
            return "等待模板世界不存在或未由世界服务管理";
        }
        if (config.waitLobbyWorld() == null || !config.waitTemplateWorld().equals(config.waitLobbyWorld())) {
            return "等待大厅位置必须位于等待模板世界";
        }
        if (worlds.loadedWorld(config.waitTemplateWorld()) == null) {
            return "等待模板世界未加载";
        }
        if (config.waitLobby() == null) {
            return "等待大厅位置未配置";
        }
        if (config.returnPoint(plugin.getServer()) == null) {
            return "返回位置未配置或世界未加载";
        }
        List<String> errors = new ArrayList<>();
        int ready = 0;
        for (MatchMapDefinition map : config.maps()) {
            if (!map.enabled()) continue;
            String error = mapError(map);
            if (error == null) ready++;
            else errors.add(map.templateWorld() + " " + error);
        }
        return (ready == 0 ? "没有可用游戏地图" : "OK (" + ready + " 张地图)") +
                (errors.isEmpty() ? "" : "，请检查 " + String.join("，", errors));
    }

    private String mapError(MatchMapDefinition map) {
        if (!worlds.isManagedWorld(map.templateWorld())) return "模板未登记";
        String error = map.geometryError(settings.protection().height());
        World world = worlds.loadedWorld(map.templateWorld());
        if (error == null && world != null && !safeSpawn(map.spawn(world))) return "出生点存在碰撞或危险";
        return error;
    }

    private static boolean safeSpawn(Location spawn) {
        if (spawn == null || spawn.getWorld() == null) return false;
        World world = spawn.getWorld();
        int y = spawn.getBlockY();
        if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) return false;
        var feet = spawn.getBlock();
        var ground = feet.getRelative(0, -1, 0);
        var head = feet.getRelative(0, 1, 0);
        boolean supported = !ground.isPassable() || (!feet.isPassable()
                && feet.getBoundingBox().getMaxY() <= spawn.getY() + 0.001);
        return supported && (feet.isPassable() || feet.getBoundingBox().getMaxY() <= spawn.getY() + 0.001)
                && head.isPassable()
                && !dangerous(feet.getType()) && !dangerous(head.getType()) && !dangerous(ground.getType());
    }

    private static boolean dangerous(org.bukkit.Material type) {
        return switch (type) {
            case LAVA, FIRE, SOUL_FIRE, MAGMA_BLOCK, CACTUS, CAMPFIRE, SOUL_CAMPFIRE -> true;
            default -> false;
        };
    }

    public void stopInstance(String worldName) {
        if (worldName == null) {
            return;
        }
        Transition transition = transitions.get(worldName);
        if (transition != null) {
            cancelTransition(transition, false);
            return;
        }
        ArenaController game = games.get(worldName);
        if (game != null) {
            game.stop();
            return;
        }
        WaitingRoom room = rooms.get(worldName);
        if (room != null) {
            for (Transition active : new ArrayList<>(transitions.values())) {
                if (active.source == room) {
                    cancelTransition(active, false);
                }
            }
            for (UUID uuid : room.copyPlayers()) {
                Player player = Bukkit.getPlayer(uuid);
                PlayerSnapshot snapshot = room.remove(uuid);
                if (snapshot != null && !restoreSnapshot(player, snapshot, snapshot.location())) {
                    rememberPending(uuid, room.worldName(), snapshot, snapshot.location());
                }
            }
            deleteRoomIfEmpty(room);
        }
    }

    private boolean cloneInstance(String template, String name) {
        if (!registry.available() || worlds.isManagedWorld(name) || Bukkit.getWorld(name) != null) return false;
        lastOperation = Bukkit.getCurrentTick();
        long start = System.nanoTime();
        boolean cloned = worlds.cloneWorld(template, name);
        World world = worlds.loadedWorld(name);
        plugin.getLogger().fine("克隆 " + name + " 用时 " + (System.nanoTime() - start) / 1_000_000 + "ms");
        if (!cloned || world == null || !name.equals(world.getName())
                || !worlds.isManagedWorld(name) || !registry.register(name, world.getUID(), template)) {
            plugin.getLogger().warning("创建或登记副本失败，请检查 " + name);
            return false;
        }
        return true;
    }

    public void cleanupStaleInstances() {
        for (String name : worlds.worldNames()) {
            if (!isInstanceWorldName(name)) continue;
            World world = Bukkit.getWorld(name);
            if (world != null && registry.owns(name, world.getUID())) {
                queueDelete(name);
            } else if (!stopping) {
                plugin.getLogger().warning("跳过未登记、未加载或身份不符的世界 " + name);
            }
        }
    }

    private void queueDelete(String name) {
        deletes.add(name);
        if (!stopping && cleanupTask == null) {
            cleanupTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                if (lastOperation == Bukkit.getCurrentTick()) return;
                drainOne();
                if (deletes.isEmpty()) {
                    cleanupTask.cancel();
                    cleanupTask = null;
                }
            }, 1L, 1L);
        }
    }

    private void drainOne() {
        String name = deletes.iterator().next();
        deletes.remove(name);
        World world = Bukkit.getWorld(name);
        if (!configLoaded || world == null || !name.equals(world.getName()) || !registry.owns(name, world.getUID()) || !world.getPlayers().isEmpty()
                || !restoreRepository.safeToClean() || restoreRepository.hasArena(name)
                || activeInstanceWorlds(rooms, transitions, games).contains(name)
                || name.equalsIgnoreCase(config.waitTemplateWorld()) || name.equalsIgnoreCase(config.waitLobbyWorld())
                || name.equalsIgnoreCase(config.returnWorld())
                || config.maps().stream().anyMatch(m -> name.equalsIgnoreCase(m.templateWorld()))) return;
        lastOperation = Bukkit.getCurrentTick();
        long start = System.nanoTime();
        if (worlds.deleteWorld(name, world.getUID())) registry.forget(name);
        else plugin.getLogger().warning("删除副本失败，保留登记 " + name);
        plugin.getLogger().fine("删除 " + name + " 用时 " + (System.nanoTime() - start) / 1_000_000 + "ms");
    }

    public void shutdown() {
        stopping = true;
        if (cleanupTask != null) cleanupTask.cancel();
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        for (Transition transition : new ArrayList<>(transitions.values())) {
            cancelTransition(transition, false);
        }
        for (WaitingRoom room : new ArrayList<>(rooms.values())) {
            for (UUID uuid : room.copyPlayers()) {
                Player player = Bukkit.getPlayer(uuid);
                PlayerSnapshot snapshot = room.remove(uuid);
                if (snapshot != null && !restoreSnapshot(player, snapshot, snapshot.location())) {
                    rememberPending(uuid, room.worldName(), snapshot, snapshot.location());
                }
            }
            deleteRoomIfEmpty(room);
        }
        for (ArenaController game : new ArrayList<>(games.values())) {
            game.shutdown();
        }
        games.clear();
        if (configLoaded) {
            save();
        }
        cleanupStaleInstances();
        while (!deletes.isEmpty()) drainOne();
    }

    public boolean save() {
        return configLoaded && config != null && repository.save(config);
    }

    public enum MapLocation {
        LOBBY,
        SPAWN,
        POS1,
        POS2
    }

    private void tick() {
        refreshWorldService();
        if (!worlds.available()) {
            for (String name : List.copyOf(rooms.keySet())) stopInstance(name);
            return;
        }
        // Snapshot transitions before ticking rooms: a transition created by
        // lockRoom must receive its full configured second-round wait.
        List<Transition> transitionsAtStart = new ArrayList<>(transitions.values());
        for (WaitingRoom room : new ArrayList<>(rooms.values())) {
            try {
                tickWaiting(room);
            } catch (RuntimeException error) {
                plugin.getLogger().severe("准备等待房失败 " + room.worldName() + " " + error);
                stopInstance(room.worldName());
            }
        }
        for (Transition transition : transitionsAtStart) {
            if (!transitions.containsKey(transition.gameWorld)) continue;
            try {
                tickTransition(transition);
            } catch (RuntimeException error) {
                plugin.getLogger().severe("准备地图失败 " + transition.gameWorld + " " + error);
                stopInstance(transition.gameWorld);
            }
        }
    }

    private void tickWaiting(WaitingRoom room) {
        if (room.state() == WaitingRoom.State.LOCKED) return;
        if (room.state() != WaitingRoom.State.COUNTDOWN) {
            if (room.players().size() >= settings.rules().minimumPlayers()) startWaitingCountdown(room);
            else updateWaitingSidebar(room);
            return;
        }
        if (room.players().size() < settings.rules().minimumPlayers()) {
            room.state(WaitingRoom.State.WAITING);
            room.countdownRemaining(0);
            GameNotifications.publish(room.worldName(), new MatchEvent.CountdownCancelled());
            broadcast(room.players(), "countdown-cancel", Map.of("arena", RANDOM_MATCH));
            updateWaitingSidebar(room);
            return;
        }
        if (room.countdownRemaining() > 0) {
            room.countdownRemaining(room.countdownRemaining() - 1);
            GameNotifications.publish(room.worldName(), new MatchEvent.CountdownTick(room.countdownRemaining()));
        }
        if (room.countdownRemaining() <= 0) {
            lockRoom(room);
        } else {
            updateWaitingSidebar(room);
        }
    }

    private void tickTransition(Transition transition) {
        for (UUID uuid : new ArrayList<>(transition.players.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                PlayerSnapshot snapshot = transition.players.remove(uuid);
                transition.source.remove(uuid);
                if (snapshot != null) {
                    rememberPending(uuid, transition.gameWorld, snapshot,
                            transition.config.returnPoint(plugin.getServer()));
                }
            }
        }
        if (transition.players.size() < settings.rules().minimumPlayers()) {
            cancelTransition(transition, true);
            return;
        }
        if (transition.remainingSeconds > 0) {
            transition.remainingSeconds--;
            GameNotifications.publish(transition.gameWorld, new MatchEvent.CountdownTick(transition.remainingSeconds));
        }
        if (transition.remainingSeconds <= 0) {
            beginGame(transition);
        } else {
            broadcast(transition.players.keySet(), "second-wait-tick", secondWaitValues(transition));
            updateTransitionSidebar(transition);
        }
    }

    private void startWaitingCountdown(WaitingRoom room) {
        if (!rooms.containsKey(room.worldName()) || room.state() == WaitingRoom.State.LOCKED) {
            return;
        }
        room.state(WaitingRoom.State.COUNTDOWN);
        room.countdownRemaining(settings.rules().waitingCountdownSeconds());
        GameNotifications.publish(room.worldName(), new MatchEvent.CountdownStarted(room.countdownRemaining()));
        broadcast(room.players(), "countdown-start", Map.of(
                "arena", RANDOM_MATCH, "seconds", room.countdownRemaining()));
    }

    private void retry(WaitingRoom room, MatchMapDefinition map) {
        broadcast(room.players(), "instance-create-failed", Map.of());
        if (room.failed(map.templateWorld(), settings.protection().attempts())) {
            stopInstance(room.worldName());
            return;
        }
        room.state(WaitingRoom.State.COUNTDOWN);
        room.countdownRemaining(settings.protection().retrySeconds());
        GameNotifications.publish(room.worldName(), new MatchEvent.CountdownStarted(room.countdownRemaining()));
    }

    private void lockRoom(WaitingRoom room) {
        if (room.state() == WaitingRoom.State.LOCKED) {
            return;
        }
        if (room.players().size() < settings.rules().minimumPlayers()) {
            room.state(WaitingRoom.State.WAITING);
            room.countdownRemaining(0);
            return;
        }
        if (lastOperation == Bukkit.getCurrentTick()) return;
        List<MatchMapDefinition> readyMaps = config.maps().stream()
                .filter(MatchMapDefinition::enabled).filter(m -> mapError(m) == null).toList();
        if (readyMaps.isEmpty()) {
            broadcast(room.players(), "instance-create-failed", Map.of());
            stopInstance(room.worldName());
            return;
        }
        var choices = readyMaps.stream().filter(m -> !room.tried(m.templateWorld())).toList();
        if (choices.isEmpty()) choices = readyMaps;
        MatchMapDefinition map = choices.get(random.nextInt(choices.size()));
        room.state(WaitingRoom.State.LOCKED);
        String gameWorld = GAME_PREFIX + safe(map.templateWorld()) + "_" + nextId++;
        if (!cloneInstance(map.templateWorld(), gameWorld)) {
            retry(room, map);
            return;
        }
        World world = worlds.loadedWorld(gameWorld);
        Location lobby = map.lobby(world);
        if (world == null || lobby == null || !safeSpawn(map.spawn(world))
                || !restoreRepository.checkpoint(gameWorld, room.snapshots(), config.returnPoint(plugin.getServer()))) {
            queueDelete(gameWorld);
            retry(room, map);
            return;
        }

        Transition transition = new Transition(
                config, map, room, gameWorld, new LinkedHashMap<>(room.snapshots()), config.secondWaitSeconds());
        transitions.put(gameWorld, transition);
        room.resetFailures();
        for (UUID uuid : new ArrayList<>(transition.players.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                PlayerSnapshot snapshot = transition.players.remove(uuid);
                room.remove(uuid);
                if (snapshot != null) {
                    rememberPending(uuid, gameWorld, snapshot, config.returnPoint(plugin.getServer()));
                }
                continue;
            }
            if (!teleport(player, lobby)) {
                cancelTransition(transition, false);
                return;
            }
            ensureAdventure(player);
        }
        if (transition.players.size() < settings.rules().minimumPlayers()) {
            cancelTransition(transition, true);
        } else if (transition.remainingSeconds == 0) {
            beginGame(transition);
        } else {
            GameNotifications.publish(gameWorld, new MatchEvent.CountdownStarted(transition.remainingSeconds));
            broadcast(transition.players.keySet(), "second-wait-start", secondWaitValues(transition));
            updateTransitionSidebar(transition);
        }
    }

    private void beginGame(Transition transition) {
        if (!transitions.containsKey(transition.gameWorld)) {
            return;
        }
        if (transition.players.size() < settings.rules().minimumPlayers()) {
            cancelTransition(transition, true);
            return;
        }
        World world = worlds.loadedWorld(transition.gameWorld);
        Location lobby = transition.map.lobby(world);
        Location spawn = transition.map.spawn(world);
        Location pos1 = transition.map.pos1(world);
        Location pos2 = transition.map.pos2(world);
        Location returnPoint = transition.config.returnPoint(plugin.getServer());
        if (world == null || lobby == null || !safeSpawn(spawn) || pos1 == null || pos2 == null
                || returnPoint == null || transition.map.geometryError(settings.protection().height()) != null) {
            cancelTransition(transition, false);
            return;
        }
        ArenaController game = createGameController(transition, lobby, returnPoint, spawn, pos1, pos2);
        transition.preparing = true;
        for (Map.Entry<UUID, PlayerSnapshot> entry : new LinkedHashMap<>(transition.players).entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || player.isDead() || !game.joinWithSnapshot(player, entry.getValue()).success()) {
                cancelTransition(transition, false);
                return;
            }
        }
        if (!worlds.available() || !game.prepareRoster(this::teleport) || !transitions.containsKey(transition.gameWorld)
                || !game.allPlayers().equals(transition.players.keySet())) {
            cancelTransition(transition, false);
            return;
        }
        games.put(transition.gameWorld, game);
        transitions.remove(transition.gameWorld);
        rooms.remove(transition.source.worldName());
        transition.source.clear();
        queueDelete(transition.source.worldName());
        if (!game.forceStart().success()) game.shutdown();
    }

    private ArenaController createGameController(
            Transition transition, Location lobby, Location returnPoint,
            Location spawn, Location pos1, Location pos2) {
        ArenaDefinition definition = new ArenaDefinition(transition.gameWorld);
        definition.setLobby(lobby);
        definition.setReturnPoint(returnPoint);
        definition.setSpawn(spawn);
        definition.setPos1(pos1);
        definition.setPos2(pos2);
        ArenaController controller = new ArenaController(
                plugin, definition, settings, messages, statsRepository, sidebar, restoreRepository);
        controller.setDisplayName(displayMapName(transition.map));
        controller.setIdleListener(() -> onGameIdle(transition.gameWorld));
        return controller;
    }

    private void onGameIdle(String gameWorld) {
        ArenaController game = games.get(gameWorld);
        if (game == null || !game.canDelete()) {
            return;
        }
        games.remove(gameWorld);
        queueDelete(gameWorld);
    }

    private void cancelTransition(Transition transition, boolean restartCountdown) {
        if (!transitions.remove(transition.gameWorld, transition)) {
            return;
        }
        if (restartCountdown && (transition.preparing || !restoreRepository.checkpoint(
                transition.source.worldName(), transition.players, null))) restartCountdown = false;
        for (Map.Entry<UUID, PlayerSnapshot> entry : transition.players.entrySet()) {
            UUID uuid = entry.getKey();
            PlayerSnapshot snapshot = entry.getValue();
            Player player = Bukkit.getPlayer(uuid);
            if (restartCountdown) {
                if (!transition.source.contains(uuid)) {
                    transition.source.add(uuid, snapshot);
                }
                if (player == null || !player.isOnline()) {
                    rememberPending(uuid, transition.gameWorld, snapshot, snapshot.location());
                    transition.source.remove(uuid);
                } else {
                    Location waitLobby = transition.config.waitLobby(worlds.loadedWorld(transition.source.worldName()));
                    if (waitLobby == null || !teleport(player, waitLobby)) {
                        transition.source.remove(uuid);
                        if (!restoreSnapshot(player, snapshot, snapshot.location())) {
                            rememberPending(uuid, transition.gameWorld, snapshot, snapshot.location());
                        }
                    } else {
                        ensureAdventure(player);
                    }
                }
            } else {
                transition.source.remove(uuid);
                if (!restoreSnapshot(player, snapshot, snapshot.location())) {
                    rememberPending(uuid, transition.gameWorld, snapshot, snapshot.location());
                }
            }
        }
        GameNotifications.publish(transition.gameWorld, new MatchEvent.CountdownCancelled());
        int waitingCountdown = settings.rules().waitingCountdownSeconds();
        int minimumPlayers = settings.rules().minimumPlayers();
        int playerCount = transition.source.players().size();
        resetWaitingRoomAfterTransitionCancellation(
                transition.source, restartCountdown, waitingCountdown, playerCount, minimumPlayers);
        if (!restoreRepository.hasArena(transition.gameWorld)) {
            queueDelete(transition.gameWorld);
        }
        if (restartCountdown && playerCount >= minimumPlayers && waitingCountdown > 0) {
            startWaitingCountdown(transition.source);
        } else {
            if (restartCountdown && playerCount >= minimumPlayers && waitingCountdown <= 0) {
                GameNotifications.publish(transition.source.worldName(), new MatchEvent.CountdownStarted(0));
                broadcast(transition.source.players(), "countdown-start", Map.of(
                        "arena", RANDOM_MATCH, "seconds", transition.source.countdownRemaining()));
            }
            updateWaitingSidebar(transition.source);
        }
        deleteRoomIfEmpty(transition.source);
    }

    private WaitingRoom selectRoom() {
        return rooms.values().stream()
                .filter(room -> room.state() == WaitingRoom.State.WAITING
                        || room.state() == WaitingRoom.State.COUNTDOWN)
                .filter(room -> room.players().size() < settings.rules().maximumPlayers())
                .sorted(Comparator.comparingInt((WaitingRoom room) -> room.players().size()).reversed()
                        .thenComparingLong(WaitingRoom::id))
                .findFirst().orElse(null);
    }

    private boolean teleportToWaiting(Player player, WaitingRoom room) {
        Location location = waitingLocation(room);
        if (location == null || !teleport(player, location)) {
            return false;
        }
        ensureAdventure(player);
        return player.getGameMode() == GameMode.ADVENTURE;
    }

    private void updateWaitingSidebar(WaitingRoom room) {
        String lines = room.state() == WaitingRoom.State.COUNTDOWN
                ? "sidebar.countdown" : "sidebar.waiting";
        for (UUID uuid : room.players()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                sidebar.show(player, "sidebar.title", lines, Map.of(
                        "arena", RANDOM_MATCH,
                        "players", room.players().size(),
                        "maximum", settings.rules().maximumPlayers(),
                        "seconds", room.countdownRemaining(),
                        "state", room.state().name()
                ));
            }
        }
    }

    private void deleteRoomIfEmpty(WaitingRoom room) {
        if (!room.players().isEmpty() || transitions.values().stream().anyMatch(t -> t.source == room)) {
            return;
        }
        rooms.remove(room.worldName(), room);
        if (!restoreRepository.hasArena(room.worldName())) {
            queueDelete(room.worldName());
        }
    }

    private void rememberPending(UUID uuid, String owner, PlayerSnapshot snapshot, Location destination) {
        if (uuid == null || snapshot == null) {
            return;
        }
        RestoreRequest request = new RestoreRequest(snapshot, destination);
        pendingRestores.put(uuid, request);
        restoreRepository.put(owner, request);
    }

    private boolean restorePending(UUID uuid, Player player) {
        RestoreRequest request = pendingRestores.get(uuid);
        if (request == null || player == null || !player.isOnline() || player.isDead()) {
            return false;
        }
        try {
            Location destination = request.destination() == null
                    ? request.snapshot().location() : request.destination();
            destination = PlayerSnapshot.resolveLocation(destination, plugin.getServer());
            if (destination == null || !teleport(player, destination)) {
                return false;
            }
            request.snapshot().restore(player);
            player.saveData();
            sidebar.remove(player, request.snapshot().scoreboard());
            if (!restoreRepository.remove(uuid)) {
                return false;
            }
            pendingRestores.remove(uuid);
            cleanupStaleInstances();
            return true;
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("恢复动态匹配玩家 " + uuid + " 失败: " + exception.getMessage());
            return false;
        }
    }

    private boolean restoreSnapshot(Player player, PlayerSnapshot snapshot, Location destination) {
        if (player == null || !player.isOnline() || player.isDead() || snapshot == null) {
            return false;
        }
        try {
            Location target = destination == null ? snapshot.location() : destination;
            target = PlayerSnapshot.resolveLocation(target, plugin.getServer());
            if (target == null || !teleport(player, target)) {
                return false;
            }
            snapshot.restore(player);
            player.saveData();
            if (!restoreRepository.remove(snapshot.uuid())) return false;
            try {
                Scoreboard board = snapshot.scoreboard();
                sidebar.remove(player, board);
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("清理动态匹配侧边栏 " + player.getName() + " 失败: " + exception.getMessage());
            }
            return true;
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("恢复动态匹配玩家 " + player.getName() + " 失败: " + exception.getMessage());
            return false;
        }
    }

    private boolean isReady() {
        if (!config.isReady(plugin.getServer()) || !worlds.isManagedWorld(config.waitTemplateWorld())) {
            return false;
        }
        return config.maps().stream().anyMatch(map -> map.enabled() && mapError(map) == null);
    }

    private void broadcast(Set<UUID> players, String key, Map<String, ?> values) {
        for (UUID uuid : players) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                messages.send(player, key, values);
            }
        }
    }

    public boolean internalTeleport(UUID uuid) {
        return internal.contains(uuid);
    }

    public void rescueWaiting(Player player) {
        Location location = respawnLocation(player);
        if (location != null) teleport(player, location);
    }

    private boolean teleport(Player player, Location location) {
        if (player == null || !player.isOnline() || location == null || location.getWorld() == null) {
            return false;
        }
        if (!internal.add(player.getUniqueId())) return false;
        try {
            if (player.getGameMode() == GameMode.SPECTATOR && player.getSpectatorTarget() != null) {
                player.setSpectatorTarget(null);
            }
            player.setFallDistance(0);
            return player.teleport(location) && player.getWorld().equals(location.getWorld())
                    && player.getLocation().distanceSquared(location) < 0.01;
        } catch (RuntimeException exception) {
            return false;
        } finally {
            internal.remove(player.getUniqueId());
        }
    }

    static void resetWaitingRoomAfterTransitionCancellation(
            WaitingRoom room, boolean requeue, int countdownSeconds, int playerCount, int minimumPlayers) {
        if (requeue && playerCount >= minimumPlayers && countdownSeconds <= 0) {
            room.state(WaitingRoom.State.COUNTDOWN);
            room.countdownRemaining(1);
            return;
        }
        room.state(WaitingRoom.State.WAITING);
        room.countdownRemaining(0);
    }

    static Set<String> activeInstanceWorlds(
            Map<String, WaitingRoom> rooms,
            Map<String, Transition> transitions,
            Map<String, ?> games
    ) {
        Set<String> activeWorlds = new HashSet<>(rooms.keySet());
        activeWorlds.addAll(transitions.keySet());
        activeWorlds.addAll(games.keySet());
        transitions.values().stream().map(t -> t.source.worldName()).forEach(activeWorlds::add);
        return activeWorlds;
    }

    private static boolean isInstanceWorldName(String worldName) {
        return worldName != null
                && (worldName.startsWith(WAIT_PREFIX) || worldName.startsWith(GAME_PREFIX));
    }

    /** Respawn destination for players still in a cloned waiting/second-wait instance. */
    public Location respawnLocation(Player player) {
        if (player == null) {
            return null;
        }
        WaitingRoom room = roomFor(player.getUniqueId());
        if (room != null) {
            return waitingLocation(room);
        }
        Transition transition = transitionFor(player.getUniqueId());
        return transition == null ? null : transition.map.lobby(worlds.loadedWorld(transition.gameWorld));
    }

    private Location waitingLocation(WaitingRoom room) {
        return config.waitLobby(worlds.loadedWorld(room.worldName()));
    }

    private void keepInInstance(Player player, String worldName, Location fallback) {
        ensureAdventure(player);
        if (fallback != null && (player.getWorld() == null || !worldName.equals(player.getWorld().getName()))) {
            teleport(player, fallback);
        }
    }

    private static void ensureAdventure(Player player) {
        if (player != null && player.getGameMode() != GameMode.ADVENTURE) {
            player.setGameMode(GameMode.ADVENTURE);
        }
    }

    private void updateTransitionSidebar(Transition transition) {
        for (UUID uuid : transition.players.keySet()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                sidebar.show(player, "sidebar.title", "sidebar.second-wait", secondWaitValues(transition));
            }
        }
    }

    private Map<String, ?> secondWaitValues(Transition transition) {
        return Map.of(
                "arena", RANDOM_MATCH,
                "players", transition.players.size(),
                "maximum", settings.rules().maximumPlayers(),
                "seconds", transition.remainingSeconds,
                "state", "SECOND_WAIT"
        );
    }

    private ArenaController gameFor(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        for (ArenaController game : games.values()) {
            if (game.containsPlayer(uuid)) {
                return game;
            }
        }
        return null;
    }

    private WaitingRoom roomFor(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        for (WaitingRoom room : rooms.values()) {
            if (room.state() != WaitingRoom.State.LOCKED && room.contains(uuid)) {
                return room;
            }
        }
        return null;
    }

    private Transition transitionFor(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        for (Transition transition : transitions.values()) {
            if (transition.players.containsKey(uuid)) {
                return transition;
            }
        }
        return null;
    }

    private static long parseId(String worldName) {
        Matcher matcher = INSTANCE_ID.matcher(worldName);
        if (!matcher.find()) {
            return 0L;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            return 0L;
        }
    }

    private static String safe(String value) {
        return value == null ? "map" : value.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    static MatchMapDefinition configuredMap(
            MatchmakingConfig config, ManagedWorldResolver resolver, String templateWorldReference) {
        if (config == null || resolver == null) {
            return null;
        }
        String canonicalTemplateWorld = resolver.resolveManagedWorldName(templateWorldReference);
        return canonicalTemplateWorld == null ? null : config.mapByTemplateWorld(canonicalTemplateWorld);
    }

    private MatchMapDefinition configuredMap(String templateWorldReference) {
        return configuredMap(config, worlds, templateWorldReference);
    }

    private void normalizeConfiguredWorldReferences() {
        boolean changed = false;
        String waitTemplate = worlds.resolveManagedWorldName(config.waitTemplateWorld());
        if (waitTemplate != null && !waitTemplate.equals(config.waitTemplateWorld())) {
            config.setWaitTemplateWorld(waitTemplate);
            changed = true;
        }
        String waitLobbyWorld = worlds.resolveManagedWorldName(config.waitLobbyWorld());
        if (waitLobbyWorld != null && !waitLobbyWorld.equals(config.waitLobbyWorld())) {
            config.setWaitLobbyData(waitLobbyWorld, config.waitLobby());
            changed = true;
        }
        for (MatchMapDefinition map : config.maps()) {
            String templateWorld = worlds.resolveManagedWorldName(map.templateWorld());
            if (templateWorld != null && !templateWorld.equals(map.templateWorld())) {
                map.setTemplateWorld(templateWorld);
                changed = true;
            }
        }
        if (changed) {
            repository.save(config);
        }
    }

    static final class Transition {
        private final MatchmakingConfig config;
        private final MatchMapDefinition map;
        private final WaitingRoom source;
        private final String gameWorld;
        private final LinkedHashMap<UUID, PlayerSnapshot> players;
        private int remainingSeconds;
        private boolean preparing;

        Transition(
                MatchmakingConfig config,
                MatchMapDefinition map,
                WaitingRoom source,
                String gameWorld,
                LinkedHashMap<UUID, PlayerSnapshot> players,
                int initialSeconds
        ) {
            this.config = config;
            this.map = map;
            this.source = source;
            this.gameWorld = gameWorld;
            this.players = players;
            this.remainingSeconds = Math.max(0, initialSeconds);
        }
    }
}
