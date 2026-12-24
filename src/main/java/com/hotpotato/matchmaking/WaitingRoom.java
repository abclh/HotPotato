package com.hotpotato.matchmaking;

import com.hotpotato.player.PlayerSnapshot;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Main-thread-only state for one cloned global waiting-room world. */
public final class WaitingRoom {
    public enum State {
        WAITING,
        COUNTDOWN,
        LOCKED
    }

    private final long id;
    private final String worldName;
    private final LinkedHashMap<UUID, PlayerSnapshot> players = new LinkedHashMap<>();
    private State state = State.WAITING;
    private int countdownRemaining;
    private final Set<String> failedMaps = new LinkedHashSet<>();
    private int failures;

    boolean failed(String template, int limit) {
        failedMaps.add(template);
        return ++failures >= limit;
    }

    boolean tried(String template) { return failedMaps.contains(template); }
    void resetFailures() {
        failures = 0;
        failedMaps.clear();
    }

    public WaitingRoom(long id, String worldName) {
        this.id = id;
        this.worldName = worldName;
    }

    public long id() {
        return id;
    }

    public String worldName() {
        return worldName;
    }

    public State state() {
        return state;
    }

    public void state(State state) {
        this.state = state;
    }

    public int countdownRemaining() {
        return countdownRemaining;
    }

    public void countdownRemaining(int seconds) {
        countdownRemaining = Math.max(0, seconds);
    }

    public Set<UUID> players() {
        return Collections.unmodifiableSet(players.keySet());
    }

    public Map<UUID, PlayerSnapshot> snapshots() {
        return Collections.unmodifiableMap(players);
    }

    public boolean contains(UUID uuid) {
        return players.containsKey(uuid);
    }

    public boolean add(UUID uuid, PlayerSnapshot snapshot) {
        if (uuid == null || snapshot == null || players.containsKey(uuid)) {
            return false;
        }
        players.put(uuid, snapshot);
        return true;
    }

    public PlayerSnapshot remove(UUID uuid) {
        return players.remove(uuid);
    }

    public void clear() {
        players.clear();
        state = State.WAITING;
        countdownRemaining = 0;
    }

    public LinkedHashSet<UUID> copyPlayers() {
        return new LinkedHashSet<>(players.keySet());
    }
}
