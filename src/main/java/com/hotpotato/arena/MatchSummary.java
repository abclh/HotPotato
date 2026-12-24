package com.hotpotato.arena;

import com.hotpotato.game.MatchEvent;
import com.hotpotato.game.MatchEvent.EndReason;
import com.hotpotato.game.MatchEvent.Result;
import com.hotpotato.game.MatchEvent.Settled;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Independent of live spectators: leaving the server cannot erase an elimination. */
final class MatchSummary {
    private final Map<UUID, Result> eliminated = new HashMap<>();
    private Set<UUID> roster = Set.of();
    private UUID id;

    Settled accept(MatchEvent event, long seconds, boolean abandoned) {
        if (event instanceof MatchEvent.MatchStarted started) {
            roster = started.players();
            eliminated.clear();
            id = UUID.randomUUID();
        }
        if (id == null) return null;
        if (event instanceof MatchEvent.PlayerEliminated out) {
            eliminated.putIfAbsent(out.player(), new Result(seconds, out.reason(), false));
        }
        EndReason reason;
        UUID winner = null;
        if (event instanceof MatchEvent.WinnerDeclared win) {
            reason = abandoned ? EndReason.ABANDONED : EndReason.WON;
            if (!abandoned) winner = win.winner();
        } else if (event instanceof MatchEvent.NoWinner) {
            reason = EndReason.NO_WINNER;
        } else if (event instanceof MatchEvent.MatchStopped) {
            reason = EndReason.STOPPED;
        } else {
            return null;
        }

        Map<UUID, Result> results = new HashMap<>();
        for (UUID player : roster) {
            results.put(player, eliminated.getOrDefault(player, new Result(seconds, null, player.equals(winner))));
        }
        Settled summary = new Settled(id, reason, winner, seconds, results);
        id = null;
        roster = Set.of();
        eliminated.clear();
        return summary;
    }
}
