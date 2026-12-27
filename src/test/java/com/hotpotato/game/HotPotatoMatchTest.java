package com.hotpotato.game;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotPotatoMatchTest {
    private static final MatchRules RULES = new MatchRules(3, 8, 3, 5);
    private static final RandomGenerator FIRST_PLAYER = new FixedRandom(0);

    @Test
    void survivalClockIncludesTimeoutAndStopsAfterSettlement() {
        var match = new HotPotatoMatch(RULES, FIRST_PLAYER);
        for (int i = 0; i < 3; i++) match.join(UUID.randomUUID());
        for (int i = 0; i < 3; i++) match.tick();
        assertEquals(0, match.playedSeconds());
        for (int i = 0; i < 5; i++) match.tick();
        assertEquals(5, match.playedSeconds());
        assertTrue(match.hadNormalElimination());
        assertFalse(match.abandoned());
        match.eliminate(match.holder(), EliminationReason.DISCONNECT);
        match.tick();
        assertEquals(5, match.playedSeconds());
        assertTrue(match.abandoned());
        match.finish();
        for (int i = 0; i < 3; i++) match.joinLocked(UUID.randomUUID());
        match.forceStart();
        assertFalse(match.hadNormalElimination());
        assertFalse(match.abandoned());
        assertEquals(0, match.playedSeconds());
    }

    @Test
    void earlierQuitDoesNotInvalidateANormalFinish() {
        var match = new HotPotatoMatch(RULES, FIRST_PLAYER);
        for (int i = 0; i < 3; i++) match.joinLocked(UUID.randomUUID());
        match.forceStart();
        match.leave(match.holder());
        for (int i = 0; i < 5; i++) match.tick();
        assertTrue(match.hadNormalElimination());
        assertFalse(match.abandoned());
        assertEquals(ArenaState.ENDING, match.state());
    }

    @Test
    void insufficientPlayersCancelCountdown() {
        HotPotatoMatch match = new HotPotatoMatch(RULES, FIRST_PLAYER);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();

        assertTrue(match.join(first).success());
        assertEquals(ArenaState.WAITING, match.state());
        assertTrue(match.join(second).success());
        assertEquals(ArenaState.WAITING, match.state());
        assertTrue(match.join(third).success());
        assertEquals(ArenaState.COUNTDOWN, match.state());

        MatchOutcome leave = match.leave(second);
        assertTrue(leave.events().stream().anyMatch(MatchEvent.CountdownCancelled.class::isInstance));
        assertEquals(ArenaState.WAITING, match.state());
        assertEquals(Set.of(first, third), match.queue());
    }

    @Test
    void normalEliminationAndWinnerSettlement() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 4, 0, 5), FIRST_PLAYER);
        UUID holder = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        match.join(holder);
        MatchOutcome start = match.join(other);
        assertEquals(ArenaState.RUNNING, match.state());
        assertEquals(holder, match.holder());
        assertTrue(start.events().stream().anyMatch(MatchEvent.MatchStarted.class::isInstance));

        MatchOutcome elimination = match.eliminate(holder, EliminationReason.TIMEOUT);
        assertTrue(elimination.events().stream().anyMatch(event -> event instanceof MatchEvent.WinnerDeclared winner && winner.winner().equals(other)));
        assertEquals(ArenaState.ENDING, match.state());
        assertEquals(Set.of(other), match.alive());
    }

    @Test
    void transferRequiresTheAuthorizedPotato() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 2, 0, 5), FIRST_PLAYER);
        UUID holder = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        match.join(holder);
        match.join(other);

        MatchOutcome withoutPotato = match.transfer(holder, other, false);

        assertFalse(withoutPotato.success());
        assertEquals("missing-potato", withoutPotato.reason());
        assertEquals(holder, match.holder());

        MatchOutcome withPotato = match.transfer(holder, other, true);

        assertTrue(withPotato.success());
        assertEquals(other, match.holder());
    }

    @Test
    void holderLeavingReassignsAndResetsRound() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(3, 4, 0, 9), FIRST_PLAYER);
        UUID holder = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        match.join(holder);
        match.join(second);
        match.join(third);
        assertEquals(holder, match.holder());

        MatchOutcome leave = match.leave(holder);
        assertTrue(leave.events().stream().anyMatch(event -> event instanceof MatchEvent.HolderChanged changed && changed.roundSeconds() == 9));
        assertEquals(ArenaState.RUNNING, match.state());
        assertFalse(match.isAlive(holder));
        assertTrue(match.isAlive(second));
        assertTrue(match.isAlive(third));
        assertTrue(match.holder().equals(second) || match.holder().equals(third));
        assertEquals(9, match.roundRemaining());
    }

    @Test
    void detachingEliminatedParticipantDoesNotAlterWinnerFlow() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(3, 3, 0, 5), FIRST_PLAYER);
        UUID eliminated = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        match.join(eliminated);
        match.join(second);
        match.join(third);

        match.eliminate(eliminated, EliminationReason.TIMEOUT);
        UUID holderBeforeDetach = match.holder();
        Set<UUID> aliveBeforeDetach = match.alive();

        assertFalse(match.detachEliminatedParticipant(holderBeforeDetach));
        assertTrue(match.detachEliminatedParticipant(eliminated));
        assertFalse(match.participants().contains(eliminated));
        assertEquals(aliveBeforeDetach, match.alive());
        assertEquals(holderBeforeDetach, match.holder());

        MatchOutcome nextElimination = match.eliminate(holderBeforeDetach, EliminationReason.TIMEOUT);
        assertTrue(nextElimination.events().stream().anyMatch(event ->
                event instanceof MatchEvent.WinnerDeclared winner && winner.winner().equals(third)));
        assertEquals(Set.of(third), match.alive());
    }

    @Test
    void lastTwoPlayersEliminateAndSettleImmediately() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 2, 0, 5), FIRST_PLAYER);
        UUID holder = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        match.join(holder);
        match.join(other);

        List<MatchEvent> timeout = match.tick();
        for (int index = 0; index < 4; index++) {
            timeout = match.tick();
        }
        assertTrue(timeout.stream().anyMatch(event -> event instanceof MatchEvent.WinnerDeclared winner && winner.winner().equals(other)));
        assertEquals(ArenaState.ENDING, match.state());
    }

    @Test
    void runningGameRefusesArenaDeletion() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 2, 0, 5), FIRST_PLAYER);
        match.join(UUID.randomUUID());
        match.join(UUID.randomUUID());
        assertEquals(ArenaState.RUNNING, match.state());
        assertFalse(match.canDelete());
    }

    @Test
    void stoppingProducesCleanupPlanAndCanReturnToWaiting() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 4, 20, 5), FIRST_PLAYER);
        UUID queued = UUID.randomUUID();
        UUID queuedTwo = UUID.randomUUID();
        match.join(queued);
        match.join(queuedTwo);
        assertEquals(ArenaState.COUNTDOWN, match.state());

        MatchOutcome stopped = match.stop();
        MatchEvent.MatchStopped cleanup = assertInstanceOf(MatchEvent.MatchStopped.class, stopped.events().get(0));
        assertEquals(Set.of(queued, queuedTwo), cleanup.players());
        assertEquals(ArenaState.ENDING, match.state());

        match.finish();
        assertEquals(ArenaState.WAITING, match.state());
        assertTrue(match.queue().isEmpty());
        assertTrue(match.participants().isEmpty());
    }

    @Test
    void stoppingIdleMatchFailsWithoutChangingState() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 4, 20, 5), FIRST_PLAYER);

        MatchOutcome stopped = match.stop();

        assertFalse(stopped.success());
        assertEquals("already-idle", stopped.reason());
        assertEquals(ArenaState.WAITING, match.state());
    }

    @Test
    void reloadingWaitingRulesKeepsQueueAndCanStartImmediately() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(3, 4, 20, 5), FIRST_PLAYER);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        match.join(first);
        match.join(second);
        assertEquals(ArenaState.WAITING, match.state());

        MatchOutcome reloaded = match.reloadWaitingRules(new MatchRules(2, 2, 0, 7));

        assertTrue(reloaded.success());
        assertTrue(reloaded.events().stream().anyMatch(MatchEvent.MatchStarted.class::isInstance));
        assertEquals(ArenaState.RUNNING, match.state());
        assertEquals(Set.of(first, second), match.participants());
        assertEquals(7, match.roundRemaining());
    }

    @Test
    void reloadingCountdownWithHigherMinimumCancelsWithoutDroppingPlayers() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 4, 10, 5), FIRST_PLAYER);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        match.join(first);
        match.join(second);
        assertEquals(ArenaState.COUNTDOWN, match.state());

        MatchOutcome reloaded = match.reloadWaitingRules(new MatchRules(3, 4, 10, 5));

        assertTrue(reloaded.success());
        assertTrue(reloaded.events().stream().anyMatch(MatchEvent.CountdownCancelled.class::isInstance));
        assertEquals(ArenaState.WAITING, match.state());
        assertEquals(Set.of(first, second), match.queue());
    }

    @Test
    void reloadingWithSmallerMaximumDoesNotDropExistingQueuePlayers() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 4, 10, 5), FIRST_PLAYER);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        match.join(first);
        match.join(second);
        match.join(third);

        MatchOutcome reloaded = match.reloadWaitingRules(new MatchRules(2, 2, 10, 5));

        assertTrue(reloaded.success());
        assertEquals(Set.of(first, second, third), match.queue());
        assertEquals(ArenaState.COUNTDOWN, match.state());
    }

    @Test
    void reloadingRunningMatchDoesNotReplaceItsRules() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(2, 4, 0, 5), FIRST_PLAYER);
        match.join(UUID.randomUUID());
        match.join(UUID.randomUUID());

        MatchOutcome reloaded = match.reloadWaitingRules(new MatchRules(2, 4, 0, 30));

        assertFalse(reloaded.success());
        assertEquals("in-progress", reloaded.reason());
        assertEquals(5, match.rules().roundSeconds());
    }

    @Test
    void forceStartHonorsConfiguredMinimumPlayers() {
        HotPotatoMatch match = new HotPotatoMatch(new MatchRules(3, 4, 30, 5), FIRST_PLAYER);
        match.joinLocked(UUID.randomUUID());
        match.joinLocked(UUID.randomUUID());

        MatchOutcome start = match.forceStart();

        assertFalse(start.success());
        assertEquals("not-enough", start.reason());
        assertEquals(ArenaState.WAITING, match.state());
    }

    private static final class FixedRandom implements RandomGenerator {
        private final int value;

        private FixedRandom(int value) {
            this.value = value;
        }

        @Override
        public long nextLong() {
            return value;
        }

        @Override
        public int nextInt(int bound) {
            return Math.min(value, bound - 1);
        }
    }
}
