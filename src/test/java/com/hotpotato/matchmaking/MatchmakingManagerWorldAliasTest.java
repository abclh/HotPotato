package com.hotpotato.matchmaking;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MatchmakingManagerWorldAliasTest {
    @Test
    void storesCanonicalNamesForAliasesAndTheCurrentManagedWorld() {
        ManagedWorldResolver resolver = Map.of(
                "wait", "hpl_template_wait",
                "nuke", "world_HotPotato/NukeTownBO1",
                "current-world", "world_HotPotato/CurrentMap"
        )::get;
        MatchmakingConfig config = new MatchmakingConfig();

        assertTrue(MatchmakingManager.configureWaitTemplate(config, resolver, "wait"));
        assertEquals("hpl_template_wait", config.waitTemplateWorld());

        assertTrue(MatchmakingManager.configureMap(config, resolver, "nuke"));
        assertEquals("world_HotPotato/NukeTownBO1",
                config.mapByTemplateWorld("world_HotPotato/NukeTownBO1").templateWorld());

        assertTrue(MatchmakingManager.configureCanonicalWaitTemplate(config, "world_HotPotato/CurrentMap"));
        assertEquals("world_HotPotato/CurrentMap", config.waitTemplateWorld());
        assertTrue(MatchmakingManager.configureMap(config, resolver, "current-world"));
        MatchMapDefinition currentMap = config.mapByTemplateWorld("world_HotPotato/CurrentMap");
        assertEquals("world_HotPotato/CurrentMap", currentMap.templateWorld());
        assertFalse(currentMap.storageKey().contains("/"));
        assertFalse(MatchmakingManager.configureMap(config, resolver, "not-managed"));
    }

    @Test
    void resolvesWorldAliasesIndependentlyOfStorageKey() {
        ManagedWorldResolver resolver = Map.of(
                "nuke", "world_HotPotato/NukeTownBO1"
        )::get;
        MatchmakingConfig config = new MatchmakingConfig();
        MatchMapDefinition storedMap = new MatchMapDefinition("map_42", "world_HotPotato/NukeTownBO1");
        assertTrue(config.addMap(storedMap));

        assertSame(storedMap, MatchmakingManager.configuredMap(config, resolver, "nuke"));
    }

    @Test
    void tabCandidatesAreCaseInsensitiveDistinctAndSorted() {
        assertEquals(List.of("Alpha", "beta", "Zeta"),
                WorldAccess.uniqueSortedReferences(List.of("Zeta", "beta", "Alpha", "alpha", "beta")));
    }


    @Test
    void zeroSecondRollbackDefersRetryToTheNextTickAndStopDoesNotRequeue() {
        WaitingRoom room = new WaitingRoom(7, "hpl_wait_7");
        room.state(WaitingRoom.State.LOCKED);

        MatchmakingManager.resetWaitingRoomAfterTransitionCancellation(room, true, 0, 2, 2);

        assertEquals(WaitingRoom.State.COUNTDOWN, room.state());
        assertEquals(1, room.countdownRemaining());

        MatchmakingManager.resetWaitingRoomAfterTransitionCancellation(room, false, 0, 2, 2);

        assertEquals(WaitingRoom.State.WAITING, room.state());
        assertEquals(0, room.countdownRemaining());
    }

    @Test
    void activeWorldCollectionIncludesTransitionSourceAndAllManagedInstances() {
        Map<String, WaitingRoom> rooms = new LinkedHashMap<>();
        WaitingRoom activeRoom = new WaitingRoom(6, "hpl_wait_6");
        rooms.put(activeRoom.worldName(), activeRoom);
        WaitingRoom source = new WaitingRoom(7, "hpl_wait_7");

        MatchmakingConfig config = new MatchmakingConfig();
        MatchMapDefinition map = new MatchMapDefinition("nuke", "world_HotPotato/NukeTownBO1");
        MatchmakingManager.Transition transition = new MatchmakingManager.Transition(
                config, map, source, "hpl_game_nuke_8", new LinkedHashMap<>(), 0);
        Map<String, MatchmakingManager.Transition> transitions = Map.of("hpl_game_nuke_8", transition);
        Map<String, Object> games = Map.of("hpl_game_nuke_9", new Object());

        Set<String> activeWorlds = MatchmakingManager.activeInstanceWorlds(rooms, transitions, games);

        assertEquals(Set.of("hpl_wait_6", "hpl_wait_7", "hpl_game_nuke_8", "hpl_game_nuke_9"), activeWorlds);
    }

}
