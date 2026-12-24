package com.hotpotato;

import com.hotpotato.api.HotPotatoApi;
import com.hotpotato.data.PlayerStats;
import com.hotpotato.data.StatsRepository;
import com.hotpotato.game.MatchOutcome;
import com.hotpotato.matchmaking.MatchmakingManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

final class CoreApi implements HotPotatoApi {
    private final MatchmakingManager manager;
    private final StatsRepository stats;
    private boolean closed;

    CoreApi(MatchmakingManager manager, StatsRepository stats) {
        this.manager = manager;
        this.stats = stats;
    }

    void close() { closed = true; }

    private void checkThread() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Server thread required");
        if (closed) throw new IllegalStateException("HotPotato is disabled");
    }

    private void checkWrite() {
        checkThread();
        if (GameNotifications.dispatching()) throw new IllegalStateException("Schedule API writes for the next tick");
    }

    @Override public boolean worldServiceAvailable() {
        checkThread();
        return manager.worldServiceAvailable();
    }

    @Override public List<Room> rooms() {
        checkThread();
        return manager.roomSnapshots();
    }

    @Override public PlayerState player(UUID id) {
        checkThread();
        return manager.playerSnapshot(Objects.requireNonNull(id));
    }

    @Override public PlayerStats stats(UUID id) {
        checkThread();
        return stats.get(Objects.requireNonNull(id));
    }

    private static ActionResult response(MatchOutcome outcome) {
        return new ActionResult(outcome.success(), outcome.reason());
    }

    @Override public void join(Player player, Consumer<ActionResult> result) {
        checkWrite();
        Objects.requireNonNull(result);
        manager.requestJoin(player, outcome -> result.accept(response(outcome)));
    }

    @Override public ActionResult leave(Player player) {
        checkWrite();
        return response(manager.leave(player));
    }

    @Override public ActionResult exitSpectator(Player player) {
        checkWrite();
        return response(manager.exitSpectator(player));
    }

    @Override public ActionResult start(String world) {
        checkWrite();
        return response(manager.startInstance(world));
    }

    @Override public ActionResult stop(String world) {
        checkWrite();
        return response(manager.requestStop(world));
    }
}
