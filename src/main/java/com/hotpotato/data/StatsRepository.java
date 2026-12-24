package com.hotpotato.data;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

public final class StatsRepository {
    private final File file;
    private final File defaultResourceSource;
    private YamlConfiguration configuration;

    public StatsRepository(File dataFolder, File defaultResourceSource) {
        this.file = new File(dataFolder, "stats.yml");
        this.defaultResourceSource = defaultResourceSource;
    }

    public void load() {
        ensureFile();
        configuration = YamlConfiguration.loadConfiguration(file);
    }

    public PlayerStats get(UUID uuid) {
        ensureLoaded();
        String path = "players." + uuid;
        return new PlayerStats(
                configuration.getInt(path + ".wins", 0),
                configuration.getInt(path + ".losses", 0),
                configuration.getInt(path + ".games", 0)
        );
    }

    /** UUID 仅用作存储键。没有可展示的玩家名称时返回 {@code null}。 */
    public String name(UUID uuid) {
        ensureLoaded();
        String name = configuration.getString("players." + uuid + ".name");
        return PlayerNamePolicy.usableName(uuid, name);
    }

    public UUID findByName(String name) {
        ensureLoaded();
        ConfigurationSection players = configuration.getConfigurationSection("players");
        if (players == null || name == null) {
            return null;
        }
        for (String key : players.getKeys(false)) {
            UUID uuid;
            try {
                uuid = UUID.fromString(key);
            } catch (IllegalArgumentException ignored) {
                // 忽略损坏的统计键，继续查找其他玩家。
                continue;
            }
            if (name.equalsIgnoreCase(this.name(uuid))) {
                return uuid;
            }
        }
        return null;
    }

    public void recordWin(UUID uuid) {
        update(uuid, null, true);
    }

    public void recordWin(UUID uuid, String name) {
        update(uuid, name, true);
    }

    public void recordLoss(UUID uuid) {
        update(uuid, null, false);
    }

    public void recordLoss(UUID uuid, String name) {
        update(uuid, name, false);
    }

    public void save() {
        ensureLoaded();
        try {
            configuration.save(file);
        } catch (IOException exception) {
            throw new IllegalStateException("无法保存 stats.yml", exception);
        }
    }

    private void update(UUID uuid, String name, boolean win) {
        ensureLoaded();
        String path = "players." + uuid;
        int wins = configuration.getInt(path + ".wins", 0);
        int losses = configuration.getInt(path + ".losses", 0);
        int games = configuration.getInt(path + ".games", 0);
        String usableName = PlayerNamePolicy.usableName(uuid, name);
        String existingName = configuration.getString(path + ".name");
        if (usableName != null) {
            configuration.set(path + ".name", usableName);
        } else if (existingName != null && existingName.trim().equalsIgnoreCase(uuid.toString())) {
            configuration.set(path + ".name", null);
        }
        configuration.set(path + ".wins", wins + (win ? 1 : 0));
        configuration.set(path + ".losses", losses + (win ? 0 : 1));
        configuration.set(path + ".games", games + 1);
    }

    private void ensureLoaded() {
        if (configuration == null) {
            load();
        }
    }

    private void ensureFile() {
        if (file.exists()) {
            return;
        }
        try {
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }
            if (defaultResourceSource != null) {
                java.nio.file.Files.copy(defaultResourceSource.toPath(), file.toPath());
            } else {
                file.createNewFile();
            }
        } catch (IOException exception) {
            throw new IllegalStateException("无法创建 stats.yml", exception);
        }
    }
}
