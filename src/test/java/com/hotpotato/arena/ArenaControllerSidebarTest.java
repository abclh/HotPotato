package com.hotpotato.arena;

import com.hotpotato.game.ArenaState;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ArenaControllerSidebarTest {
    @Test
    void waitingSidebarUsesMaximumCapacityPlaceholder() {
        Map<String, ?> values = ArenaController.waitingSidebarValues(
                "arena", 3, 8, 4, "倒计时中");

        assertEquals(3, values.get("players"));
        assertEquals(8, values.get("maximum"));
        assertFalse(values.containsKey("minimum"));
    }

    @Test
    void playerFacingNameUsesAliasAndFallsBackToTheRealMapName() {
        assertEquals("NukeTown",
                ArenaController.playerDisplayName("NukeTown", "hpl_game_world_NukeTown_1"));
        assertEquals("world_HotPotato/NukeTownBO1",
                ArenaController.playerDisplayName("", "world_HotPotato/NukeTownBO1"));
    }

    @Test
    void externalTeleportLockIncludesSettlement() {
        assertTrue(ArenaController.externalTeleportLocked(ArenaState.RUNNING));
        assertTrue(ArenaController.externalTeleportLocked(ArenaState.ENDING));
        assertFalse(ArenaController.externalTeleportLocked(ArenaState.WAITING));
    }

    @Test
    void unavailableExplicitRestoreDestinationDoesNotFallBackToSnapshotLocation() {
        UUID worldId = UUID.randomUUID();
        World loadedWorld = (World) Proxy.newProxyInstance(World.class.getClassLoader(),
                new Class<?>[]{World.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> worldId;
                    case "getName" -> "loaded-world";
                    default -> null;
                });
        Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(),
                new Class<?>[]{Server.class}, (proxy, method, args) -> null);
        Location snapshotLocation = new Location(loadedWorld, 1, 64, 2);
        Location explicitUnavailable = new Location(null, 10, 70, 20);

        assertNull(ArenaController.resolveRestoreDestination(
                explicitUnavailable, snapshotLocation, server));
        assertSame(loadedWorld, ArenaController.resolveRestoreDestination(
                null, snapshotLocation, server).getWorld());
    }

    @Test
    void runningAlivePlayersPassTransferStateGate() {
        assertTrue(ArenaController.transferStateAllows(ArenaState.RUNNING, true, true));
    }
}
