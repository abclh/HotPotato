package com.hotpotato.listener;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class HotPotatoListenerTest {
    @Test
    void inventoryIsLockedDuringEitherQueuePhaseAndActivePlayOnly() {
        Player queued = player(false, false);
        Player active = player(false, false);
        Player outside = player(false, false);
        UUID queuedId = queued.getUniqueId();
        Object arena = new Object();

        assertTrue(HotPotatoListener.inventoryLocked(queued, queuedId::equals, player -> null));
        assertTrue(HotPotatoListener.inventoryLocked(active, uuid -> false, player -> arena));
        assertFalse(HotPotatoListener.inventoryLocked(outside, uuid -> false, player -> null));
    }

    @Test
    void pendingMemberDeathStillUsesProtectedInventoryPath() {
        UUID playerId = UUID.randomUUID();

        assertTrue(HotPotatoListener.handlesProtectedDeath(null, playerId, playerId::equals));
        assertFalse(HotPotatoListener.handlesProtectedDeath(null, playerId, uuid -> false));
    }

    @Test
    void pendingMemberCannotTransferArmorStandEquipment() {
        Player player = player(false, false);
        ArmorStand stand = (ArmorStand) Proxy.newProxyInstance(ArmorStand.class.getClassLoader(),
                new Class<?>[]{ArmorStand.class}, (proxy, method, args) -> null);
        HotPotatoListener listener = new HotPotatoListener(
                null, null, uuid -> false, uuid -> true, ignored -> null,
                uuid -> null, uuid -> null, ignored -> null, ignored -> { });
        PlayerInteractEntityEvent armorStandInteraction = new PlayerInteractEntityEvent(player, stand);
        PlayerInteractEntityEvent otherEntityInteraction = new PlayerInteractEntityEvent(player, entity());
        PlayerArmorStandManipulateEvent manipulation = new PlayerArmorStandManipulateEvent(
                player, stand, new ItemStack() { }, new ItemStack() { }, EquipmentSlot.HAND, EquipmentSlot.HAND);

        listener.onInteractEntity(armorStandInteraction);
        listener.onInteractEntity(otherEntityInteraction);
        listener.onArmorStandManipulate(manipulation);

        assertTrue(armorStandInteraction.isCancelled());
        assertTrue(otherEntityInteraction.isCancelled());
        assertTrue(manipulation.isCancelled());
    }

    @Test
    void preAttackEntryUsesQueuePredicateAndDoesNotTreatArenaMembershipAsQueueing() {
        AtomicInteger queuedChecks = new AtomicInteger();
        AtomicInteger memberChecks = new AtomicInteger();
        HotPotatoListener listener = new HotPotatoListener(
                null, null,
                uuid -> { queuedChecks.incrementAndGet(); return false; },
                uuid -> { memberChecks.incrementAndGet(); return true; },
                player -> null,
                uuid -> null,
                uuid -> null,
                player -> null,
                player -> { });
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(
                player(false, false), player(true, false), true);

        listener.onPreAttack(event);

        assertFalse(event.isCancelled());
        assertEquals(2, queuedChecks.get());
        assertEquals(0, memberChecks.get());
    }

    @Test
    void respawnEntryUsesFormalArenaDestinationWhenNoWaitingDestinationExists() throws Exception {
        Player player = player(false, false);
        UUID worldId = UUID.randomUUID();
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(),
                new Class<?>[]{World.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "arena-world";
                    case "getUID" -> worldId;
                    default -> null;
                });
        Location arenaSpawn = new Location(world, 12.0, 70.0, -4.0);
        AtomicInteger respawnHandling = new AtomicInteger();
        HotPotatoListener listener = new HotPotatoListener(
                null, null,
                uuid -> false,
                uuid -> false,
                ignored -> null,
                uuid -> null,
                uuid -> arenaSpawn,
                ignored -> null,
                ignored -> respawnHandling.incrementAndGet());
        PlayerRespawnEvent event = new PlayerRespawnEvent(player, new Location(world, 0, 64, 0), false, false);

        listener.onRespawn(event);

        assertEquals(arenaSpawn, event.getRespawnLocation());
        assertEquals(1, respawnHandling.get());
    }

    @Test
    void normalPlayerCanReachTransferForInvulnerableOpWithoutAnyDamageEvent() {
        Player attacker = player(false, false);
        Player target = player(true, true);
        Object arena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(attacker, target, true);
        List<Player> transferred = new ArrayList<>();

        assertFalse(attacker.isOp());
        assertTrue(target.isOp());
        assertTrue(target.isInvulnerable());
        // Only the pre-attack event is delivered: invulnerability may suppress damage entirely.
        HotPotatoListener.handlePreAttack(event, uuid -> false, player -> arena,
                (from, to) -> {
                    transferred.add(from);
                    transferred.add(to);
                });

        assertEquals(2, transferred.size());
        assertSame(attacker, transferred.get(0));
        assertSame(target, transferred.get(1));
        assertTrue(event.isCancelled());
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void allOpCombinationsReachTransfer(boolean attackerOp, boolean targetOp) {
        Player attacker = player(attackerOp, false);
        Player target = player(targetOp, false);
        Object arena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(attacker, target, true);
        AtomicInteger transfers = new AtomicInteger();

        HotPotatoListener.handlePreAttack(event, uuid -> false, player -> arena,
                (from, to) -> transfers.incrementAndGet());

        assertEquals(1, transfers.get());
        assertTrue(event.isCancelled());
    }

    @Test
    void previouslyCancelledPreAttackStillReachesSameArenaTransfer() {
        Object arena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(
                player(false, false), player(true, true), true);
        event.setCancelled(true);
        AtomicInteger transfers = new AtomicInteger();

        HotPotatoListener.handlePreAttack(event, uuid -> false, player -> arena,
                (from, to) -> transfers.incrementAndGet());

        assertEquals(1, transfers.get());
        assertTrue(event.isCancelled());
    }

    @Test
    void nativeUnattackableTargetDoesNotReachTransfer() {
        Object arena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(
                player(false, false), player(true, true), false);

        assertFalse(event.willAttack());
        HotPotatoListener.handlePreAttack(event, uuid -> false, player -> arena,
                (from, to) -> fail("Native unattackable targets must not receive the potato"));

        assertTrue(event.isCancelled());
    }

    @Test
    void differentArenasCancelCombatWithoutTransferring() {
        Player attacker = player(false, false);
        Player target = player(true, false);
        Object attackerArena = new Object();
        Object targetArena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(attacker, target, true);

        HotPotatoListener.handlePreAttack(event, uuid -> false,
                player -> player == attacker ? attackerArena : targetArena,
                (from, to) -> fail("Transfers cannot cross arenas"));

        assertTrue(event.isCancelled());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onePlayerOutsideArenaCancelsCombatWithoutTransferring(boolean attackerIsOutside) {
        Player attacker = player(false, false);
        Player target = player(true, false);
        Player outside = attackerIsOutside ? attacker : target;
        Object arena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(attacker, target, true);

        HotPotatoListener.handlePreAttack(event, uuid -> false,
                player -> player == outside ? null : arena,
                (from, to) -> fail("Both players must be in the same active arena"));

        assertTrue(event.isCancelled());
    }

    @Test
    void playersOutsideArenasKeepNormalCombat() {
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(
                player(false, false), player(true, false), true);

        HotPotatoListener.handlePreAttack(event, uuid -> false, player -> null,
                (from, to) -> fail("Players outside arenas must not transfer"));

        assertFalse(event.isCancelled());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void queuedPlayerCancelsPreAttackWithoutTransferring(boolean attackerIsQueued) {
        Player attacker = player(false, false);
        Player target = player(true, false);
        UUID queuedId = (attackerIsQueued ? attacker : target).getUniqueId();
        Object arena = new Object();
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(attacker, target, true);

        HotPotatoListener.handlePreAttack(event, queuedId::equals, player -> arena,
                (from, to) -> fail("Queued players must not transfer"));

        assertTrue(event.isCancelled());
    }

    @Test
    void nonPlayerTargetDoesNotReachTransfer() {
        PrePlayerAttackEntityEvent event = new PrePlayerAttackEntityEvent(
                player(false, false), entity(), true);

        HotPotatoListener.handlePreAttack(event, uuid -> false, player -> new Object(),
                (from, to) -> fail("Only player targets can receive the potato"));

        assertFalse(event.isCancelled());
    }

    @Test
    void damageFollowingPreAttackOnlyCancelsDamageWithoutRepeatingTransfer() {
        Player attacker = player(false, false);
        Player target = player(true, false);
        Object arena = new Object();
        Function<Player, Object> activeArena = player -> arena;
        AtomicInteger transfers = new AtomicInteger();
        PrePlayerAttackEntityEvent preAttack = new PrePlayerAttackEntityEvent(attacker, target, true);

        HotPotatoListener.handlePreAttack(preAttack, uuid -> false, activeArena,
                (from, to) -> transfers.incrementAndGet());
        assertEquals(1, transfers.get());

        // Pre cancellation normally prevents this event, but an extra damage callback is harmless.
        EntityDamageByEntityEvent damage = damage(attacker, target);
        HotPotatoListener.handleDamage(damage, uuid -> false, activeArena);

        assertTrue(damage.isCancelled());
        assertEquals(1, transfers.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void damageAgainstOneActiveArenaPlayerRemainsCancelled(boolean attackerIsActive) {
        Player attacker = player(false, false);
        Player target = player(true, false);
        Player active = attackerIsActive ? attacker : target;
        Object arena = new Object();
        EntityDamageByEntityEvent damage = damage(attacker, target);

        HotPotatoListener.handleDamage(damage, uuid -> false,
                player -> player == active ? arena : null);

        assertTrue(damage.isCancelled());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void damageWithQueuedPlayerRemainsCancelled(boolean attackerIsQueued) {
        Player attacker = player(false, false);
        Player target = player(true, false);
        UUID queuedId = (attackerIsQueued ? attacker : target).getUniqueId();
        EntityDamageByEntityEvent damage = damage(attacker, target);

        HotPotatoListener.handleDamage(damage, queuedId::equals, player -> null);

        assertTrue(damage.isCancelled());
    }

    @Test
    void damageOutsideArenasRemainsUnchanged() {
        EntityDamageByEntityEvent damage = damage(player(false, false), player(true, false));

        HotPotatoListener.handleDamage(damage, uuid -> false, player -> null);

        assertFalse(damage.isCancelled());
    }

    @Test
    void preAttackHandlerReceivesCancelledEvents() throws Exception {
        Method method = HotPotatoListener.class.getDeclaredMethod(
                "onPreAttack", PrePlayerAttackEntityEvent.class);
        EventHandler handler = method.getAnnotation(EventHandler.class);

        assertEquals(EventPriority.HIGHEST, handler.priority());
        assertFalse(handler.ignoreCancelled());
    }

    private static Player player(boolean op, boolean invulnerable) {
        UUID uuid = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "isOp" -> op;
                    case "isInvulnerable" -> invulnerable;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Player[" + uuid + ", op=" + op + "]";
                    default -> throw new UnsupportedOperationException(method.toString());
                });
    }

    private static Entity entity() {
        return (Entity) Proxy.newProxyInstance(Entity.class.getClassLoader(),
                new Class<?>[]{Entity.class}, (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.toString());
                });
    }

    private static EntityDamageByEntityEvent damage(Entity attacker, Entity target) {
        // The explicit DamageSource avoids the server registry used by the deprecated constructor.
        DamageSource source = (DamageSource) Proxy.newProxyInstance(DamageSource.class.getClassLoader(),
                new Class<?>[]{DamageSource.class}, (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.toString());
                });
        return new EntityDamageByEntityEvent(attacker, target,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 1.0);
    }
}
