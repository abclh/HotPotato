package com.hotpotato.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class MessageService {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    private final File file;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private YamlConfiguration configuration;

    public MessageService(File dataFolder) {
        this.file = new File(dataFolder, "messages.yml");
    }

    public void load() {
        YamlConfiguration loaded = new YamlConfiguration();
        try {
            if (file.exists()) {
                loaded.load(file);
            }
        } catch (IOException | InvalidConfigurationException exception) {
            throw new IllegalStateException("Cannot read messages.yml; original file preserved", exception);
        }
        configuration = loaded;
    }

    /**
     * Merge missing keys from the bundled defaults without replacing any
     * existing user value, including values nested below a custom section.
     */
    public boolean mergeDefaults(InputStream defaultsStream) throws IOException {
        Objects.requireNonNull(defaultsStream, "defaultsStream");
        YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                new InputStreamReader(defaultsStream, StandardCharsets.UTF_8));
        // Reload the user's file before every merge so /hpl reload observes
        // edits made after plugin enable while still preserving those values.
        load();
        boolean changed = mergeSection(configuration, defaults);
        if (changed) {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            configuration.save(file);
        }
        return changed;
    }

    public Component component(String key, Map<String, ?> values) {
        return componentFromTemplate(raw(key), values);
    }

    public String legacy(String key, Map<String, ?> values) {
        return LEGACY.serialize(component(key, values));
    }

    public String legacyFromTemplate(String template, Map<String, ?> values) {
        return LEGACY.serialize(componentFromTemplate(template, values));
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, Map.of(), true);
    }

    public void send(CommandSender sender, String key, Map<String, ?> values) {
        send(sender, key, values, true);
    }

    public void sendWithoutPrefix(CommandSender sender, String key, Map<String, ?> values) {
        send(sender, key, values, false);
    }

    /** Sends an already loaded MiniMessage template without adding the prefix. */
    public void sendTemplateWithoutPrefix(
            CommandSender sender, String template, Map<String, ?> values) {
        sender.sendMessage(componentFromTemplate(template, values));
    }

    public String raw(String key) {
        if (configuration == null) {
            load();
        }
        return configuration.getString(key, key);
    }

    public List<String> list(String key) {
        if (configuration == null) {
            load();
        }
        return Collections.unmodifiableList(new ArrayList<>(configuration.getStringList(key)));
    }

    private void send(CommandSender sender, String key, Map<String, ?> values, boolean prefix) {
        Component message = component(key, values);
        if (prefix && !"prefix".equals(key)) {
            message = component("prefix", Map.of()).append(message);
        }
        sender.sendMessage(message);
    }

    private Component componentFromTemplate(String template, Map<String, ?> values) {
        Map<String, String> placeholders = new LinkedHashMap<>();
        values.forEach((name, value) -> placeholders.put(name, String.valueOf(value)));
        List<TagResolver> resolvers = new ArrayList<>();
        placeholders.forEach((name, value) -> resolvers.add(Placeholder.unparsed(name, value)));
        return miniMessage.deserialize(template, TagResolver.resolver(resolvers));
    }

    private static boolean mergeSection(
            ConfigurationSection target, ConfigurationSection defaults) {
        boolean changed = false;
        for (String key : defaults.getKeys(false)) {
            ConfigurationSection defaultSection = defaults.getConfigurationSection(key);
            if (target.contains(key)) {
                // An existing scalar is a user value, even when the bundled
                // default later becomes a section with the same key. Never
                // replace it; recurse only when both sides are sections.
                ConfigurationSection targetSection = target.getConfigurationSection(key);
                if (targetSection != null && defaultSection != null) {
                    changed |= mergeSection(targetSection, defaultSection);
                }
                continue;
            }
            if (defaultSection != null) {
                ConfigurationSection targetSection = target.createSection(key);
                changed = true;
                changed |= mergeSection(targetSection, defaultSection);
            } else {
                target.set(key, defaults.get(key));
                changed = true;
            }
        }
        return changed;
    }
}
