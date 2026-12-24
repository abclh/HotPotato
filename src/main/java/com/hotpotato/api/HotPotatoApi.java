package com.hotpotato.api;

import com.hotpotato.data.PlayerStats;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Obtain from Bukkit ServicesManager. Call only on the server thread. */
public interface HotPotatoApi {
    record ActionResult(boolean success, String reason) {}

    enum Phase { WAITING, COUNTDOWN, SECOND_WAIT, RUNNING, ENDING }

    record Room(String world, Phase phase, Set<UUID> players, UUID holder, int seconds) {
        public Room { players = Set.copyOf(players); }
    }

    record PlayerState(boolean member, boolean queued, boolean alive,
                       boolean spectator, boolean holder, String room) {}

    boolean worldServiceAvailable();
    List<Room> rooms();
    PlayerState player(UUID id);
    PlayerStats stats(UUID id);
    void join(Player player, Consumer<ActionResult> result);
    ActionResult leave(Player player);
    ActionResult exitSpectator(Player player);

    /** Skip the current wait only. Minimum players and preparation checks still apply. */
    ActionResult start(String world);
    ActionResult stop(String world);
}
