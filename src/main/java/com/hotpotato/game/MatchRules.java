package com.hotpotato.game;

/**
 * 一局游戏开始时使用的规则快照。重载配置不会改变已经开始的对局。
 */
public record MatchRules(
        int minimumPlayers,
        int maximumPlayers,
        int waitingCountdownSeconds,
        int roundSeconds
) {
    public MatchRules {
        if (minimumPlayers < 2) {
            throw new IllegalArgumentException("minimumPlayers must be at least 2");
        }
        if (maximumPlayers < minimumPlayers) {
            throw new IllegalArgumentException("maximumPlayers must not be smaller than minimumPlayers");
        }
        if (waitingCountdownSeconds < 0) {
            throw new IllegalArgumentException("waitingCountdownSeconds must not be negative");
        }
        if (roundSeconds < 1) {
            throw new IllegalArgumentException("roundSeconds must be positive");
        }
    }
}
