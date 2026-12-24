package com.hotpotato.data;

import java.util.UUID;

final class PlayerNamePolicy {
    private PlayerNamePolicy() {
    }

    static String usableName(UUID uuid, String name) {
        if (uuid == null || name == null) {
            return null;
        }
        String trimmed = name.trim();
        if (trimmed.isBlank() || trimmed.equalsIgnoreCase(uuid.toString())) {
            return null;
        }
        return trimmed;
    }
}
