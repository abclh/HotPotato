package com.hotpotato.matchmaking;

import com.hotpotato.api.WorldService;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Failure isolation for optional server services. Never infer ownership from a prefix. */
final class WorldAccess implements ManagedWorldResolver {
    private final Supplier<WorldService> lookup;
    private final Logger logger;

    WorldAccess(Supplier<WorldService> lookup, Logger logger) {
        this.lookup = lookup;
        this.logger = logger;
    }

    WorldService current() { return lookup.get(); }
    boolean available() { return current() != null; }

    private <T> T call(Function<WorldService, T> operation, T fallback) {
        WorldService service = current();
        if (service == null) return fallback;
        try {
            return operation.apply(service);
        } catch (RuntimeException | LinkageError error) {
            logger.log(Level.WARNING, "世界管理服务调用失败", error);
            return fallback;
        }
    }

    public String resolveManagedWorldName(String reference) {
        if (reference == null || reference.isBlank()) return null;
        return call(s -> s.resolve(reference), null);
    }

    String resolveManagedWorldName(World world) {
        return world != null && isManagedWorld(world.getName()) ? world.getName() : null;
    }

    boolean isManagedWorld(String name) {
        return name != null && name.equals(resolveManagedWorldName(name));
    }

    List<String> worldNames() {
        return call(s -> List.copyOf(s.worldNames()), List.of());
    }

    String displayName(String name) {
        if (name == null || name.isBlank()) return "-";
        String label = call(s -> s.displayName(name), name);
        return label == null || label.isBlank() ? name : label;
    }

    List<String> managedWorldReferences() { return referencesForWorlds(worldNames()); }

    List<String> referencesForWorlds(Collection<String> names) {
        List<String> refs = new ArrayList<>();
        for (String name : names) {
            refs.add(name);
            refs.add(displayName(name));
        }
        return uniqueSortedReferences(refs);
    }

    static List<String> uniqueSortedReferences(Collection<String> refs) {
        TreeSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String ref : refs) if (ref != null && !ref.isBlank()) sorted.add(ref);
        return List.copyOf(sorted);
    }

    World loadedWorld(String name) { return name == null ? null : Bukkit.getWorld(name); }

    boolean cloneWorld(String template, String name) {
        return call(s -> template.equals(s.resolve(template)) && s.resolve(name) == null
                && s.cloneWorld(template, name), false);
    }

    boolean deleteWorld(String name, UUID id) {
        return call(s -> name.equals(s.resolve(name)) && s.deleteWorld(name, id), false);
    }
}
