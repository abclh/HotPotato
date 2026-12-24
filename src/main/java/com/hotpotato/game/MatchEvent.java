package com.hotpotato.game;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 纯状态机向 Bukkit 控制层发出的事件。该类型不依赖 Paper API，便于单元测试。
 */
public sealed interface MatchEvent permits
        MatchEvent.CountdownStarted,
        MatchEvent.CountdownCancelled,
        MatchEvent.CountdownTick,
        MatchEvent.MatchStarted,
        MatchEvent.PotatoTransferred,
        MatchEvent.PlayerEliminated,
        MatchEvent.HolderChanged,
        MatchEvent.WinnerDeclared,
        MatchEvent.NoWinner,
        MatchEvent.MatchStopped,
        MatchEvent.Settled {

    enum EndReason { WON, NO_WINNER, ABANDONED, STOPPED }

    /** Null elimination means the player was still alive when play ended. */
    record Result(long survivedSeconds, EliminationReason elimination, boolean won) {}

    record Settled(UUID matchId, EndReason reason, UUID winner, long seconds,
                   Map<UUID, Result> players) implements MatchEvent {
        public Settled { players = Map.copyOf(players); }
    }

    record CountdownStarted(int seconds) implements MatchEvent {
    }

    record CountdownCancelled() implements MatchEvent {
    }

    record CountdownTick(int seconds) implements MatchEvent {
    }

    record MatchStarted(Set<UUID> players, UUID holder, int roundSeconds) implements MatchEvent {
        public MatchStarted {
            players = Set.copyOf(players);
        }
    }

    record PotatoTransferred(UUID from, UUID to) implements MatchEvent {
    }

    record PlayerEliminated(UUID player, EliminationReason reason) implements MatchEvent {
    }

    record HolderChanged(UUID holder, int roundSeconds) implements MatchEvent {
    }

    record WinnerDeclared(UUID winner) implements MatchEvent {
    }

    record NoWinner() implements MatchEvent {
    }

    record MatchStopped(Set<UUID> players) implements MatchEvent {
        public MatchStopped {
            players = Set.copyOf(players);
        }
    }
}
