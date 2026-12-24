package com.hotpotato;

import com.hotpotato.api.HotPotatoEvent;
import com.hotpotato.game.MatchEvent;
import org.bukkit.Bukkit;

/** Synchronous dispatch. Prevent API writes from re-entering the current transition. */
public final class GameNotifications {
    private static int depth;

    private GameNotifications() {}

    static boolean dispatching() { return depth != 0; }

    public static void publish(String world, MatchEvent detail) {
        depth++;
        try {
            Bukkit.getPluginManager().callEvent(new HotPotatoEvent(world, detail));
        } finally {
            depth--;
        }
    }
}
