package com.hotpotato.data;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlayerNamePolicyTest {
    @Test
    void uuidIsNeverAcceptedAsDisplayName() {
        UUID uuid = UUID.randomUUID();

        assertNull(PlayerNamePolicy.usableName(uuid, uuid.toString()));
        assertNull(PlayerNamePolicy.usableName(uuid, uuid.toString().toUpperCase()));
        assertNull(PlayerNamePolicy.usableName(uuid, " " + uuid + " "));
        assertNull(PlayerNamePolicy.usableName(uuid, " "));
        assertEquals("Alice", PlayerNamePolicy.usableName(uuid, "Alice"));
    }
}
