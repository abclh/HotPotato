package com.hotpotato.player;

import org.bukkit.Location;

public record RestoreRequest(PlayerSnapshot snapshot, Location destination) {
    public RestoreRequest {
        destination = destination == null ? null : destination.clone();
    }
}
