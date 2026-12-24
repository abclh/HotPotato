package com.hotpotato.matchmaking;

import com.hotpotato.api.WorldService;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.logging.*;

import static org.junit.jupiter.api.Assertions.*;

class WorldAccessTest {
    WorldService service;
    final Logger log = Logger.getAnonymousLogger();
    final WorldAccess access = new WorldAccess(() -> service, log);

    @Test
    void absentLateBoundAndUnregistered() {
        assertFalse(access.available());
        assertFalse(access.cloneWorld("map", "instance"));
        assertTrue(access.worldNames().isEmpty());
        UUID actual = UUID.randomUUID();
        service = new WorldService() {
            final Set<String> names = new HashSet<>(Set.of("map"));
            public Collection<String> worldNames() { return names; }
            public String resolve(String ref) { return "M".equals(ref) ? "map" : WorldService.super.resolve(ref); }
            public String displayName(String name) { return "map".equals(name) ? "M" : name; }
            public boolean cloneWorld(String source, String name) { return names.add(name); }
            public boolean deleteWorld(String name, UUID id) { return actual.equals(id) && names.remove(name); }
        };
        assertTrue(access.available());
        assertEquals("map", access.resolveManagedWorldName("M"));
        assertFalse(access.isManagedWorld("M"));
        assertTrue(access.managedWorldReferences().contains("M"));
        assertFalse(access.cloneWorld("map", "M"));
        assertTrue(access.cloneWorld("map", "instance"));
        assertFalse(access.cloneWorld("map", "instance"));
        assertFalse(access.deleteWorld("instance", UUID.randomUUID()));
        assertTrue(access.deleteWorld("instance", actual));
        service = null;
        assertFalse(access.deleteWorld("map", actual));
    }

    @Test
    void serviceErrorsFailClosed() {
        log.setLevel(Level.OFF);
        service = new WorldService() {
            public Collection<String> worldNames() { throw new IllegalStateException(); }
            public boolean cloneWorld(String source, String name) { fail(); return true; }
            public boolean deleteWorld(String name, UUID id) { fail(); return true; }
        };
        assertFalse(access.cloneWorld("map", "instance"));
        assertFalse(access.deleteWorld("instance", UUID.randomUUID()));
        assertEquals(List.of(), access.worldNames());
    }
}
