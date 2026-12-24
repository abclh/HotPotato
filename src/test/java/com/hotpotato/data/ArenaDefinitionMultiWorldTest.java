package com.hotpotato.data;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaDefinitionMultiWorldTest {
    @Test
    void lobbyAndReturnCanUseOtherWorldsWhileGameAreaStaysTogether() {
        World lobby = world("hotpotato-lobby");
        World returnWorld = world("main-spawn");
        World game = world("hotpotato-game");
        World otherGame = world("other-game");
        Server server = server(Map.of(
                lobby.getName(), lobby,
                returnWorld.getName(), returnWorld,
                game.getName(), game
        ));
        ArenaDefinition definition = new ArenaDefinition("nuke");

        definition.setLobby(location(lobby));
        definition.setReturnPoint(location(returnWorld));
        definition.setSpawn(location(game));
        definition.setPos1(location(game));
        definition.setPos2(location(game));

        assertTrue(definition.isReady(server));
        assertEquals("hotpotato-lobby", definition.lobby(server).getWorld().getName());
        assertEquals("main-spawn", definition.returnPoint(server).getWorld().getName());
        assertEquals("hotpotato-game", definition.spawn(server).getWorld().getName());
        assertThrows(IllegalArgumentException.class, () -> definition.setPos2(location(otherGame)));
    }

    @Test
    void writesSeparateLobbyAndReturnWorldsAndReadsThemBack() {
        World lobby = world("hotpotato-lobby");
        World returnWorld = world("main-spawn");
        World game = world("hotpotato-game");
        Server server = server(Map.of(
                lobby.getName(), lobby,
                returnWorld.getName(), returnWorld,
                game.getName(), game
        ));
        ArenaDefinition definition = new ArenaDefinition("nuke");
        definition.setLobby(location(lobby));
        definition.setReturnPoint(location(returnWorld));
        definition.setSpawn(location(game));
        definition.setPos1(location(game));
        definition.setPos2(location(game));

        YamlConfiguration configuration = new YamlConfiguration();
        definition.write(configuration.createSection("arena"));
        ArenaDefinition loaded = ArenaDefinition.fromConfig("nuke", configuration.getConfigurationSection("arena"));

        assertEquals("hotpotato-lobby", loaded.lobby(server).getWorld().getName());
        assertEquals("main-spawn", loaded.returnPoint(server).getWorld().getName());
        assertEquals("hotpotato-game", loaded.spawn(server).getWorld().getName());
    }

    @Test
    void missingLobbyAndReturnWorldsDoNotFallBackToGameWorld() {
        World game = world("game");
        Server server = server(Map.of(game.getName(), game));
        ArenaDefinition definition = new ArenaDefinition("arena");
        definition.setLobby(location(game));
        definition.setReturnPoint(location(game));
        definition.setSpawn(location(game));
        definition.setPos1(location(game));
        definition.setPos2(location(game));

        var section = new YamlConfiguration().createSection("arena");
        definition.write(section);
        section.set("lobby-world", null);
        section.set("return-world", null);
        section.set("return.world", game.getName());

        ArenaDefinition loaded = ArenaDefinition.fromConfig("arena", section);
        assertFalse(loaded.isReady(server));
        assertNull(loaded.lobby(server));
        assertNull(loaded.returnPoint(server));
        assertEquals("game", loaded.spawn(server).getWorld().getName());
    }

    private static Location location(World world) {
        return new Location(world, 10.5, 64.0, -3.25);
    }

    private static World world(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> method.getName().equals("getName") ? name : defaultValue(method.getReturnType())
        );
    }

    private static Server server(Map<String, World> worlds) {
        return (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, args) -> method.getName().equals("getWorld") && args.length == 1 && args[0] instanceof String name
                        ? worlds.get(name)
                        : defaultValue(method.getReturnType())
        );
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == float.class || type == double.class) {
            return 0.0;
        }
        return 0;
    }
}
