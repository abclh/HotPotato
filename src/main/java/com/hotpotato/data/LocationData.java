package com.hotpotato.data;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;

/** 动态地图与等待位置使用的位置数据。 */
public record LocationData(double x, double y, double z, float yaw, float pitch) {
    public static LocationData from(Location location) {
        return new LocationData(location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch());
    }

    public Location resolve(Server server, String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return null;
        }
        World world = server.getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new Location(world, x, y, z, yaw, pitch);
    }
}
