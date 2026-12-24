package com.hotpotato.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageServiceTest {
    @Test
    void mergeDefaultsAddsMissingKeysAndPreservesCustomValues(@TempDir Path dataFolder)
            throws Exception {
        byte[] defaults = """
                game-start: \"<green>游戏开始</green>\"
                spectate-eliminated: \"<red>你已淘汰</red>\"
                help:
                  lines:
                    - \"默认帮助\"
                """.getBytes(StandardCharsets.UTF_8);

        MessageService first = new MessageService(dataFolder.toFile());
        assertTrue(first.mergeDefaults(new ByteArrayInputStream(defaults)));
        assertEquals("<green>游戏开始</green>", first.raw("game-start"));

        Files.writeString(dataFolder.resolve("messages.yml"), """
                game-start: \"自定义开局提示\"
                help:
                  lines:
                    - \"我的帮助\"
                """, StandardCharsets.UTF_8);

        MessageService reloaded = new MessageService(dataFolder.toFile());
        assertTrue(reloaded.mergeDefaults(new ByteArrayInputStream(defaults)));
        assertEquals("自定义开局提示", reloaded.raw("game-start"));
        assertEquals("<red>你已淘汰</red>", reloaded.raw("spectate-eliminated"));
        assertEquals("我的帮助", reloaded.list("help.lines").getFirst());
        assertFalse(reloaded.mergeDefaults(new ByteArrayInputStream(defaults)));
    }

    @Test
    void mergeDefaultsPreservesScalarWhenDefaultIsSection(@TempDir Path dataFolder)
            throws Exception {
        Files.writeString(dataFolder.resolve("messages.yml"), """
                help: "我的自定义帮助"
                """, StandardCharsets.UTF_8);
        byte[] defaults = """
                help:
                  lines:
                    - "默认帮助"
                new-section:
                  value: "默认值"
                """.getBytes(StandardCharsets.UTF_8);

        MessageService service = new MessageService(dataFolder.toFile());
        assertTrue(service.mergeDefaults(new ByteArrayInputStream(defaults)));
        assertEquals("我的自定义帮助", service.raw("help"));
        assertEquals("默认值", service.raw("new-section.value"));
    }

    @Test
    void mergingDefaultsPreservesConfiguredSidebar(@TempDir Path dataFolder) throws Exception {
        String line = "人数 <white><players>/<minimum></white>";
        Files.writeString(dataFolder.resolve("messages.yml"), "sidebar:\n  waiting:\n    - '" + line + "'\n");
        MessageService service = new MessageService(dataFolder.toFile());
        String defaults = "sidebar:\n  waiting:\n    - '当前人数'\n  title: '标题'\n";
        assertTrue(service.mergeDefaults(new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8))));
        assertEquals(line, service.list("sidebar.waiting").getFirst());
        assertEquals("标题", service.raw("sidebar.title"));
    }

    @Test
    void mergingDefaultsPreservesConfiguredPrefix(@TempDir Path dataFolder) throws Exception {
        String prefix = "<gold>[HotPotato]</gold> ";
        Files.writeString(dataFolder.resolve("messages.yml"), "prefix: '" + prefix + "'\n");
        MessageService service = new MessageService(dataFolder.toFile());
        String defaults = "prefix: '自定义前缀'\ngame-start: '开始'\n";
        assertTrue(service.mergeDefaults(new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8))));
        service.load();
        assertEquals(prefix, service.raw("prefix"));
    }

    @Test
    void templateContinuationUsesMessageServiceOutputWithoutPrefix(@TempDir Path dataFolder) {
        MessageService service = new MessageService(dataFolder.toFile());
        AtomicReference<Component> received = new AtomicReference<>();
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> {
                    if ("sendMessage".equals(method.getName())
                            && args != null && args.length == 1 && args[0] instanceof Component component) {
                        received.set(component);
                    }
                    return defaultValue(method.getReturnType());
                });

        service.sendTemplateWithoutPrefix(sender, "<yellow><line></yellow>",
                Map.of("line", "帮助续行"));

        assertEquals("帮助续行", PlainTextComponentSerializer.plainText().serialize(received.get()));
    }

    @Test
    void malformedReloadPreservesTheFileAndLastLoadedMessages(@TempDir Path dataFolder)
            throws Exception {
        Path file = dataFolder.resolve("messages.yml");
        Files.writeString(file, "prefix: custom\n");
        MessageService service = new MessageService(dataFolder.toFile());
        service.load();
        String broken = "prefix: [unterminated\n";
        Files.writeString(file, broken);
        byte[] defaults = "prefix: default\nnew-key: value\n".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalStateException.class,
                () -> service.mergeDefaults(new ByteArrayInputStream(defaults)));
        assertEquals(broken, Files.readString(file));
        assertEquals("custom", service.raw("prefix"));

        Files.writeString(file, "prefix: corrected\n");
        assertTrue(service.mergeDefaults(new ByteArrayInputStream(defaults)));
        assertEquals("corrected", service.raw("prefix"));
        assertEquals("value", service.raw("new-key"));
    }

    @Test
    void malformedFirstLoadDoesNotReplaceCustomMessages(@TempDir Path dataFolder)
            throws Exception {
        Path file = dataFolder.resolve("messages.yml");
        String broken = "custom: [unterminated\n";
        Files.writeString(file, broken);
        MessageService service = new MessageService(dataFolder.toFile());
        assertThrows(IllegalStateException.class, service::load);
        assertEquals(broken, Files.readString(file));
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
