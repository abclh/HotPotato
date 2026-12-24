package com.hotpotato.matchmaking;

import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import java.util.logging.Logger;

/** Only a successful clone with the same world UUID can be reclaimed. */
final class InstanceRegistry {
    private final File file;
    private final Logger logger;
    private final YamlConfiguration data = new YamlConfiguration();
    private boolean available = true;

    InstanceRegistry(File folder, Logger logger) {
        this.file = new File(folder, "instances.yml");
        this.logger = logger;
        if (file.exists()) {
            try {
                data.load(file);
            } catch (Exception error) {
                available = false;
                logger.severe("无法读取副本登记，暂停创建和删除副本 " + error);
            }
        }
    }

    boolean available() { return available; }

    boolean owns(String name, UUID uid) {
        return available && uid != null && name.matches("hpl_(wait|game_[A-Za-z0-9_-]+)_[0-9]+")
                && uid.toString().equals(data.getString("instances." + name + ".uuid"));
    }

    boolean register(String name, UUID uid, String template) {
        if (!available) return false;
        String path = "instances." + name;
        data.set(path + ".uuid", uid.toString());
        data.set(path + ".template", template);
        data.set(path + ".created-at", System.currentTimeMillis());
        if (save()) return true;
        data.set(path, null);
        return false;
    }

    void forget(String name) {
        data.set("instances." + name, null);
        save();
    }

    private boolean save() {
        try {
            Path temp = Files.createTempFile(file.getParentFile().toPath(), "instances-", ".tmp");
            try {
                data.save(temp.toFile());
                try {
                    Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            return true;
        } catch (IOException | RuntimeException error) {
            logger.severe("副本登记写入失败 " + error);
            return false;
        }
    }
}
