package com.hotpotato.player;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * 跨插件生命周期保存待恢复玩家状态。
 *
 * <p>文件只保存 YAML 标量、位置坐标和 ItemStack 的标准序列化数据；不会保存
 * Player、Scoreboard 或其他 Bukkit 运行时对象。写入采用临时文件加替换，避免
 * 插件关闭时半写入文件破坏已有恢复数据。</p>
 */
public final class PendingRestoreRepository {
    private static final int FORMAT_VERSION = 1;

    private final File file;
    private final Logger logger;
    private final Map<UUID, StoredRestore> entries = new LinkedHashMap<>();
    private final Map<UUID, String> persistedKeys = new LinkedHashMap<>();
    private final Set<String> removedKeys = new LinkedHashSet<>();
    private final Set<UUID> unreadable = new LinkedHashSet<>();
    private boolean loaded;
    private boolean loadFailed;

    public PendingRestoreRepository(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "pending-restores.yml");
        this.logger = logger;
    }

    /** 在主线程启动阶段调用；单个损坏条目不会阻止插件启动。 */
    public void load(Server server) {
        if (loaded) {
            return;
        }
        loaded = true;
        if (!file.exists()) {
            return;
        }

        YamlConfiguration configuration = new YamlConfiguration();
        try {
            configuration.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException exception) {
            loadFailed = true;
            warn("无法读取 pending-restores.yml，保留原文件并暂停持久化恢复: " + exception.getMessage());
            return;
        }

        ConfigurationSection restores = configuration.getConfigurationSection("restores");
        if (restores == null) {
            return;
        }
        for (String key : restores.getKeys(false)) {
            loadEntry(restores, key, server);
        }
    }

    /** 返回指定竞技场的待恢复请求；返回值只包含内存中的 Bukkit 对象，不写回文件。 */
    public Map<UUID, RestoreRequest> forArena(String arenaName) {
        Map<UUID, RestoreRequest> result = new LinkedHashMap<>();
        for (Map.Entry<UUID, StoredRestore> entry : entries.entrySet()) {
            if (entry.getValue().arena().equalsIgnoreCase(arenaName)) {
                result.put(entry.getKey(), entry.getValue().request());
            }
        }
        return result;
    }

    /** Returns restore requests owned by any dynamic instance with a prefix. */
    public Map<UUID, RestoreRequest> forArenaPrefix(String prefix) {
        Map<UUID, RestoreRequest> result = new LinkedHashMap<>();
        if (prefix == null) {
            return result;
        }
        for (Map.Entry<UUID, StoredRestore> entry : entries.entrySet()) {
            if (entry.getValue().arena().startsWith(prefix)) {
                result.put(entry.getKey(), entry.getValue().request());
            }
        }
        return result;
    }

    public boolean safeToClean() {
        return loaded && !loadFailed && unreadable.isEmpty();
    }

    public boolean checkpoint(String owner, Map<UUID, PlayerSnapshot> snapshots, Location destination) {
        ensureLoadedForMutation();
        if (loadFailed || snapshots.keySet().stream().anyMatch(unreadable::contains)) return false;
        Map<UUID, StoredRestore> previous = new LinkedHashMap<>(entries);
        snapshots.forEach((uuid, snapshot) -> entries.put(uuid, new StoredRestore(owner,
                new RestoreRequest(snapshot, destination == null ? snapshot.location() : destination))));
        if (save()) return true;
        entries.clear();
        entries.putAll(previous);
        return false;
    }

    public boolean hasArena(String arenaName) {
        if (arenaName == null) {
            return false;
        }
        return entries.values().stream().anyMatch(entry -> entry.arena().equalsIgnoreCase(arenaName));
    }

    /** 记录新的待恢复请求；保存失败时请求仍保留在内存中，关闭阶段会再次尝试。 */
    public boolean put(String arenaName, RestoreRequest request) {
        if (arenaName == null || arenaName.isBlank() || request == null || request.snapshot() == null) {
            warn("拒绝保存无效的玩家恢复请求");
            return false;
        }
        ensureLoadedForMutation();
        UUID uuid = request.snapshot().uuid();
        String key = uuid.toString();
        String oldKey = persistedKeys.put(uuid, key);
        if (oldKey != null && !oldKey.equals(key)) {
            removedKeys.add(oldKey);
        }
        entries.put(uuid, new StoredRestore(arenaName, request));
        return save();
    }

    /** 恢复成功后删除对应持久化记录。写入失败时还原内存记录，保留恢复资格。 */
    public boolean remove(UUID uuid) {
        if (uuid == null) {
            return true;
        }
        ensureLoadedForMutation();
        StoredRestore previous = entries.remove(uuid);
        String persistedKey = persistedKeys.remove(uuid);
        if (persistedKey == null) {
            return true;
        }
        removedKeys.add(persistedKey);
        if (save()) return true;
        removedKeys.remove(persistedKey);
        persistedKeys.put(uuid, persistedKey);
        if (previous != null) entries.put(uuid, previous);
        return false;
    }

    /** 插件关闭时调用，重试此前失败的持久化操作。 */
    public boolean save() {
        try {
            return saveEntries();
        } catch (RuntimeException error) {
            warn("恢复记录序列化失败 " + error);
            return false;
        }
    }

    private boolean saveEntries() {
        if (!loaded || loadFailed) {
            return false;
        }
        if (entries.isEmpty() && removedKeys.isEmpty() && !file.exists()) {
            return true;
        }

        YamlConfiguration configuration = new YamlConfiguration();
        if (file.exists()) {
            try {
                configuration.load(file);
            } catch (IOException | InvalidConfigurationException | RuntimeException exception) {
                warn("无法更新 pending-restores.yml，保留原文件: " + exception.getMessage());
                return false;
            }
        }
        configuration.set("version", FORMAT_VERSION);
        ConfigurationSection restores = configuration.getConfigurationSection("restores");
        if (restores == null) {
            restores = configuration.createSection("restores");
        }

        for (String key : removedKeys) {
            configuration.set("restores." + key, null);
        }
        for (Map.Entry<UUID, StoredRestore> entry : entries.entrySet()) {
            String key = entry.getKey().toString();
            configuration.set("restores." + key, null);
            ConfigurationSection record = restores.createSection(key);
            StoredRestore stored = entry.getValue();
            record.set("arena", stored.arena());
            ConfigurationSection snapshot = record.createSection("snapshot");
            stored.request().snapshot().writeTo(snapshot);
            Location destination = stored.request().destination();
            if (destination != null) {
                PlayerSnapshot.writeLocation(record.createSection("destination"), destination);
            }
        }

        if (!writeAtomically(configuration)) {
            return false;
        }
        removedKeys.clear();
        for (UUID uuid : entries.keySet()) {
            persistedKeys.put(uuid, uuid.toString());
        }
        return true;
    }

    private void loadEntry(ConfigurationSection restores, String key, Server server) {
        UUID uuid;
        try {
            uuid = UUID.fromString(key);
        } catch (IllegalArgumentException exception) {
            warn("忽略 pending-restores.yml 中无效的 UUID 条目: " + key);
            return;
        }

        try {
            ConfigurationSection record = restores.getConfigurationSection(key);
            if (record == null) {
                throw invalid("record");
            }
            String arena = record.getString("arena");
            if (arena == null || arena.isBlank()) {
                throw invalid("arena");
            }
            ConfigurationSection snapshotSection = record.getConfigurationSection("snapshot");
            if (snapshotSection == null) {
                throw invalid("snapshot");
            }
            PlayerSnapshot snapshot = PlayerSnapshot.readFrom(uuid, snapshotSection, server);
            Location destination = PlayerSnapshot.readLocation(record.getConfigurationSection("destination"), server);
            entries.put(uuid, new StoredRestore(arena, new RestoreRequest(snapshot, destination)));
            persistedKeys.put(uuid, key);
        } catch (RuntimeException exception) {
            unreadable.add(uuid);
            warn("忽略 pending-restores.yml 中无效的玩家 " + uuid + " 条目: " + exception.getMessage());
        }
    }

    private boolean writeAtomically(YamlConfiguration configuration) {
        Path target = file.toPath().toAbsolutePath();
        Path parent = target.getParent();
        if (parent == null) {
            warn("无法确定 pending-restores.yml 的父目录");
            return false;
        }
        Path temporary = null;
        try {
            Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, "pending-restores-", ".tmp");
            configuration.save(temporary.toFile());
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException exception) {
            warn("无法写入 pending-restores.yml: " + exception.getMessage());
            return false;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // 写入失败时保留原文件；临时文件清理失败不应覆盖主要错误。
                }
            }
        }
    }

    private void ensureLoadedForMutation() {
        if (!loaded) {
            throw new IllegalStateException("PendingRestoreRepository 尚未加载");
        }
    }

    private IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException("无效字段: " + field);
    }

    private void warn(String message) {
        if (logger != null) {
            logger.warning(message);
        }
    }

    private record StoredRestore(String arena, RestoreRequest request) {
    }
}
