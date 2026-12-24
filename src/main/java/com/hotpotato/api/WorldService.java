package com.hotpotato.api;

import java.util.Collection;
import java.util.UUID;

/** Register with Bukkit ServicesManager. All calls are synchronous on the server thread. */
public interface WorldService {
    /** Canonical names, including managed templates and existing instances. */
    Collection<String> worldNames();

    /** Return null if unknown. Actual names must take precedence over aliases. */
    default String resolve(String reference) {
        return worldNames().contains(reference) ? reference : null;
    }

    default String displayName(String name) { return name; }

    /** Never overwrite an existing world. Return true only after loading the new Bukkit world. */
    boolean cloneWorld(String template, String instance);

    /** Verify the exact name and UUID before unloading and deleting the instance. */
    boolean deleteWorld(String instance, UUID expectedId);
}
