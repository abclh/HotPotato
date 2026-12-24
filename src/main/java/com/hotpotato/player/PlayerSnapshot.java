package com.hotpotato.player;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 开局前保存的玩家完整状态。该类只在主线程访问 Bukkit 对象。
 */
public final class PlayerSnapshot {
    private final UUID uuid;
    private final Location location;
    private final ItemStack[] storageContents;
    private final ItemStack[] armorContents;
    private final ItemStack offhand;
    private final GameMode gameMode;
    private final List<PotionEffect> potionEffects;
    private final double health;
    private final int foodLevel;
    private final float saturation;
    private final int level;
    private final float exp;
    private final int totalExperience;
    private final boolean allowFlight;
    private final boolean flying;
    private final int heldItemSlot;
    private final Location respawnLocation;
    private final int fireTicks;
    private final int freezeTicks;
    private final Scoreboard scoreboard;

    private PlayerSnapshot(
            UUID uuid,
            Location location,
            ItemStack[] storageContents,
            ItemStack[] armorContents,
            ItemStack offhand,
            GameMode gameMode,
            List<PotionEffect> potionEffects,
            double health,
            int foodLevel,
            float saturation,
            int level,
            float exp,
            int totalExperience,
            boolean allowFlight,
            boolean flying,
            int heldItemSlot,
            Location respawnLocation,
            int fireTicks,
            int freezeTicks,
            Scoreboard scoreboard
    ) {
        this.uuid = uuid;
        this.location = location.clone();
        this.storageContents = cloneItems(storageContents);
        this.armorContents = cloneItems(armorContents);
        this.offhand = offhand == null ? null : offhand.clone();
        this.gameMode = gameMode;
        this.potionEffects = List.copyOf(potionEffects);
        this.health = health;
        this.foodLevel = foodLevel;
        this.saturation = saturation;
        this.level = level;
        this.exp = exp;
        this.totalExperience = totalExperience;
        this.allowFlight = allowFlight;
        this.flying = flying;
        this.heldItemSlot = heldItemSlot;
        this.respawnLocation = respawnLocation == null ? null : respawnLocation.clone();
        this.fireTicks = fireTicks;
        this.freezeTicks = freezeTicks;
        this.scoreboard = scoreboard;
    }

    public static PlayerSnapshot capture(Player player, Scoreboard originalScoreboard) {
        return capture(player, originalScoreboard, player.getLocation());
    }

    public static PlayerSnapshot capture(Player player, Scoreboard originalScoreboard, Location originalLocation) {
        return new PlayerSnapshot(
                player.getUniqueId(),
                originalLocation,
                player.getInventory().getStorageContents(),
                player.getInventory().getArmorContents(),
                player.getInventory().getItemInOffHand(),
                player.getGameMode(),
                copyEffects(player.getActivePotionEffects()),
                player.getHealth(),
                player.getFoodLevel(),
                player.getSaturation(),
                player.getLevel(),
                player.getExp(),
                player.getTotalExperience(),
                player.getAllowFlight(),
                player.isFlying(),
                player.getInventory().getHeldItemSlot(),
                player.getRespawnLocation(),
                player.getFireTicks(),
                player.getFreezeTicks(),
                originalScoreboard == null ? player.getScoreboard() : originalScoreboard
        );
    }

    public UUID uuid() {
        return uuid;
    }

    public Location location() {
        return location.clone();
    }

    public Scoreboard scoreboard() {
        return scoreboard;
    }

    /**
     * 将快照写入持久化配置。这里故意只写普通 YAML 值和 ItemStack 的序列化数据，
     * 不写入 Player、Scoreboard 或其他 Bukkit 运行时对象。Scoreboard 在插件重启后
     * 无法安全还原，因此从持久化快照加载时保持为 null。
     */
    public void writeTo(ConfigurationSection section) {
        Objects.requireNonNull(section, "section");
        writeLocation(section.createSection("location"), location);
        writeItems(section, "storage", storageContents);
        writeItems(section, "armor", armorContents);
        if (offhand != null && !offhand.getType().isAir()) {
            section.set("offhand", encodeItem(offhand));
        }

        section.set("game-mode", gameMode.name());
        List<Map<String, Object>> serializedEffects = new ArrayList<>();
        for (PotionEffect effect : potionEffects) {
            Map<String, Object> serialized = new LinkedHashMap<>();
            serialized.put("type", effect.getType().getKey().toString());
            serialized.put("duration", effect.getDuration());
            serialized.put("amplifier", effect.getAmplifier());
            serialized.put("ambient", effect.isAmbient());
            serialized.put("particles", effect.hasParticles());
            serialized.put("icon", effect.hasIcon());
            serializedEffects.add(serialized);
        }
        section.set("potion-effects", serializedEffects);

        section.set("health", health);
        section.set("food-level", foodLevel);
        section.set("saturation", saturation);
        section.set("level", level);
        section.set("exp", exp);
        section.set("total-experience", totalExperience);
        section.set("allow-flight", allowFlight);
        section.set("flying", flying);
        section.set("held-item-slot", heldItemSlot);
        if (respawnLocation != null) {
            writeLocation(section.createSection("respawn-location"), respawnLocation);
        }
        section.set("fire-ticks", fireTicks);
        section.set("freeze-ticks", freezeTicks);
    }

    /**
     * 从持久化配置加载快照。返回的快照没有 Scoreboard，因为 Scoreboard 是 Bukkit
     * 运行时对象，不能跨插件生命周期保存。世界尚未加载时仍会保留世界名称和 UUID，
     * 待恢复逻辑可在世界加载后重新解析。
     */
    public static PlayerSnapshot readFrom(UUID uuid, ConfigurationSection section, Server server) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(server, "server");

        ConfigurationSection locationSection = requiredSection(section, "location");
        Location location = readLocation(locationSection, server);
        ItemStack[] storage = readItems(section, "storage");
        ItemStack[] armor = readItems(section, "armor");
        ItemStack offhand = readItem(section, "offhand", false);

        String gameModeName = requiredString(section, "game-mode");
        GameMode gameMode;
        try {
            gameMode = GameMode.valueOf(gameModeName.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw invalid("game-mode", exception);
        }

        List<PotionEffect> effects = readEffects(section.getMapList("potion-effects"));
        double health = requiredDouble(section, "health", 0.0, Double.MAX_VALUE);
        int foodLevel = requiredInt(section, "food-level", 0, 20);
        double saturationValue = requiredDouble(section, "saturation", 0.0, Float.MAX_VALUE);
        float saturation = (float) saturationValue;
        int level = requiredInt(section, "level", 0, Integer.MAX_VALUE);
        double expValue = requiredDouble(section, "exp", 0.0, 1.0);
        float exp = (float) expValue;
        int totalExperience = requiredInt(section, "total-experience", 0, Integer.MAX_VALUE);
        boolean allowFlight = requiredBoolean(section, "allow-flight");
        boolean flying = requiredBoolean(section, "flying");
        int heldItemSlot = requiredInt(section, "held-item-slot", 0, 8);
        Location respawnLocation = readLocation(section.getConfigurationSection("respawn-location"), server);
        int fireTicks = requiredInt(section, "fire-ticks", Integer.MIN_VALUE, Integer.MAX_VALUE);
        int freezeTicks = requiredInt(section, "freeze-ticks", 0, Integer.MAX_VALUE);

        return new PlayerSnapshot(
                uuid,
                location,
                storage,
                armor,
                offhand,
                gameMode,
                effects,
                health,
                foodLevel,
                saturation,
                level,
                exp,
                totalExperience,
                allowFlight,
                flying,
                heldItemSlot,
                respawnLocation,
                fireTicks,
                freezeTicks,
                null
        );
    }

    /** 写入 RestoreRequest 使用的普通位置数据。 */
    public static void writeLocation(ConfigurationSection section, Location location) {
        Objects.requireNonNull(section, "section");
        if (location == null) {
            return;
        }
        World world = location.getWorld();
        if (world != null) {
            section.set("world", world.getName());
            section.set("world-uuid", world.getUID().toString());
        } else if (location instanceof UnresolvedWorldLocation unresolved) {
            if (unresolved.worldName != null) {
                section.set("world", unresolved.worldName);
            }
            if (unresolved.worldUuid != null) {
                section.set("world-uuid", unresolved.worldUuid);
            }
        }
        section.set("x", location.getX());
        section.set("y", location.getY());
        section.set("z", location.getZ());
        section.set("yaw", location.getYaw());
        section.set("pitch", location.getPitch());
    }

    /** 读取 RestoreRequest 使用的位置数据；未加载世界时仍保留世界名称和 UUID。 */
    public static Location readLocation(ConfigurationSection section, Server server) {
        if (section == null) {
            return null;
        }
        double x = requiredDouble(section, "x", -Double.MAX_VALUE, Double.MAX_VALUE);
        double y = requiredDouble(section, "y", -Double.MAX_VALUE, Double.MAX_VALUE);
        double z = requiredDouble(section, "z", -Double.MAX_VALUE, Double.MAX_VALUE);
        double yawValue = requiredDouble(section, "yaw", -Float.MAX_VALUE, Float.MAX_VALUE);
        double pitchValue = requiredDouble(section, "pitch", -Float.MAX_VALUE, Float.MAX_VALUE);

        String worldUuid = optionalString(section, "world-uuid");
        String worldName = optionalString(section, "world");
        World world = findWorld(server, worldUuid, worldName);
        if (world != null) {
            return new Location(world, x, y, z, (float) yawValue, (float) pitchValue);
        }
        if (worldUuid != null || worldName != null) {
            return new UnresolvedWorldLocation(x, y, z, (float) yawValue, (float) pitchValue, worldName, worldUuid);
        }
        return new Location(null, x, y, z, (float) yawValue, (float) pitchValue);
    }

    /** 返回绑定到当前已加载世界的独立位置；世界仍不可用时返回 null。 */
    public static Location resolveLocation(Location location, Server server) {
        if (location == null || server == null) {
            return null;
        }
        World world = location.getWorld();
        if (location instanceof UnresolvedWorldLocation unresolved) {
            world = findWorld(server, unresolved.worldUuid, unresolved.worldName);
        }
        return world == null ? null : new Location(world, location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch());
    }

    private static World findWorld(Server server, String worldUuid, String worldName) {
        World world = null;
        if (worldUuid != null) {
            try {
                world = server.getWorld(UUID.fromString(worldUuid));
            } catch (IllegalArgumentException ignored) {
                // 尝试名称；损坏的 UUID 不应使整个插件启动失败。
            }
        }
        return world == null && worldName != null ? server.getWorld(worldName) : world;
    }

    private static final class UnresolvedWorldLocation extends Location {
        private final String worldName;
        private final String worldUuid;

        private UnresolvedWorldLocation(double x, double y, double z, float yaw, float pitch, String worldName, String worldUuid) {
            super(null, x, y, z, yaw, pitch);
            this.worldName = worldName;
            this.worldUuid = worldUuid;
        }

        @Override
        public UnresolvedWorldLocation clone() {
            return new UnresolvedWorldLocation(getX(), getY(), getZ(), getYaw(), getPitch(), worldName, worldUuid);
        }
    }

    public ItemStack firstHotbarItem() {
        return storageContents.length == 0 || storageContents[0] == null
                ? null
                : storageContents[0].clone();
    }

    public int heldItemSlot() {
        return heldItemSlot;
    }

    /**
     * 恢复玩家状态，但不处理位置。
     * <p>
     * 位置由外层恢复请求统一决定。若保存的重生位置所属世界尚未加载，本方法会在
     * 修改玩家状态前抛出异常，让外层保留待恢复记录，等世界可用后再重试。
     */
    public void restore(Player player) {
        Location resolvedRespawnLocation = respawnLocation == null
                ? null
                : resolveLocation(respawnLocation, player.getServer());
        if (respawnLocation != null && resolvedRespawnLocation == null) {
            throw new IllegalStateException("玩家重生世界尚未加载，保留待恢复状态");
        }

        player.setFlying(false);
        player.setAllowFlight(allowFlight);
        player.getInventory().setStorageContents(cloneItems(storageContents));
        player.getInventory().setArmorContents(cloneItems(armorContents));
        player.getInventory().setItemInOffHand(offhand == null ? null : offhand.clone());

        for (PotionEffect active : new ArrayList<>(player.getActivePotionEffects())) {
            player.removePotionEffect(active.getType());
        }
        for (PotionEffect saved : potionEffects) {
            player.addPotionEffect(copyEffect(saved));
        }

        player.setGameMode(gameMode);
        player.setFoodLevel(foodLevel);
        player.setSaturation(saturation);
        player.setLevel(level);
        player.setExp(exp);
        player.setTotalExperience(totalExperience);
        double maxHealth = player.getMaxHealth();
        player.setHealth(Math.max(0.0, Math.min(health, maxHealth)));
        player.setRespawnLocation(resolvedRespawnLocation, false);
        player.setFireTicks(fireTicks);
        player.setFreezeTicks(freezeTicks);
        if (allowFlight) {
            player.setFlying(flying);
        }
        player.getInventory().setHeldItemSlot(heldItemSlot);
        if (scoreboard != null) {
            player.setScoreboard(scoreboard);
        }
    }

    private static String encodeItem(ItemStack item) {
        return java.util.Base64.getEncoder().encodeToString(item.serializeAsBytes());
    }

    private static void writeItems(ConfigurationSection section, String key, ItemStack[] items) {
        section.set(key + "-size", items.length);
        for (int index = 0; index < items.length; index++) {
            ItemStack item = items[index];
            if (item != null && !item.getType().isAir()) {
                section.set(key + "." + index, encodeItem(item));
            }
        }
    }

    private static ItemStack[] readItems(ConfigurationSection section, String key) {
        int size = requiredInt(section, key + "-size", 0, 1000);
        ItemStack[] items = new ItemStack[size];
        for (int index = 0; index < size; index++) {
            String path = key + "." + index;
            if (!section.contains(path)) {
                continue;
            }
            items[index] = readItem(section, path, true);
        }
        return items;
    }

    private static ItemStack readItem(ConfigurationSection section, String path, boolean required) {
        if (!section.contains(path)) {
            if (required) {
                throw invalid(path, null);
            }
            return null;
        }
        try {
            if (section.isString(path)) {
                return ItemStack.deserializeBytes(java.util.Base64.getDecoder().decode(section.getString(path)));
            }
            // Older recovery files use Bukkit item maps.
            ItemStack item = section.getItemStack(path);
            if (item != null) {
                return item;
            }
            Object raw = section.get(path);
            if (raw instanceof ConfigurationSection rawSection) {
                item = ItemStack.deserialize(copyMap(rawSection.getValues(false)));
            } else if (raw instanceof Map<?, ?> rawMap) {
                item = ItemStack.deserialize(copyMap(rawMap));
            }
            if (item != null) {
                return item;
            }
        } catch (RuntimeException exception) {
            throw invalid(path, exception);
        }
        throw invalid(path, null);
    }

    private static List<PotionEffect> readEffects(List<Map<?, ?>> serializedEffects) {
        List<PotionEffect> effects = new ArrayList<>();
        for (Map<?, ?> serialized : serializedEffects) {
            String typeName = valueAsString(serialized.get("type"));
            if (typeName == null) {
                throw invalid("potion-effects.type", null);
            }
            PotionEffectType type;
            try {
                NamespacedKey key = NamespacedKey.fromString(typeName);
                type = key == null ? null : PotionEffectType.getByKey(key);
            } catch (IllegalArgumentException exception) {
                throw invalid("potion-effects.type", exception);
            }
            if (type == null) {
                throw invalid("potion-effects.type", null);
            }
            int duration = valueAsInt(serialized, "duration", PotionEffect.INFINITE_DURATION, Integer.MAX_VALUE);
            int amplifier = valueAsInt(serialized, "amplifier", 0, 255);
            boolean ambient = valueAsBoolean(serialized, "ambient");
            boolean particles = valueAsBoolean(serialized, "particles");
            boolean icon = valueAsBoolean(serialized, "icon");
            effects.add(new PotionEffect(type, duration, amplifier, ambient, particles, icon));
        }
        return effects;
    }

    private static ConfigurationSection requiredSection(ConfigurationSection section, String key) {
        ConfigurationSection result = section.getConfigurationSection(key);
        if (result == null) {
            throw invalid(key, null);
        }
        return result;
    }

    private static String requiredString(ConfigurationSection section, String key) {
        String value = optionalString(section, key);
        if (value == null || value.isBlank()) {
            throw invalid(key, null);
        }
        return value;
    }

    private static String optionalString(ConfigurationSection section, String key) {
        Object value = section.get(key);
        return value instanceof String string && !string.isBlank() ? string : null;
    }

    private static int requiredInt(ConfigurationSection section, String key, int minimum, int maximum) {
        Object value = section.get(key);
        if (!(value instanceof Number number)) {
            throw invalid(key, null);
        }
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)) {
            throw invalid(key, null);
        }
        int result;
        try {
            result = Math.toIntExact(number.longValue());
        } catch (ArithmeticException exception) {
            throw invalid(key, exception);
        }
        if (result < minimum || result > maximum) {
            throw invalid(key, null);
        }
        return result;
    }

    private static double requiredDouble(ConfigurationSection section, String key, double minimum, double maximum) {
        Object value = section.get(key);
        if (!(value instanceof Number number)) {
            throw invalid(key, null);
        }
        double result = number.doubleValue();
        if (!Double.isFinite(result) || result < minimum || result > maximum) {
            throw invalid(key, null);
        }
        return result;
    }

    private static boolean requiredBoolean(ConfigurationSection section, String key) {
        Object value = section.get(key);
        if (!(value instanceof Boolean result)) {
            throw invalid(key, null);
        }
        return result;
    }

    private static int valueAsInt(Map<?, ?> values, String key, int minimum, int maximum) {
        Object value = values.get(key);
        if (!(value instanceof Number number)) {
            throw invalid("potion-effects." + key, null);
        }
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric != Math.rint(numeric)) {
            throw invalid("potion-effects." + key, null);
        }
        long result = number.longValue();
        if (result < minimum || result > maximum) {
            throw invalid("potion-effects." + key, null);
        }
        return (int) result;
    }

    private static boolean valueAsBoolean(Map<?, ?> values, String key) {
        Object value = values.get(key);
        if (!(value instanceof Boolean result)) {
            throw invalid("potion-effects." + key, null);
        }
        return result;
    }

    private static String valueAsString(Object value) {
        return value instanceof String string && !string.isBlank() ? string : null;
    }

    private static Map<String, Object> copyMap(Map<?, ?> values) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                continue;
            }
            copy.put(key, copyConfigurationValue(entry.getValue()));
        }
        return copy;
    }

    private static Object copyConfigurationValue(Object value) {
        if (value instanceof ConfigurationSection section) {
            return copyMap(section.getValues(false));
        }
        if (value instanceof Map<?, ?> map) {
            return copyMap(map);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(PlayerSnapshot::copyConfigurationValue).toList();
        }
        return value;
    }

    private static IllegalArgumentException invalid(String key, Throwable cause) {
        return cause == null
                ? new IllegalArgumentException("无效的持久化快照字段: " + key)
                : new IllegalArgumentException("无效的持久化快照字段: " + key, cause);
    }

    private static ItemStack[] cloneItems(ItemStack[] items) {
        if (items == null) {
            return new ItemStack[0];
        }
        ItemStack[] copy = new ItemStack[items.length];
        for (int index = 0; index < items.length; index++) {
            copy[index] = items[index] == null ? null : items[index].clone();
        }
        return copy;
    }

    private static List<PotionEffect> copyEffects(Collection<PotionEffect> effects) {
        return effects.stream().map(PlayerSnapshot::copyEffect).toList();
    }

    private static PotionEffect copyEffect(PotionEffect effect) {
        return new PotionEffect(
                effect.getType(),
                effect.getDuration(),
                effect.getAmplifier(),
                effect.isAmbient(),
                effect.hasParticles(),
                effect.hasIcon()
        );
    }
}
