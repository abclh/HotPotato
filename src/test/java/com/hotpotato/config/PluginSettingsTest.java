package com.hotpotato.config;

import org.bukkit.Particle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PluginSettingsTest {
    @Test
    void finalSecondsOnlyShortenExistingCooldown() {
        var rules = PluginSettings.Protection.load(new org.bukkit.configuration.file.YamlConfiguration());
        assertEquals(1, rules.cooldown(4, 1));
        assertEquals(0.1, rules.cooldown(3, 1));
        assertEquals(0.05, rules.cooldown(1, 0.05));
        assertEquals(0, rules.cooldown(1, 0));
    }

    @Test
    void particleParserKeepsSupportedNamesAndFallsBackForMissingData() {
        assertEquals(Particle.FLAME, PluginSettings.parseParticle("DUST"));
        assertEquals(Particle.FLAME, PluginSettings.parseParticle("BLOCK"));
        assertEquals(Particle.FLAME, PluginSettings.parseParticle("ITEM"));
        assertEquals(Particle.FLAME, PluginSettings.parseParticle("unknown-particle"));
        assertEquals(Particle.FLAME, PluginSettings.parseParticle(null));
        assertEquals(Particle.HEART, PluginSettings.parseParticle(" heart "));
    }

    @Test
    void everyAcceptedParticleWorksWithTheNoDataEmitter() {
        for (Particle particle : Particle.values()) {
            assertEquals(Void.class, PluginSettings.parseParticle(particle.name()).getDataType(),
                    particle.name());
        }
    }

    @Test
    void cooldownParserAcceptsOnlyFiniteNonNegativeValues() {
        assertEquals(20.0, PluginSettings.parseNonNegativeDouble(20.0, 20.0));
        assertEquals(7.5, PluginSettings.parseNonNegativeDouble(7.5, 20.0));
        assertEquals(20.0, PluginSettings.parseNonNegativeDouble(-1.0, 20.0));
        assertEquals(20.0, PluginSettings.parseNonNegativeDouble(Double.NaN, 20.0));
    }
}
