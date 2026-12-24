package com.hotpotato.matchmaking;

import com.hotpotato.data.LocationData;
import org.bukkit.Location;
import org.bukkit.World;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Objects;

/** A selectable game-map template for the global random matchmaking queue. */
public final class MatchMapDefinition {
    /** YAML-safe storage key, independent of the template world name. */
    private final String storageKey;
    private String templateWorld;
    private boolean enabled = true;
    private LocationData lobby;
    private LocationData spawn;
    private LocationData pos1;
    private LocationData pos2;

    public MatchMapDefinition(String name, String templateWorld) {
        this.storageKey = safeStorageKey(Objects.requireNonNull(name, "name"));
        this.templateWorld = templateWorld;
    }

    public String storageKey() {
        return storageKey;
    }

    public String templateWorld() {
        return templateWorld;
    }

    public void setTemplateWorld(String templateWorld) {
        this.templateWorld = templateWorld;
    }

    public boolean enabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public LocationData lobby() {
        return lobby;
    }

    public LocationData spawn() {
        return spawn;
    }

    public LocationData pos1() {
        return pos1;
    }

    public LocationData pos2() {
        return pos2;
    }

    public void setLobby(Location location) {
        lobby = setLocation(location);
    }

    public void setLobbyData(LocationData data) {
        lobby = data;
    }

    public void setSpawn(Location location) {
        spawn = setLocation(location);
    }

    public void setSpawnData(LocationData data) {
        spawn = data;
    }

    public void setPos1(Location location) {
        pos1 = setLocation(location);
    }

    public void setPos1Data(LocationData data) {
        pos1 = data;
    }

    public void setPos2(Location location) {
        pos2 = setLocation(location);
    }

    public void setPos2Data(LocationData data) {
        pos2 = data;
    }

    public Location lobby(World world) {
        return resolve(world, lobby);
    }

    public Location spawn(World world) {
        return resolve(world, spawn);
    }

    public Location pos1(World world) {
        return resolve(world, pos1);
    }

    public Location pos2(World world) {
        return resolve(world, pos2);
    }

    public String geometryError(boolean height) {
        if (!isReady()) return "缺少位置";
        double dx = Math.abs(pos1.x() - pos2.x());
        double dy = Math.abs(pos1.y() - pos2.y());
        double dz = Math.abs(pos1.z() - pos2.z());
        if (!Double.isFinite(dx + dy + dz) || dx < 1 || dz < 1 || (height && dy < 2)) {
            return "边界范围不足";
        }
        if (!inside(spawn.x(), pos1.x(), pos2.x()) || !inside(spawn.z(), pos1.z(), pos2.z())
                || (height && !inside(spawn.y(), pos1.y(), pos2.y()))) return "出生点在边界外";
        return null;
    }

    private static boolean inside(double value, double a, double b) {
        return value >= Math.min(a, b) && value <= Math.max(a, b);
    }

    public boolean isReady() {
        return templateWorld != null && !templateWorld.isBlank()
                && lobby != null
                && spawn != null
                && pos1 != null
                && pos2 != null;
    }

    /** Creates a deterministic YAML-safe key for a newly registered canonical template world. */
    public static String storageKeyForTemplateWorld(String templateWorld) {
        return "world_" + HexFormat.of().formatHex(
                Objects.requireNonNull(templateWorld, "templateWorld").getBytes(StandardCharsets.UTF_8));
    }

    private LocationData setLocation(Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("map location world must not be null");
        }
        if (templateWorld == null || templateWorld.isBlank()) {
            templateWorld = location.getWorld().getName();
        }
        if (!templateWorld.equals(location.getWorld().getName())) {
            throw new IllegalArgumentException("map locations must use the template world");
        }
        return LocationData.from(location);
    }

    private static Location resolve(World world, LocationData data) {
        return data == null || world == null
                ? null
                : new Location(world, data.x(), data.y(), data.z(), data.yaw(), data.pitch());
    }

    private static String safeStorageKey(String value) {
        // Preserve safe keys so repeated saves never re-encode them.
        if (value.matches("[A-Za-z0-9_-]+")) {
            return value;
        }
        return "key_" + HexFormat.of().formatHex(value.getBytes(StandardCharsets.UTF_8));
    }
}
