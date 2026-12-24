package com.hotpotato.player;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingRestoreRepositoryTest {
    private static final Logger LOGGER = Logger.getLogger(PendingRestoreRepositoryTest.class.getName());

    @TempDir
    Path temporaryDirectory;

    @Test
    void checkpointFollowsTheRosterAcrossRestartAndRollback() throws Exception {
        UUID id = UUID.randomUUID();
        var roster = Map.of(id, snapshot(id));
        var store = repository();
        store.load(noWorldServer());
        assertTrue(store.checkpoint("hpl_wait_1", roster, null));
        assertTrue(store.checkpoint("hpl_game_map_2", roster, new Location(null, 8, 64, 9)));
        var restart = repository();
        restart.load(noWorldServer());
        assertTrue(restart.forArena("hpl_wait_1").isEmpty());
        assertEquals(8, restart.forArenaPrefix("hpl_game_").get(id).destination().getX());
        assertTrue(restart.checkpoint("hpl_wait_1", roster, null));
        var rollback = repository();
        rollback.load(noWorldServer());
        assertTrue(rollback.hasArena("hpl_wait_1"));
        assertTrue(rollback.forArenaPrefix("hpl_game_").isEmpty());
    }

    @Test
    void brokenFilePreventsAdmissionAndCleanup() throws Exception {
        Files.writeString(temporaryDirectory.resolve("pending-restores.yml"), "bad: [");
        var store = repository();
        store.load(noWorldServer());
        UUID id = UUID.randomUUID();
        org.junit.jupiter.api.Assertions.assertFalse(store.checkpoint("hpl_wait_1", Map.of(id, snapshot(id)), null));
        org.junit.jupiter.api.Assertions.assertFalse(store.safeToClean());
        assertTrue(store.forArenaPrefix("hpl_").isEmpty());
    }

    @Test
    void writesLoadsFiltersByArenaAndDeletesRestoreRecord() throws Exception {
        UUID uuid = UUID.randomUUID();
        RestoreRequest request = new RestoreRequest(
                snapshot(uuid),
                new Location(null, 10.5, 64.0, -3.25, 90.0f, 12.0f)
        );

        PendingRestoreRepository writer = repository();
        writer.load(noWorldServer());
        assertTrue(writer.put("arena-one", request));
        assertTrue(Files.exists(temporaryDirectory.resolve("pending-restores.yml")));

        PendingRestoreRepository reader = repository();
        reader.load(noWorldServer());
        Map<UUID, RestoreRequest> matching = reader.forArena("ARENA-ONE");
        assertEquals(1, matching.size());
        assertTrue(matching.containsKey(uuid));
        assertNull(matching.get(uuid).snapshot().firstHotbarItem());
        assertEquals(10.5, matching.get(uuid).destination().getX());
        assertTrue(reader.forArena("arena-two").isEmpty());

        assertTrue(reader.remove(uuid));
        PendingRestoreRepository afterDelete = repository();
        afterDelete.load(noWorldServer());
        assertTrue(afterDelete.forArena("arena-one").isEmpty());
    }

    @Test
    void pendingRestoreRoundTripsInfiniteEffectsAndNegativeFireTicks() throws Exception {
        UUID uuid = UUID.randomUUID();
        PlayerSnapshot snapshot = snapshot(
                uuid,
                new Location(null, 1, 64, 2),
                List.of(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION, 1)),
                null,
                -160
        );

        PendingRestoreRepository writer = repository();
        writer.load(noWorldServer());
        assertTrue(writer.put("arena-one", new RestoreRequest(snapshot, null)));

        PendingRestoreRepository reader = repository();
        reader.load(noWorldServer());
        assertEquals(1, reader.forArena("arena-one").size());
        assertTrue(reader.save());

        YamlConfiguration saved = new YamlConfiguration();
        saved.load(temporaryDirectory.resolve("pending-restores.yml").toFile());
        String base = "restores." + uuid + ".snapshot.";
        assertEquals(-1, ((Number) saved.getMapList(base + "potion-effects").get(0).get("duration")).intValue());
        assertEquals(-160, saved.getInt(base + "fire-ticks"));

        ConfigurationSection snapshotSection = saved.getConfigurationSection(base.substring(0, base.length() - 1));
        Map<String, Object> serializedEffect = new LinkedHashMap<>();
        saved.getMapList(base + "potion-effects").get(0).forEach(
                (key, value) -> serializedEffect.put(String.valueOf(key), value)
        );
        serializedEffect.put("duration", -2);
        snapshotSection.set("potion-effects", List.of(serializedEffect));
        assertThrows(IllegalArgumentException.class, () -> PlayerSnapshot.readFrom(uuid, snapshotSection, noWorldServer()));
        serializedEffect.put("duration", -1);
        snapshotSection.set("potion-effects", List.of(serializedEffect));
        snapshotSection.set("fire-ticks", -160);
        assertEquals(uuid, PlayerSnapshot.readFrom(uuid, snapshotSection, noWorldServer()).uuid());
    }

    @Test
    void unresolvedLocationKeepsWorldIdentityThroughSnapshotAndResolvesWhenLoaded() throws Exception {
        UUID worldUuid = UUID.randomUUID();
        YamlConfiguration source = new YamlConfiguration();
        ConfigurationSection section = source.createSection("location");
        section.set("world", "late-world");
        section.set("world-uuid", worldUuid.toString());
        section.set("x", 4.5);
        section.set("y", 70.0);
        section.set("z", -8.25);
        section.set("yaw", 30.0);
        section.set("pitch", 10.0);

        Location unresolved = PlayerSnapshot.readLocation(section, noWorldServer());
        assertNull(unresolved.getWorld());
        Location cloned = unresolved.clone();
        YamlConfiguration rewritten = new YamlConfiguration();
        PlayerSnapshot.writeLocation(rewritten.createSection("location"), cloned);
        assertEquals("late-world", rewritten.getString("location.world"));
        assertEquals(worldUuid.toString(), rewritten.getString("location.world-uuid"));

        UUID playerUuid = UUID.randomUUID();
        PlayerSnapshot snapshot = snapshot(playerUuid, unresolved, List.of(), null, 0);
        YamlConfiguration serializedSnapshot = new YamlConfiguration();
        snapshot.writeTo(serializedSnapshot.createSection("snapshot"));
        PlayerSnapshot loadedSnapshot = PlayerSnapshot.readFrom(
                playerUuid, serializedSnapshot.getConfigurationSection("snapshot"), noWorldServer()
        );
        YamlConfiguration rewrittenSnapshot = new YamlConfiguration();
        loadedSnapshot.writeTo(rewrittenSnapshot.createSection("snapshot"));
        assertEquals("late-world", rewrittenSnapshot.getString("snapshot.location.world"));
        assertEquals(worldUuid.toString(), rewrittenSnapshot.getString("snapshot.location.world-uuid"));

        World loadedWorld = world("late-world", worldUuid);
        Location resolved = PlayerSnapshot.resolveLocation(cloned, serverWithWorld(loadedWorld));
        assertNotSame(cloned, resolved);
        assertSame(loadedWorld, resolved.getWorld());
        assertEquals(4.5, resolved.getX());
        assertEquals(30.0f, resolved.getYaw());
        assertNull(PlayerSnapshot.resolveLocation(cloned, noWorldServer()));
    }

    @Test
    void unresolvedRespawnWorldFailsBeforeChangingPlayerState() throws Exception {
        YamlConfiguration source = new YamlConfiguration();
        ConfigurationSection locationSection = source.createSection("respawn");
        locationSection.set("world", "not-loaded-yet");
        locationSection.set("world-uuid", UUID.randomUUID().toString());
        locationSection.set("x", 0);
        locationSection.set("y", 64);
        locationSection.set("z", 0);
        locationSection.set("yaw", 0);
        locationSection.set("pitch", 0);
        Location respawn = PlayerSnapshot.readLocation(locationSection, noWorldServer());
        PlayerSnapshot snapshot = snapshot(UUID.randomUUID(), new Location(null, 0, 64, 0), List.of(), respawn, 0);
        List<String> mutations = new ArrayList<>();
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getServer")) {
                        return noWorldServer();
                    }
                    if (method.getName().startsWith("set") || method.getName().startsWith("add")
                            || method.getName().startsWith("remove")) {
                        mutations.add(method.getName());
                    }
                    return defaultValue(method.getReturnType());
                }
        );

        assertThrows(IllegalStateException.class, () -> snapshot.restore(player));
        assertTrue(mutations.isEmpty());
    }

    private static Server serverWithWorld(World world) {
        return (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getWorld") && args != null && args.length == 1) {
                        if (args[0] instanceof UUID uuid && world.getUID().equals(uuid)) {
                            return world;
                        }
                        if (args[0] instanceof String name && world.getName().equals(name)) {
                            return world;
                        }
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static World world(String name, UUID uuid) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> uuid;
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0f;
        if (type == double.class) return 0.0d;
        if (type == char.class) return '\0';
        return null;
    }

    private PendingRestoreRepository repository() {
        return new PendingRestoreRepository(temporaryDirectory.toFile(), LOGGER);
    }

    private static Server noWorldServer() {
        return (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getWorld")) {
                        return null;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == byte.class
                            || method.getReturnType() == short.class
                            || method.getReturnType() == int.class
                            || method.getReturnType() == long.class
                            || method.getReturnType() == float.class
                            || method.getReturnType() == double.class) {
                        return 0;
                    }
                    if (method.getReturnType() == char.class) {
                        return '\0';
                    }
                    return null;
                }
        );
    }

    private static PlayerSnapshot snapshot(UUID uuid) throws Exception {
        return snapshot(uuid, new Location(null, 1.0, 65.0, 2.0, 30.0f, 5.0f), List.of(), null, 0);
    }

    private static PlayerSnapshot snapshot(
            UUID uuid, Location location, List<PotionEffect> effects, Location respawn, int fireTicks
    ) throws Exception {
        Constructor<PlayerSnapshot> constructor = PlayerSnapshot.class.getDeclaredConstructor(
                UUID.class,
                Location.class,
                ItemStack[].class,
                ItemStack[].class,
                ItemStack.class,
                GameMode.class,
                List.class,
                double.class,
                int.class,
                float.class,
                int.class,
                float.class,
                int.class,
                boolean.class,
                boolean.class,
                int.class,
                Location.class,
                int.class,
                int.class,
                org.bukkit.scoreboard.Scoreboard.class
        );
        constructor.setAccessible(true);
        Object[] arguments = {
                uuid,
                location,
                new ItemStack[0],
                new ItemStack[0],
                null,
                GameMode.SURVIVAL,
                effects,
                18.5,
                20,
                5.0f,
                7,
                0.25f,
                42,
                false,
                false,
                0,
                respawn,
                fireTicks,
                0,
                null
        };
        return constructor.newInstance(arguments);
    }
}
