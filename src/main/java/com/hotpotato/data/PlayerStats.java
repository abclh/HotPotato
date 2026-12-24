package com.hotpotato.data;

public record PlayerStats(int wins, int losses, int games) {
    public double winRate() {
        return games == 0 ? 0.0 : wins * 100.0 / games;
    }
}
