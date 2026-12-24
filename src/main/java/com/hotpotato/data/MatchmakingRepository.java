package com.hotpotato.data;

import com.hotpotato.matchmaking.MatchMapDefinition;
import com.hotpotato.matchmaking.MatchmakingConfig;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.logging.Logger;

/** YAML persistence for the global matchmaking queue. */
public final class MatchmakingRepository {
    private static final int FORMAT_VERSION = 1;

    private final File file;
    private final Logger logger;
    private boolean writable = true;

    public MatchmakingRepository(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "matchmaking.yml");
        this.logger = logger;
    }

    public MatchmakingConfig load() {
        writable = false;
        if (!file.exists()) {
            MatchmakingConfig defaults = new MatchmakingConfig();
            writable = true;
            save(defaults);
            return defaults;
        }
        YamlConfiguration configuration = new YamlConfiguration();
        try {
            configuration.load(file);
            MatchmakingConfig loaded = readCurrent(configuration);
            writable = true;
            return loaded;
        } catch (IOException | InvalidConfigurationException | RuntimeException exception) {
            warn("无法读取 matchmaking.yml: " + exception.getMessage());
            throw new IllegalStateException("Cannot read matchmaking.yml; original file preserved", exception);
        }
    }

    public boolean save(MatchmakingConfig config) {
        if (config == null || !writable) {
            return false;
        }
        YamlConfiguration configuration = new YamlConfiguration();
        configuration.set("version", FORMAT_VERSION);
        configuration.set("wait-template-world", config.waitTemplateWorld());
        writeLocation(configuration, "wait-lobby", config.waitLobby(), config.waitLobbyWorld());
        writeLocation(configuration, "return", config.returnPoint(), config.returnWorld());
        configuration.set("second-wait-seconds", config.secondWaitSeconds());
        configuration.createSection("maps");
        for (MatchMapDefinition map : config.maps()) {
            String prefix = "maps." + map.storageKey();
            configuration.set(prefix + ".template-world", map.templateWorld());
            configuration.set(prefix + ".enabled", map.enabled());
            writeMapLocation(configuration, prefix + ".lobby", map.lobby(), map.templateWorld());
            writeMapLocation(configuration, prefix + ".spawn", map.spawn(), map.templateWorld());
            writeMapLocation(configuration, prefix + ".pos1", map.pos1(), map.templateWorld());
            writeMapLocation(configuration, prefix + ".pos2", map.pos2(), map.templateWorld());
        }
        try {
            file.getParentFile().mkdirs();
            configuration.save(file);
            return true;
        } catch (IOException | RuntimeException exception) {
            warn("无法写入 matchmaking.yml: " + exception.getMessage());
            return false;
        }
    }

    private MatchmakingConfig readCurrent(ConfigurationSection section) {
        MatchmakingConfig config = new MatchmakingConfig();
        config.setWaitTemplateWorld(section.getString("wait-template-world"));
        readLocation(section, "wait-lobby", config::setWaitLobbyData);
        readLocation(section, "return", config::setReturnPointData);
        config.setSecondWaitSeconds(Math.max(0, section.getInt("second-wait-seconds", 5)));
        readMaps(section.getConfigurationSection("maps"), config);
        return config;
    }

    private static void readMaps(ConfigurationSection maps, MatchmakingConfig config) {
        if (maps == null) {
            return;
        }
        for (String mapName : maps.getKeys(false)) {
            ConfigurationSection mapSection = maps.getConfigurationSection(mapName);
            if (mapSection == null) {
                continue;
            }
            MatchMapDefinition map = new MatchMapDefinition(mapName, mapSection.getString("template-world"));
            map.setEnabled(mapSection.getBoolean("enabled", true));
            readMapLocation(mapSection, "lobby", map::setLobbyData);
            readMapLocation(mapSection, "spawn", map::setSpawnData);
            readMapLocation(mapSection, "pos1", map::setPos1Data);
            readMapLocation(mapSection, "pos2", map::setPos2Data);
            config.addMap(map);
        }
    }

    private static void readLocation(
            ConfigurationSection parent, String key, java.util.function.BiConsumer<String, LocationData> consumer) {
        ConfigurationSection section = parent.getConfigurationSection(key);
        LocationData data = readLocationData(section);
        String world = section == null ? null : section.getString("world");
        if (data != null && world != null && !world.isBlank()) {
            consumer.accept(world, data);
        }
    }

    private static void readMapLocation(
            ConfigurationSection parent, String key, java.util.function.Consumer<LocationData> consumer) {
        LocationData data = readLocationData(parent.getConfigurationSection(key));
        if (data != null) {
            consumer.accept(data);
        }
    }

    private static LocationData readLocationData(ConfigurationSection section) {
        if (section == null || !section.contains("x") || !section.contains("y") || !section.contains("z")) {
            return null;
        }
        return new LocationData(
                section.getDouble("x"),
                section.getDouble("y"),
                section.getDouble("z"),
                (float) section.getDouble("yaw", 0.0),
                (float) section.getDouble("pitch", 0.0)
        );
    }

    private static void writeLocation(
            YamlConfiguration configuration, String path, LocationData location, String world) {
        if (location == null || world == null || world.isBlank()) {
            configuration.set(path, null);
            return;
        }
        configuration.set(path + ".world", world);
        writeMapLocation(configuration, path, location, world);
    }

    private static void writeMapLocation(
            YamlConfiguration configuration, String path, LocationData location, String world) {
        if (location == null) {
            configuration.set(path, null);
            return;
        }
        configuration.set(path + ".x", location.x());
        configuration.set(path + ".y", location.y());
        configuration.set(path + ".z", location.z());
        configuration.set(path + ".yaw", location.yaw());
        configuration.set(path + ".pitch", location.pitch());
        configuration.set(path + ".world", world);
    }

    private void warn(String message) {
        if (logger != null) {
            logger.warning(message);
        }
    }
}
