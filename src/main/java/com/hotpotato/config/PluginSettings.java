package com.hotpotato.config;

import com.hotpotato.game.MatchRules;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

public final class PluginSettings {
    public enum BoundaryMode {
        RETURN_TO_SPAWN,
        ELIMINATE,
        NONE
    }

    public record SoundSetting(boolean enabled, Sound sound, float volume, float pitch) {
    }

    public record Protection(boolean height, int returnTicks, boolean environment, boolean voidEliminates,
                             int attempts, int retrySeconds, int finalSeconds, double finalCooldown) {
        static Protection load(FileConfiguration config) {
            return new Protection(config.getBoolean("game.boundary.check-height", false),
                    Math.clamp(config.getInt("game.boundary.return-cooldown-seconds", 1), 0, 60) * 20,
                    config.getBoolean("game.damage.protect-environment", true),
                    "ELIMINATE".equalsIgnoreCase(config.getString("game.damage.void-action")),
                    Math.clamp(config.getInt("matchmaking.instance-retry-count", 3), 1, 20),
                    Math.max(1, config.getInt("matchmaking.instance-retry-delay-seconds", 5)),
                    Math.max(0, config.getInt("game.transfer.final-seconds", 3)),
                    readNonNegativeDouble(config, "game.transfer.final-cooldown-seconds", 0.1));
        }

        public double cooldown(int remaining, double regular) {
            return remaining <= finalSeconds ? Math.min(regular, finalCooldown) : regular;
        }
    }

    private final Protection protection;
    public Protection protection() { return protection; }
    private final MatchRules rules;
    private final double transferCooldownSeconds;
    private final double maximumTransferDistance;
    private final BoundaryMode boundaryMode;
    private final Set<String> commandWhitelist;
    private final boolean speedEnabled;
    private final int speedAmplifier;
    private final boolean tntHelmetEnabled;
    private final boolean particlesEnabled;
    private final Particle particle;
    private final int particleAmount;
    private final SoundSetting countdownSound;
    private final SoundSetting transferSound;
    private final SoundSetting eliminationSound;
    private final SoundSetting victorySound;

    private PluginSettings(
            Protection protection, MatchRules rules,
            double transferCooldownSeconds,
            double maximumTransferDistance,
            BoundaryMode boundaryMode,
            Set<String> commandWhitelist,
            boolean speedEnabled,
            int speedAmplifier,
            boolean tntHelmetEnabled,
            boolean particlesEnabled,
            Particle particle,
            int particleAmount,
            SoundSetting countdownSound,
            SoundSetting transferSound,
            SoundSetting eliminationSound,
            SoundSetting victorySound
    ) {
        this.protection = protection;
        this.rules = rules;
        this.transferCooldownSeconds = transferCooldownSeconds;
        this.maximumTransferDistance = maximumTransferDistance;
        this.boundaryMode = boundaryMode;
        this.commandWhitelist = commandWhitelist;
        this.speedEnabled = speedEnabled;
        this.speedAmplifier = speedAmplifier;
        this.tntHelmetEnabled = tntHelmetEnabled;
        this.particlesEnabled = particlesEnabled;
        this.particle = particle;
        this.particleAmount = particleAmount;
        this.countdownSound = countdownSound;
        this.transferSound = transferSound;
        this.eliminationSound = eliminationSound;
        this.victorySound = victorySound;
    }

    public static PluginSettings load(FileConfiguration config) {
        int minimum = Math.max(2, config.getInt("game.minimum-players", 2));
        int maximum = Math.max(minimum, config.getInt("game.maximum-players", 8));
        int waiting = Math.max(0, config.getInt("game.waiting-countdown-seconds", 15));
        int round = Math.max(1, config.getInt("game.round-seconds", 30));
        MatchRules rules = new MatchRules(minimum, maximum, waiting, round);

        BoundaryMode boundaryMode = parseEnum(
                config.getString("game.boundary.mode", "RETURN_TO_SPAWN"),
                BoundaryMode.RETURN_TO_SPAWN
        );
        Set<String> commandWhitelist = config.getStringList("game.command-whitelist").stream()
                .map(PluginSettings::normalizeCommand)
                .filter(value -> !value.isBlank())
                .collect(Collectors.toUnmodifiableSet());

        Particle particle = parseParticle(config.getString("visual.particles.type", "FLAME"));
        int particleAmount = Math.max(1, config.getInt("visual.particles.amount", 8));

        return new PluginSettings(
                Protection.load(config), rules,
                Math.max(0.0, config.getDouble("game.transfer-cooldown-seconds", 1.0)),
                Math.max(0.1, config.getDouble("game.maximum-transfer-distance", 4.0)),
                boundaryMode,
                commandWhitelist,
                config.getBoolean("visual.speed-effect.enabled", true),
                Math.max(0, config.getInt("visual.speed-effect.amplifier", 0)),
                config.getBoolean("visual.tnt-helmet", true),
                config.getBoolean("visual.particles.enabled", true),
                particle,
                particleAmount,
                readSound(config, "visual.sounds.countdown", Sound.BLOCK_NOTE_BLOCK_PLING),
                readSound(config, "visual.sounds.transfer", Sound.ENTITY_EXPERIENCE_ORB_PICKUP),
                readSound(config, "visual.sounds.elimination", Sound.BLOCK_NOTE_BLOCK_BASS),
                readSound(config, "visual.sounds.victory", Sound.ENTITY_PLAYER_LEVELUP)
        );
    }

    public MatchRules rules() {
        return rules;
    }

    public double transferCooldownSeconds() {
        return transferCooldownSeconds;
    }

    public double maximumTransferDistance() {
        return maximumTransferDistance;
    }

    public BoundaryMode boundaryMode() {
        return boundaryMode;
    }

    public Set<String> commandWhitelist() {
        return commandWhitelist;
    }

    public boolean speedEnabled() {
        return speedEnabled;
    }

    public int speedAmplifier() {
        return speedAmplifier;
    }

    public boolean tntHelmetEnabled() {
        return tntHelmetEnabled;
    }

    public boolean particlesEnabled() {
        return particlesEnabled;
    }

    public Particle particle() {
        return particle;
    }

    public int particleAmount() {
        return particleAmount;
    }

    public SoundSetting countdownSound() {
        return countdownSound;
    }

    public SoundSetting transferSound() {
        return transferSound;
    }

    public SoundSetting eliminationSound() {
        return eliminationSound;
    }

    public SoundSetting victorySound() {
        return victorySound;
    }

    private static SoundSetting readSound(FileConfiguration config, String path, Sound fallback) {
        Sound sound = parseSound(config.getString(path + ".sound", fallback.name()), fallback);
        return new SoundSetting(
                config.getBoolean(path + ".enabled", true),
                sound,
                (float) Math.max(0.0, config.getDouble(path + ".volume", 1.0)),
                (float) Math.max(0.0, config.getDouble(path + ".pitch", 1.0))
        );
    }

    static Particle parseParticle(String raw) {
        Particle particle = parseEnum(raw, Particle.FLAME);
        // This emitter has no extra-data option (dust color, block, item, etc.).
        return particle.getDataType() == Void.class ? particle : Particle.FLAME;
    }

    private static Sound parseSound(String raw, Sound fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Sound.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return fallback;
        }
    }

    private static String normalizeCommand(String command) {
        return command == null ? "" : command.trim().toLowerCase(Locale.ROOT).replaceFirst("^/", "");
    }

    private static double readNonNegativeDouble(
            FileConfiguration config, String path, double fallback) {
        return parseNonNegativeDouble(config.getDouble(path, fallback), fallback);
    }

    static double parseNonNegativeDouble(double value, double fallback) {
        return Double.isFinite(value) && value >= 0.0 ? value : fallback;
    }

    private static <T extends Enum<T>> T parseEnum(String raw, T fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return fallback;
        }
    }
}
