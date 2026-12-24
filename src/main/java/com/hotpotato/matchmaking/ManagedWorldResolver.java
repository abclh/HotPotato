package com.hotpotato.matchmaking;

/** Resolves a configured managed world name or alias to its canonical world name. */
@FunctionalInterface
interface ManagedWorldResolver {
    /** Returns the managed world's actual name, or {@code null} when it is not managed. */
    String resolveManagedWorldName(String requestedName);
}
