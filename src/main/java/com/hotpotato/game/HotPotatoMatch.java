package com.hotpotato.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * HotPotato 的无 Bukkit 核心状态机。
 * <p>
 * 所有方法都假设由外层主线程串行调用；这里不保存任何 Bukkit 对象，也不执行副作用。
 */
public final class HotPotatoMatch {
    private MatchRules rules;
    private final RandomGenerator random;
    private final LinkedHashSet<UUID> queue = new LinkedHashSet<>();
    private final LinkedHashSet<UUID> participants = new LinkedHashSet<>();
    private final LinkedHashSet<UUID> alive = new LinkedHashSet<>();

    private ArenaState state = ArenaState.WAITING;
    private UUID holder;
    private int countdownRemaining;
    private int roundRemaining;
    private long playedSeconds;
    private boolean normalElimination;
    private boolean lastEliminationWasExit;

    public long playedSeconds() { return playedSeconds; }
    public boolean hadNormalElimination() { return normalElimination; }
    public boolean abandoned() { return state == ArenaState.ENDING && lastEliminationWasExit; }

    public HotPotatoMatch(MatchRules rules, RandomGenerator random) {
        this.rules = rules;
        this.random = random;
    }

    public MatchRules rules() {
        return rules;
    }

    public ArenaState state() {
        return state;
    }

    public Set<UUID> queue() {
        return Collections.unmodifiableSet(queue);
    }

    public Set<UUID> participants() {
        return Collections.unmodifiableSet(participants);
    }

    public Set<UUID> alive() {
        return Collections.unmodifiableSet(alive);
    }

    public UUID holder() {
        return holder;
    }

    public int countdownRemaining() {
        return countdownRemaining;
    }

    public int roundRemaining() {
        return roundRemaining;
    }

    public boolean contains(UUID player) {
        return queue.contains(player) || participants.contains(player);
    }

    public boolean isAlive(UUID player) {
        return alive.contains(player);
    }

    /**
     * Removes only an already-eliminated participant from the active
     * participant set. Alive players, including the current holder, are never
     * affected by this operation.
     */
    public boolean detachEliminatedParticipant(UUID player) {
        if (player == null
                || !participants.contains(player)
                || alive.contains(player)
                || player.equals(holder)) {
            return false;
        }
        return participants.remove(player);
    }

    public boolean canDelete() {
        return state == ArenaState.WAITING && queue.isEmpty() && participants.isEmpty();
    }

    public MatchOutcome join(UUID player) {
        if (state != ArenaState.WAITING && state != ArenaState.COUNTDOWN) {
            return MatchOutcome.failure("not-joinable");
        }
        if (queue.contains(player) || participants.contains(player)) {
            return MatchOutcome.failure("already-present");
        }
        if (queue.size() >= rules.maximumPlayers()) {
            return MatchOutcome.failure("full");
        }

        queue.add(player);
        List<MatchEvent> events = new ArrayList<>();
        if (state == ArenaState.WAITING && queue.size() >= rules.minimumPlayers()) {
            state = ArenaState.COUNTDOWN;
            countdownRemaining = rules.waitingCountdownSeconds();
            events.add(new MatchEvent.CountdownStarted(countdownRemaining));
            if (countdownRemaining == 0) {
                events.addAll(startGame());
            }
        }
        return MatchOutcome.success(events);
    }

    /**
     * Adds an already locked roster without starting the public waiting
     * countdown. Dynamic matchmaking instances use this while the cloned map's second-round
     * lobby timer is running; the controller calls {@link #forceStart()} once
     * that timer has elapsed.
     */
    public MatchOutcome joinLocked(UUID player) {
        if (state != ArenaState.WAITING) {
            return MatchOutcome.failure("not-joinable");
        }
        if (player == null || queue.contains(player) || participants.contains(player)) {
            return MatchOutcome.failure("already-present");
        }
        if (queue.size() >= rules.maximumPlayers()) {
            return MatchOutcome.failure("full");
        }
        queue.add(player);
        return MatchOutcome.success(List.of());
    }

    public MatchOutcome leave(UUID player) {
        if (queue.remove(player)) {
            List<MatchEvent> events = new ArrayList<>();
            if (state == ArenaState.COUNTDOWN && queue.size() < rules.minimumPlayers()) {
                state = ArenaState.WAITING;
                countdownRemaining = 0;
                events.add(new MatchEvent.CountdownCancelled());
            }
            return MatchOutcome.success(events);
        }

        if (!alive.contains(player)) {
            return MatchOutcome.failure("not-active");
        }
        return eliminate(player, EliminationReason.LEFT);
    }

    public MatchOutcome forceStart() {
        if (state != ArenaState.WAITING && state != ArenaState.COUNTDOWN) {
            return MatchOutcome.failure("not-startable");
        }
        if (queue.size() < rules.minimumPlayers()) {
            return MatchOutcome.failure("not-enough");
        }
        return MatchOutcome.success(startGame());
    }

    /**
     * 仅在对局尚未开始时应用重载后的规则。
     * <p>
     * 已经排队的玩家不会因为重载而丢失。正在进行的倒计时保留其当前剩余时间，
     * 但会按新的最少人数检查，并在新的倒计时上限更小时进行收紧；新规则会用于
     * 随后开始的对局。
     */
    public MatchOutcome reloadWaitingRules(MatchRules newRules) {
        Objects.requireNonNull(newRules, "newRules");
        if (state == ArenaState.RUNNING || state == ArenaState.ENDING || !participants.isEmpty()) {
            return MatchOutcome.failure("in-progress");
        }

        rules = newRules;
        List<MatchEvent> events = new ArrayList<>();
        if (queue.size() < rules.minimumPlayers()) {
            if (state == ArenaState.COUNTDOWN) {
                state = ArenaState.WAITING;
                countdownRemaining = 0;
                events.add(new MatchEvent.CountdownCancelled());
            }
            return MatchOutcome.success(events);
        }

        if (state == ArenaState.WAITING) {
            state = ArenaState.COUNTDOWN;
            countdownRemaining = rules.waitingCountdownSeconds();
            events.add(new MatchEvent.CountdownStarted(countdownRemaining));
            if (countdownRemaining == 0) {
                events.addAll(startGame());
            }
        } else if (countdownRemaining <= 0) {
            events.addAll(startGame());
        } else if (countdownRemaining > rules.waitingCountdownSeconds()) {
            countdownRemaining = rules.waitingCountdownSeconds();
            if (countdownRemaining == 0) {
                events.addAll(startGame());
            }
        }
        return MatchOutcome.success(events);
    }

    public List<MatchEvent> tick() {
        if (state == ArenaState.COUNTDOWN) {
            if (queue.size() < rules.minimumPlayers()) {
                state = ArenaState.WAITING;
                countdownRemaining = 0;
                return List.of(new MatchEvent.CountdownCancelled());
            }
            if (countdownRemaining > 0) {
                countdownRemaining--;
            }
            if (countdownRemaining <= 0) {
                return startGame();
            }
            return List.of(new MatchEvent.CountdownTick(countdownRemaining));
        }

        if (state == ArenaState.RUNNING) {
            playedSeconds++;
            if (roundRemaining > 0) {
                roundRemaining--;
            }
            if (roundRemaining <= 0 && holder != null) {
                return eliminate(holder, EliminationReason.TIMEOUT).events();
            }
        }
        return List.of();
    }

    public MatchOutcome transfer(UUID from, UUID to, boolean hasPotato) {
        if (state != ArenaState.RUNNING) {
            return MatchOutcome.failure("not-running");
        }
        if (holder == null || !holder.equals(from)) {
            return MatchOutcome.failure("not-holder");
        }
        if (!hasPotato) {
            return MatchOutcome.failure("missing-potato");
        }
        if (from.equals(to) || !alive.contains(to)) {
            return MatchOutcome.failure("invalid-target");
        }
        holder = to;
        return MatchOutcome.success(List.of(new MatchEvent.PotatoTransferred(from, to)));
    }

    public MatchOutcome eliminate(UUID player, EliminationReason reason) {
        if (state != ArenaState.RUNNING || !alive.remove(player)) {
            return MatchOutcome.failure("not-active");
        }

        List<MatchEvent> events = new ArrayList<>();
        lastEliminationWasExit = reason == EliminationReason.LEFT || reason == EliminationReason.DISCONNECT;
        if (!lastEliminationWasExit) normalElimination = true;
        events.add(new MatchEvent.PlayerEliminated(player, reason));
        if (player.equals(holder)) {
            holder = null;
        }

        if (alive.isEmpty()) {
            state = ArenaState.ENDING;
            roundRemaining = 0;
            events.add(new MatchEvent.NoWinner());
        } else if (alive.size() == 1) {
            state = ArenaState.ENDING;
            roundRemaining = 0;
            UUID winner = alive.iterator().next();
            holder = null;
            events.add(new MatchEvent.WinnerDeclared(winner));
        } else if (holder == null) {
            holder = choose(alive);
            roundRemaining = rules.roundSeconds();
            events.add(new MatchEvent.HolderChanged(holder, roundRemaining));
        }
        return MatchOutcome.success(events);
    }

    /**
     * 停止时不产生胜负统计，只返回需要恢复的全部玩家。
     */
    public MatchOutcome stop() {
        if (state == ArenaState.WAITING && queue.isEmpty() && participants.isEmpty()) {
            return MatchOutcome.failure("already-idle");
        }
        LinkedHashSet<UUID> cleanup = new LinkedHashSet<>();
        cleanup.addAll(queue);
        cleanup.addAll(participants);
        queue.clear();
        holder = null;
        state = ArenaState.ENDING;
        return MatchOutcome.success(List.of(new MatchEvent.MatchStopped(cleanup)));
    }

    /**
     * 清理完成后将竞技场重新置于 WAITING。
     */
    public void finish() {
        if (state != ArenaState.ENDING) {
            throw new IllegalStateException("match is not ending");
        }
        state = ArenaState.WAITING;
        queue.clear();
        participants.clear();
        alive.clear();
        holder = null;
        countdownRemaining = 0;
        roundRemaining = 0;
    }

    private List<MatchEvent> startGame() {
        if (queue.size() < 2) {
            state = ArenaState.WAITING;
            countdownRemaining = 0;
            return List.of(new MatchEvent.CountdownCancelled());
        }

        participants.clear();
        playedSeconds = 0;
        normalElimination = false;
        lastEliminationWasExit = false;
        participants.addAll(queue);
        queue.clear();
        alive.clear();
        alive.addAll(participants);
        holder = choose(alive);
        roundRemaining = rules.roundSeconds();
        countdownRemaining = 0;
        state = ArenaState.RUNNING;
        return List.of(new MatchEvent.MatchStarted(participants, holder, roundRemaining));
    }

    private UUID choose(Set<UUID> players) {
        int index = random.nextInt(players.size());
        int current = 0;
        for (UUID player : players) {
            if (current++ == index) {
                return player;
            }
        }
        throw new IllegalStateException("unable to choose a player");
    }
}
