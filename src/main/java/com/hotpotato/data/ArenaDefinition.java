package com.hotpotato.data;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Objects;

public final class ArenaDefinition {
    private final String name;
    /** 游戏出生点与边界共用的世界。 */
    private String worldName;
    /** 等待点和结算返回点允许位于游戏世界以外。 */
    private String lobbyWorldName;
    private String returnWorldName;
    private LocationData lobby;
    private LocationData returnPoint;
    private LocationData spawn;
    private LocationData pos1;
    private LocationData pos2;

    public ArenaDefinition(String name) {
        this.name = Objects.requireNonNull(name, "name");
    }

    public ArenaDefinition copy() {
        ArenaDefinition copy = new ArenaDefinition(name);
        copy.worldName = worldName;
        copy.lobbyWorldName = lobbyWorldName;
        copy.returnWorldName = returnWorldName;
        copy.lobby = lobby;
        copy.returnPoint = returnPoint;
        copy.spawn = spawn;
        copy.pos1 = pos1;
        copy.pos2 = pos2;
        return copy;
    }

    public static ArenaDefinition fromConfig(String name, ConfigurationSection section) {
        ArenaDefinition definition = new ArenaDefinition(name);
        definition.worldName = section.getString("world");
        definition.lobbyWorldName = section.getString("lobby-world");
        definition.returnWorldName = section.getString("return-world");
        definition.lobby = readLocation(section.getConfigurationSection("lobby"));
        definition.returnPoint = readLocation(section.getConfigurationSection("return"));
        definition.spawn = readLocation(section.getConfigurationSection("spawn"));
        definition.pos1 = readLocation(section.getConfigurationSection("pos1"));
        definition.pos2 = readLocation(section.getConfigurationSection("pos2"));
        return definition;
    }

    public String name() {
        return name;
    }

    public String worldName() {
        return worldName;
    }

    public LocationData lobby() {
        return lobby;
    }

    public LocationData returnPoint() {
        return returnPoint;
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
        lobbyWorldName = locationWorldName(location);
        lobby = LocationData.from(location);
    }

    public void setReturnPoint(Location location) {
        returnWorldName = locationWorldName(location);
        returnPoint = LocationData.from(location);
    }

    public void setSpawn(Location location) {
        setGameWorld(location);
        spawn = LocationData.from(location);
    }

    public void setPos1(Location location) {
        setGameWorld(location);
        pos1 = LocationData.from(location);
    }

    public void setPos2(Location location) {
        setGameWorld(location);
        pos2 = LocationData.from(location);
    }

    public boolean hasAllSettings() {
        return worldName != null && !worldName.isBlank()
                && lobbyWorldName != null && !lobbyWorldName.isBlank()
                && returnWorldName != null && !returnWorldName.isBlank()
                && lobby != null
                && returnPoint != null
                && spawn != null
                && pos1 != null
                && pos2 != null;
    }

    public boolean isReady(Server server) {
        return hasAllSettings()
                && server.getWorld(worldName) != null
                && server.getWorld(lobbyWorldName) != null
                && server.getWorld(returnWorldName) != null;
    }

    public Location lobby(Server server) {
        return lobby == null ? null : lobby.resolve(server, lobbyWorldName);
    }

    public Location returnPoint(Server server) {
        return returnPoint == null ? null : returnPoint.resolve(server, returnWorldName);
    }

    public Location spawn(Server server) {
        return spawn == null ? null : spawn.resolve(server, worldName);
    }

    public boolean contains(Location location) {
        return contains(location, true);
    }

    public boolean contains(Location location, boolean height) {
        if (location == null || worldName == null || !worldName.equals(location.getWorld() == null ? null : location.getWorld().getName())) {
            return false;
        }
        if (pos1 == null || pos2 == null) {
            return true;
        }
        double minX = Math.min(pos1.x(), pos2.x());
        double maxX = Math.max(pos1.x(), pos2.x());
        double minY = Math.min(pos1.y(), pos2.y());
        double maxY = Math.max(pos1.y(), pos2.y());
        double minZ = Math.min(pos1.z(), pos2.z());
        double maxZ = Math.max(pos1.z(), pos2.z());
        return location.getX() >= minX && location.getX() <= maxX
                && (!height || (location.getY() >= minY && location.getY() <= maxY))
                && location.getZ() >= minZ && location.getZ() <= maxZ;
    }

    public void write(ConfigurationSection section) {
        section.set("world", worldName);
        section.set("lobby-world", lobbyWorldName);
        section.set("return-world", returnWorldName);
        writeLocation(section, "lobby", lobby);
        writeLocation(section, "return", returnPoint);
        writeLocation(section, "spawn", spawn);
        writeLocation(section, "pos1", pos1);
        writeLocation(section, "pos2", pos2);
    }

    private void setGameWorld(Location location) {
        String locationWorldName = locationWorldName(location);
        if (worldName != null && !worldName.equals(locationWorldName)) {
            throw new IllegalArgumentException("game spawn and boundary positions must be in the same world");
        }
        worldName = locationWorldName;
    }

    private static String locationWorldName(Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("location world must not be null");
        }
        return location.getWorld().getName();
    }

    private static LocationData readLocation(ConfigurationSection section) {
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

    private static void writeLocation(ConfigurationSection parent, String key, LocationData location) {
        if (location == null) {
            parent.set(key, null);
            return;
        }
        ConfigurationSection section = parent.createSection(key);
        section.set("x", location.x());
        section.set("y", location.y());
        section.set("z", location.z());
        section.set("yaw", location.yaw());
        section.set("pitch", location.pitch());
    }
}
