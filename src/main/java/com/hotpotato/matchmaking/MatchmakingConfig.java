package com.hotpotato.matchmaking;

import com.hotpotato.data.LocationData;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Persistent configuration for the one global random-map matchmaking queue. */
public final class MatchmakingConfig {
    private String waitTemplateWorld;
    private String waitLobbyWorld;
    private LocationData waitLobby;
    private String returnWorld;
    private LocationData returnPoint;
    private int secondWaitSeconds = 5;
    private final Map<String, MatchMapDefinition> maps = new LinkedHashMap<>();

    public String waitTemplateWorld() {
        return waitTemplateWorld;
    }

    public void setWaitTemplateWorld(String world) {
        waitTemplateWorld = world;
    }

    public String waitLobbyWorld() {
        return waitLobbyWorld;
    }

    public LocationData waitLobby() {
        return waitLobby;
    }

    public void setWaitLobby(Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("wait lobby world must not be null");
        }
        waitLobbyWorld = location.getWorld().getName();
        waitLobby = LocationData.from(location);
    }

    public void setWaitLobbyData(String world, LocationData data) {
        waitLobbyWorld = world;
        waitLobby = data;
    }

    public String returnWorld() {
        return returnWorld;
    }

    public LocationData returnPoint() {
        return returnPoint;
    }

    public void setReturnPoint(Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("return world must not be null");
        }
        returnWorld = location.getWorld().getName();
        returnPoint = LocationData.from(location);
    }

    public void setReturnPointData(String world, LocationData data) {
        returnWorld = world;
        returnPoint = data;
    }

    public int secondWaitSeconds() {
        return secondWaitSeconds;
    }

    public void setSecondWaitSeconds(int seconds) {
        secondWaitSeconds = Math.max(0, seconds);
    }

    public Collection<MatchMapDefinition> maps() {
        return maps.values();
    }

    public MatchMapDefinition map(String mapName) {
        return mapName == null ? null : maps.get(normalize(mapName));
    }

    /** Finds a map by its canonical managed template-world name. */
    public MatchMapDefinition mapByTemplateWorld(String templateWorld) {
        if (templateWorld == null || templateWorld.isBlank()) {
            return null;
        }
        return maps.values().stream()
                .filter(map -> templateWorld.equals(map.templateWorld()))
                .findFirst()
                .orElse(null);
    }

    public boolean addMap(MatchMapDefinition map) {
        return map != null && maps.putIfAbsent(normalize(map.storageKey()), map) == null;
    }

    /** Registers a new map using its canonical template world as the user-facing identity. */
    public boolean addMapForTemplateWorld(String templateWorld) {
        if (templateWorld == null || templateWorld.isBlank() || mapByTemplateWorld(templateWorld) != null) {
            return false;
        }
        String baseKey = MatchMapDefinition.storageKeyForTemplateWorld(templateWorld);
        String storageKey = baseKey;
        int collision = 2;
        while (maps.containsKey(normalize(storageKey))) {
            storageKey = baseKey + "_" + collision++;
        }
        return addMap(new MatchMapDefinition(storageKey, templateWorld));
    }

    public MatchMapDefinition removeMap(String mapName) {
        return mapName == null ? null : maps.remove(normalize(mapName));
    }

    public boolean isReady(Server server) {
        if (waitTemplateWorld == null || waitTemplateWorld.isBlank()
                || waitLobbyWorld == null || waitLobby == null
                || !waitTemplateWorld.equals(waitLobbyWorld)
                || returnWorld == null || returnPoint == null
                || server.getWorld(waitTemplateWorld) == null
                || server.getWorld(returnWorld) == null) {
            return false;
        }
        return maps.values().stream().anyMatch(MatchMapDefinition::isReady);
    }

    public Location waitLobby(Server server) {
        return waitLobby == null ? null : waitLobby.resolve(server, waitLobbyWorld);
    }

    /** Resolves the authored coordinates in a cloned waiting-room world. */
    public Location waitLobby(World clonedWorld) {
        return waitLobby == null || clonedWorld == null
                ? null
                : new Location(clonedWorld, waitLobby.x(), waitLobby.y(), waitLobby.z(), waitLobby.yaw(), waitLobby.pitch());
    }

    public Location returnPoint(Server server) {
        return returnPoint == null ? null : returnPoint.resolve(server, returnWorld);
    }

    private static String normalize(String value) {
        return value.toLowerCase(java.util.Locale.ROOT);
    }
}
