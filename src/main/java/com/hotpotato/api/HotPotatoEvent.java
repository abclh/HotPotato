package com.hotpotato.api;

import com.hotpotato.game.MatchEvent;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/** Synchronous, immutable notification. The world identifies the emitting instance. */
public final class HotPotatoEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String world;
    private final MatchEvent detail;

    public HotPotatoEvent(String world, MatchEvent detail) {
        this.world = Objects.requireNonNull(world);
        this.detail = Objects.requireNonNull(detail);
    }

    public String world() { return world; }
    public MatchEvent detail() { return detail; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
