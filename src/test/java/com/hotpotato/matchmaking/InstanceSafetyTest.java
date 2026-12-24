package com.hotpotato.matchmaking;

import com.hotpotato.data.LocationData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

class InstanceSafetyTest {
    @Test
    void prefixAndReusedNamesNeverGrantOwnership(@TempDir Path folder) {
        var log = Logger.getAnonymousLogger();
        var registry = new InstanceRegistry(folder.toFile(), log);
        var id = UUID.randomUUID();
        String name = "hpl_game_castle_42";
        assertFalse(registry.owns(name, id));
        assertTrue(registry.register(name, id, "castle"));
        var restart = new InstanceRegistry(folder.toFile(), log);
        assertTrue(restart.owns(name, id));
        assertFalse(restart.owns(name, UUID.randomUUID()));
        assertFalse(restart.owns("hpl_game_castle_backup", id));
        restart.forget(name);
        assertFalse(new InstanceRegistry(folder.toFile(), log).owns(name, id));
    }

    @Test
    void horizontalBoundsAllowJumpingButRejectOutsideSpawn() {
        var map = new MatchMapDefinition("map", "map");
        map.setPos1Data(new LocationData(10, 64, 10, 0, 0));
        map.setPos2Data(new LocationData(0, 64, 0, 0, 0));
        map.setLobbyData(map.pos1());
        map.setSpawnData(new LocationData(5, 65, 5, 0, 0));
        assertNull(map.geometryError(false));
        assertNotNull(map.geometryError(true));
        map.setPos1Data(new LocationData(10, 70, 10, 0, 0));
        assertNull(map.geometryError(true));
        map.setSpawnData(new LocationData(11, 65, 5, 0, 0));
        assertNotNull(map.geometryError(false));
        map.setPos1Data(map.pos2());
        assertNotNull(map.geometryError(false));
    }

    @Test
    void retriesAreBoundedEvenWhenFullAndCanReset() {
        var room = new WaitingRoom(1, "hpl_wait_1");
        assertFalse(room.failed("one", 3));
        assertTrue(room.tried("one"));
        assertFalse(room.tried("two"));
        assertFalse(room.failed("two", 3));
        assertTrue(room.failed("two", 3));
        room.resetFailures();
        assertFalse(room.tried("one"));
        assertFalse(room.failed("two", 3));
    }
}
