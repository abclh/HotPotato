package com.hotpotato.arena;

import com.hotpotato.api.HotPotatoApi;
import com.hotpotato.api.HotPotatoEvent;
import com.hotpotato.game.*;
import org.bukkit.event.Cancellable;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MatchSummaryTest {
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID(), third = UUID.randomUUID();
    private final MatchSummary summary = new MatchSummary();

    @Test
    void detachedSpectatorKeepsActualTimeAndSummaryIsReadOnly() {
        var game = new HotPotatoMatch(new MatchRules(3, 8, 3, 5), new SplittableRandom(1));
        for (UUID id : List.of(first, second, third)) game.joinLocked(id);
        game.forceStart().events().forEach(e -> summary.accept(e, 0, false));
        UUID out = game.holder();
        for (int i = 0; i < 5; i++) {
            for (var e : game.tick()) summary.accept(e, game.playedSeconds(), game.abandoned());
        }
        assertTrue(game.detachEliminatedParticipant(out));
        game.tick();
        var end = game.eliminate(game.holder(), EliminationReason.BOUNDARY);
        var result = end.events().stream().map(e -> summary.accept(e, game.playedSeconds(), game.abandoned()))
                .filter(Objects::nonNull).findFirst().orElseThrow();
        assertEquals(3, result.players().size());
        assertEquals(new MatchEvent.Result(5, EliminationReason.TIMEOUT, false), result.players().get(out));
        assertEquals(6, result.seconds());
        assertTrue(result.players().get(result.winner()).won());
        assertThrows(UnsupportedOperationException.class, result.players()::clear);
        assertNull(summary.accept(new MatchEvent.MatchStopped(Set.of()), 6, false));
    }

    @Test
    void abandonedAndStoppedAreDistinctAndDoNotAwardVictory() {
        var start = new MatchEvent.MatchStarted(Set.of(first, second), first, 10);
        summary.accept(start, 0, false);
        summary.accept(new MatchEvent.PlayerEliminated(first, EliminationReason.DISCONNECT), 2, true);
        var quit = summary.accept(new MatchEvent.WinnerDeclared(second), 2, true);
        assertNull(quit.winner());
        assertEquals(MatchEvent.EndReason.ABANDONED, quit.reason());
        assertFalse(quit.players().get(second).won());
        summary.accept(start, 0, false);
        var stopped = summary.accept(new MatchEvent.MatchStopped(start.players()), 9, false);
        assertEquals(MatchEvent.EndReason.STOPPED, stopped.reason());
        assertEquals(9, stopped.players().get(first).survivedSeconds());
        assertNull(stopped.players().get(first).elimination());
        assertNotEquals(quit.matchId(), stopped.matchId());
    }

    @Test
    void eventCannotBeCancelledAndRoomIsASnapshot() {
        var ids = new HashSet<>(Set.of(first));
        var room = new HotPotatoApi.Room("a", HotPotatoApi.Phase.RUNNING, ids, first, 5);
        ids.clear();
        assertEquals(Set.of(first), room.players());
        assertThrows(UnsupportedOperationException.class, room.players()::clear);
        var event = new HotPotatoEvent(room.world(), new MatchEvent.PotatoTransferred(first, second));
        assertFalse(Cancellable.class.isInstance(event));
        assertSame(HotPotatoEvent.getHandlerList(), event.getHandlers());
    }
}
