package com.hotpotato.game;

import java.util.List;

public record MatchOutcome(boolean success, String reason, List<MatchEvent> events) {
    public MatchOutcome {
        events = List.copyOf(events);
    }

    public static MatchOutcome success(List<MatchEvent> events) {
        return new MatchOutcome(true, "ok", events);
    }

    public static MatchOutcome failure(String reason) {
        return new MatchOutcome(false, reason, List.of());
    }
}
