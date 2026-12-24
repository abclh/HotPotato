package com.hotpotato.player;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Color;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Small API registry used by tests that serialize potion effects without starting Paper. */
public final class PaperTestRegistryAccess implements RegistryAccess {
    private final Map<NamespacedKey, PotionEffectType> effects = new LinkedHashMap<>();
    private Registry<PotionEffectType> mobEffects;
    private Registry<?> emptyRegistry;

    @Override
    @SuppressWarnings("unchecked")
    public <T extends org.bukkit.Keyed> Registry<T> getRegistry(Class<T> type) {
        return (Registry<T>) emptyRegistry();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends org.bukkit.Keyed> Registry<T> getRegistry(RegistryKey<T> key) {
        return (Registry<T>) (RegistryKey.MOB_EFFECT.equals(key) ? mobEffects() : emptyRegistry());
    }

    private Registry<PotionEffectType> mobEffects() {
        if (mobEffects == null) {
            mobEffects = registry(true);
        }
        return mobEffects;
    }

    private Registry<?> emptyRegistry() {
        if (emptyRegistry == null) {
            emptyRegistry = registry(false);
        }
        return emptyRegistry;
    }

    private Registry<PotionEffectType> registry(boolean containsEffects) {
        return (Registry<PotionEffectType>) Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[]{Registry.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "get", "getOrThrow" -> containsEffects ? effectFor(args[0]) : null;
                    case "getKey" -> args[0] instanceof PotionEffectType effect ? effect.getKey() : null;
                    case "iterator" -> (containsEffects ? effects.values() : List.<PotionEffectType>of()).iterator();
                    case "stream" -> (containsEffects ? effects.values() : List.<PotionEffectType>of()).stream();
                    case "keyStream" -> (containsEffects ? effects.keySet() : Set.<NamespacedKey>of()).stream();
                    case "size" -> containsEffects ? effects.size() : 0;
                    case "getTags" -> Set.of();
                    case "getTag", "hasTag" -> method.getReturnType() == boolean.class ? false : null;
                    case "toString" -> "PaperTestRegistry";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private PotionEffectType effectFor(Object keyValue) {
        NamespacedKey key = keyValue instanceof NamespacedKey namespaced
                ? namespaced
                : NamespacedKey.fromString(keyValue.toString());
        if (key == null) {
            return null;
        }
        return effects.computeIfAbsent(key, TestPotionEffectType::new);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0f;
        if (type == double.class) return 0.0d;
        if (type == char.class) return '\0';
        return null;
    }

    private static final class TestPotionEffectType extends PotionEffectType {
        private static int nextId;
        private final NamespacedKey key;
        private final int id = ++nextId;

        private TestPotionEffectType(NamespacedKey key) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public String getTranslationKey() {
            return translationKey();
        }

        @Override
        public String translationKey() {
            return "effect." + key.getNamespace() + "." + key.getKey();
        }

        @Override
        public PotionEffect createEffect(int duration, int amplifier) {
            return new PotionEffect(this, duration, amplifier);
        }

        @Override
        public boolean isInstant() {
            return false;
        }

        @Override
        public PotionEffectTypeCategory getCategory() {
            return PotionEffectTypeCategory.NEUTRAL;
        }

        @Override
        public Color getColor() {
            return Color.fromRGB(0);
        }

        @Override
        public double getDurationModifier() {
            return 1.0;
        }

        @Override
        public int getId() {
            return id;
        }

        @Override
        public String getName() {
            return key.getKey().toUpperCase(java.util.Locale.ROOT);
        }

        @Override
        public Map<Attribute, AttributeModifier> getEffectAttributes() {
            return Map.of();
        }

        @Override
        public double getAttributeModifierAmount(Attribute attribute, int amplifier) {
            return 0.0;
        }

        @Override
        public Category getEffectCategory() {
            return Category.NEUTRAL;
        }
    }
}
