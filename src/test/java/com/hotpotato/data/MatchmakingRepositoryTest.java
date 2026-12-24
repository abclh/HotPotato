package com.hotpotato.data;

import com.hotpotato.matchmaking.MatchMapDefinition;
import com.hotpotato.matchmaking.MatchmakingConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MatchmakingRepositoryTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void defaultsToFiveSecondsAndRoundTripsMatchmakingSettings() throws Exception {
        MatchmakingConfig config = new MatchmakingConfig();
        assertEquals(5, config.secondWaitSeconds());
        config.setWaitTemplateWorld("wait-template");
        config.setWaitLobbyData("wait-template", location(1));
        config.setReturnPointData("main-lobby", location(2));
        MatchMapDefinition map = readyMap("nuke", "nuke-template");
        config.addMap(map);

        MatchmakingRepository repository = repository();
        assertTrue(repository.save(config));

        MatchmakingConfig loaded = repository.load();
        assertEquals("wait-template", loaded.waitTemplateWorld());
        assertEquals("wait-template", loaded.waitLobbyWorld());
        assertEquals("main-lobby", loaded.returnWorld());
        assertEquals(5, loaded.secondWaitSeconds());
        assertNotNull(loaded.map("nuke"));
        assertEquals("nuke-template", loaded.map("nuke").templateWorld());
        assertTrue(Files.exists(temporaryDirectory.resolve("matchmaking.yml")));
        assertTrue(Files.readString(temporaryDirectory.resolve("matchmaking.yml")).contains("maps:"));
    }

    @Test
    void missingFileCreatesDefaultMatchmakingSettings() throws Exception {
        MatchmakingConfig config = repository().load();
        assertNull(config.waitTemplateWorld());
        assertTrue(config.maps().isEmpty());
        assertEquals(5, config.secondWaitSeconds());
        assertTrue(Files.readString(temporaryDirectory.resolve("matchmaking.yml")).contains("version: 1"));
    }

    @Test
    void unrelatedFilesCannotSeedMatchmakingSettings() throws Exception {
        Path other = temporaryDirectory.resolve("pools.yml");
        String yaml = "pools:\n  single:\n    wait-template-world: unrelated\n";
        Files.writeString(other, yaml);
        assertNull(repository().load().waitTemplateWorld());
        assertEquals(yaml, Files.readString(other));
    }

    @Test
    void unsafeMapKeysRemainStableAfterReload() {
        MatchMapDefinition map = readyMap("map/一", "template");
        assertTrue(map.storageKey().matches("[a-zA-Z0-9_-]+"));
        MatchmakingConfig config = new MatchmakingConfig();
        assertTrue(config.addMap(map));
        assertTrue(repository().save(config));
        assertEquals(map.storageKey(), repository().load().mapByTemplateWorld("template").storageKey());
    }

    @Test
    void keepsLongCanonicalWorldStorageKeysStableAcrossRepeatedSaves() {
        String longTemplateWorld = "world_HotPotato/" + "nested_".repeat(30) + "NukeTown";
        MatchmakingConfig config = new MatchmakingConfig();
        assertTrue(config.addMapForTemplateWorld(longTemplateWorld));
        String expectedStorageKey = config.mapByTemplateWorld(longTemplateWorld).storageKey();

        MatchmakingRepository repository = repository();
        assertTrue(repository.save(config));
        MatchmakingConfig onceLoaded = repository.load();
        assertEquals(expectedStorageKey, onceLoaded.mapByTemplateWorld(longTemplateWorld).storageKey());

        assertTrue(repository.save(onceLoaded));
        MatchmakingConfig twiceLoaded = repository.load();
        assertEquals(expectedStorageKey, twiceLoaded.mapByTemplateWorld(longTemplateWorld).storageKey());
    }

    @Test
    void malformedLoadBlocksSavingUntilTheFileIsCorrected() throws Exception {
        MatchmakingRepository repository = repository();
        MatchmakingConfig original = new MatchmakingConfig();
        original.setWaitTemplateWorld("original-wait");
        assertTrue(repository.save(original));
        MatchmakingConfig lastLoaded = repository.load();
        Path file = temporaryDirectory.resolve("matchmaking.yml");
        String broken = "maps: [unterminated\n";
        Files.writeString(file, broken);

        assertThrows(IllegalStateException.class, repository::load);
        assertFalse(repository.save(lastLoaded));
        assertFalse(repository.save(new MatchmakingConfig()));
        assertEquals(broken, Files.readString(file));

        Files.writeString(file, "wait-template-world: corrected-wait\n");
        MatchmakingConfig corrected = repository.load();
        assertEquals("corrected-wait", corrected.waitTemplateWorld());
        assertTrue(repository.save(corrected));
    }

    @Test
    void malformedFirstLoadCannotBeOverwrittenOnShutdown() throws Exception {
        Path file = temporaryDirectory.resolve("matchmaking.yml");
        String broken = "maps: [unterminated\n";
        Files.writeString(file, broken);
        MatchmakingRepository repository = repository();
        assertThrows(IllegalStateException.class, repository::load);
        assertFalse(repository.save(new MatchmakingConfig()));
        assertEquals(broken, Files.readString(file));
    }

    @Test
    void malformedUnrelatedFileDoesNotBlockSetup() throws Exception {
        Path other = temporaryDirectory.resolve("pools.yml");
        String invalid = "pools: [unterminated\n";
        Files.writeString(other, invalid);
        assertTrue(repository().load().maps().isEmpty());
        assertTrue(Files.exists(temporaryDirectory.resolve("matchmaking.yml")));
        assertEquals(invalid, Files.readString(other));
    }

    private MatchmakingRepository repository() {
        return new MatchmakingRepository(temporaryDirectory.toFile(), null);
    }

    private static MatchMapDefinition readyMap(String name, String templateWorld) {
        MatchMapDefinition map = new MatchMapDefinition(name, templateWorld);
        map.setLobbyData(location(10));
        map.setSpawnData(location(20));
        map.setPos1Data(location(30));
        map.setPos2Data(location(40));
        return map;
    }

    private static LocationData location(double coordinate) {
        return new LocationData(coordinate, 64.0, coordinate + 1.0, 90.0f, 10.0f);
    }
}
