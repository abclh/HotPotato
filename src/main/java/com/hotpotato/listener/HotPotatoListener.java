package com.hotpotato.listener;

import com.hotpotato.HotPotatoPlugin;
import com.hotpotato.arena.ArenaController;
import com.hotpotato.matchmaking.MatchmakingManager;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

public final class HotPotatoListener implements Listener {
    private final HotPotatoPlugin plugin;
    private final MatchmakingManager matchmaking;
    private final Predicate<UUID> queuedLookup;
    private final Predicate<UUID> memberLookup;
    private final Function<Player, ArenaController> activeArenaLookup;
    private final Function<UUID, ArenaController> arenaLookup;
    private final Function<UUID, org.bukkit.Location> arenaRespawnLookup;
    private final Function<Player, org.bukkit.Location> matchmakingRespawnLookup;
    private final Consumer<Player> respawnHandler;

    public HotPotatoListener(HotPotatoPlugin plugin, MatchmakingManager matchmaking) {
        this(plugin, matchmaking,
                matchmaking::isQueued,
                matchmaking::isMember,
                matchmaking::activeArena,
                matchmaking::findByPlayer,
                uuid -> {
                    ArenaController arena = matchmaking.findByPlayer(uuid);
                    return arena == null ? null : arena.respawnLocation(uuid);
                },
                matchmaking::respawnLocation,
                matchmaking::handleRespawn);
    }

    HotPotatoListener(
            HotPotatoPlugin plugin,
            MatchmakingManager matchmaking,
            Predicate<UUID> queuedLookup,
            Predicate<UUID> memberLookup,
            Function<Player, ArenaController> activeArenaLookup,
            Function<UUID, ArenaController> arenaLookup,
            Function<UUID, org.bukkit.Location> arenaRespawnLookup,
            Function<Player, org.bukkit.Location> matchmakingRespawnLookup,
            Consumer<Player> respawnHandler) {
        this.plugin = plugin;
        this.matchmaking = matchmaking;
        this.queuedLookup = queuedLookup;
        this.memberLookup = memberLookup;
        this.activeArenaLookup = activeArenaLookup;
        this.arenaLookup = arenaLookup;
        this.arenaRespawnLookup = arenaRespawnLookup;
        this.matchmakingRespawnLookup = matchmakingRespawnLookup;
        this.respawnHandler = respawnHandler;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        matchmaking.handleJoin(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        matchmaking.handleQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        ArenaController arena = findByPlayer(player.getUniqueId());
        if (!handlesProtectedDeath(arena, player.getUniqueId(), this::isMember)) {
            return;
        }
        event.setKeepInventory(true);
        event.setKeepLevel(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        matchmaking.handleDeath(player);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        org.bukkit.Location respawn = matchmakingRespawnLookup.apply(player);
        if (respawn == null) {
            respawn = arenaRespawnLookup.apply(player.getUniqueId());
        }
        if (respawn != null) {
            event.setRespawnLocation(respawn);
        }
        respawnHandler.accept(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!isMember(uuid) || matchmaking.internalTeleport(uuid)) return;
        ArenaController arena = findByPlayer(uuid);
        if (arena != null && arena.isInternalTeleport(uuid)) return;
        if (arena != null && arena.isEliminatedSpectator(uuid)
                && event.getCause() == PlayerTeleportEvent.TeleportCause.SPECTATE
                && event.getTo() != null && player.getWorld().equals(event.getTo().getWorld())
                && player.getWorld().getName().equals(arena.name())) return;
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSpectate(com.destroystokyo.paper.event.player.PlayerStartSpectatingEntityEvent event) {
        Player viewer = event.getPlayer();
        if (!isMember(viewer.getUniqueId())) return;
        ArenaController arena = activeArena(viewer);
        if (arena == null || !arena.isEliminatedSpectator(viewer.getUniqueId())
                || !(event.getNewSpectatorTarget() instanceof Player target)
                || activeArena(target) != arena || !arena.isAlive(target.getUniqueId())
                || !target.getWorld().equals(viewer.getWorld())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) {
            handleMove(event.getPlayer());
            return;
        }
        if (matchmaking.isInSecondWait(event.getPlayer().getUniqueId())) {
            org.bukkit.Location from = event.getFrom();
            org.bukkit.Location to = event.getTo();
            event.setTo(new org.bukkit.Location(
                    from.getWorld(), from.getX(), from.getY(), from.getZ(), to.getYaw(), to.getPitch()));
            return;
        }
        if (event.getFrom().getWorld() != event.getTo().getWorld()) {
            handleMove(event.getPlayer());
            return;
        }
        if (event.getFrom().getX() == event.getTo().getX()
                && event.getFrom().getY() == event.getTo().getY()
                && event.getFrom().getZ() == event.getTo().getZ()) {
            return;
        }
        handleMove(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPreAttack(PrePlayerAttackEntityEvent event) {
        handlePreAttack(event, this::isQueued, this::activeArena, (attacker, target) -> {
            ArenaController arena = activeArena(attacker);
            if (arena != null && arena == activeArena(target)) {
                arena.tryTransfer(attacker, target);
            }
        });
    }

    static void handlePreAttack(
            PrePlayerAttackEntityEvent event, Predicate<UUID> queued,
            Function<Player, ?> activeArena, BiConsumer<Player, Player> transfer) {
        if (!(event.getAttacked() instanceof Player target)) {
            return;
        }
        Player attacker = event.getPlayer();
        if (queued.test(target.getUniqueId()) || queued.test(attacker.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        Object targetArena = activeArena.apply(target);
        Object attackerArena = activeArena.apply(attacker);
        if (targetArena == null && attackerArena == null) {
            return;
        }
        event.setCancelled(true);
        // willAttack rejects native non-attackable targets, not invulnerability.
        // Already-cancelled clicks still count within a game; damage remains blocked.
        if (event.willAttack() && attackerArena != null && attackerArena == targetArena) {
            transfer.accept(attacker, target);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDamage(EntityDamageByEntityEvent event) {
        handleDamage(event, this::isQueued, this::activeArena);
    }

    static void handleDamage(
            EntityDamageByEntityEvent event, Predicate<UUID> queued,
            Function<Player, ?> activeArena) {
        Player target = event.getEntity() instanceof Player player ? player : null;
        Player attacker = event.getDamager() instanceof Player player ? player : null;
        if ((target != null && queued.test(target.getUniqueId()))
                || (attacker != null && queued.test(attacker.getUniqueId()))) {
            event.setCancelled(true);
            return;
        }
        Object targetArena = target == null ? null : activeArena.apply(target);
        Object attackerArena = attacker == null ? null : activeArena.apply(attacker);
        if (targetArena == null && attackerArena == null) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onOtherDamage(EntityDamageEvent event) {
        if (event instanceof EntityDamageByEntityEvent) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) return;
        ArenaController arena = activeArena(player);
        boolean queued = isQueued(player.getUniqueId());
        if (!queued && arena == null) return;
        if (event.getCause() == EntityDamageEvent.DamageCause.VOID) {
            event.setCancelled(true);
            if (queued) matchmaking.rescueWaiting(player);
            else arena.rescueVoid(player);
        } else if (queued || arena.protectsEnvironment()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHunger(org.bukkit.event.entity.FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && isMember(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (inventoryLocked(event.getPlayer(), this::isMember, this::activeArena)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player
                && inventoryLocked(player, this::isMember, this::activeArena)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player
                && inventoryLocked(player, this::isMember, this::activeArena)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && inventoryLocked(player, this::isMember, this::activeArena)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && inventoryLocked(player, this::isMember, this::activeArena)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwapHandItems(PlayerSwapHandItemsEvent event) {
        if (inventoryLocked(event.getPlayer(), this::isMember, this::activeArena)) {
            event.setCancelled(true);
        }
    }

    static boolean inventoryLocked(
            Player player, Predicate<UUID> queued, Function<Player, ?> activeArena) {
        return queued.test(player.getUniqueId()) || activeArena.apply(player) != null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        ArenaController arena = activeArena(player);
        if (arena == null || !arena.isCurrentPotato(player.getInventory().getItemInMainHand())) {
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_AIR
                || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        ArenaController arena = activeArena(player);
        if (isMember(player.getUniqueId()) && arena == null) {
            event.setCancelled(true);
            return;
        }
        if (isMember(player.getUniqueId()) && event.getRightClicked() instanceof ArmorStand) {
            event.setCancelled(true);
            return;
        }
        if (arena != null && arena.isCurrentPotato(player.getInventory().getItemInMainHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (isMember(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    static boolean handlesProtectedDeath(
            ArenaController arena, UUID playerId, Predicate<UUID> member) {
        return arena != null || member.test(playerId);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        Player player = event.getPlayer();
        ArenaController arena = activeArena(player);
        if (arena != null && arena.isCurrentPotato(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        ArenaController arena = findByPlayer(player.getUniqueId());
        if (!isMember(player.getUniqueId())) return;
        String command = event.getMessage().substring(1).trim();
        if (command.isEmpty()) {
            return;
        }
        String root = command.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (isExitCommand(command, root)) {
            return;
        }
        if (!(arena == null ? plugin.settings().commandWhitelist().contains(root) : arena.isCommandAllowed(root))) {
            event.setCancelled(true);
            plugin.messages().send(player, "usage", java.util.Map.of("usage", "游戏内命令不在白名单中"));
        }
    }

    private boolean isExitCommand(String command, String root) {
        if (!(root.equals("hpl") || root.equals("hotpotato"))) {
            return false;
        }
        String[] parts = command.split("\\s+");
        return parts.length == 2 && (parts[1].equalsIgnoreCase("spectate-exit") || parts[1].equalsIgnoreCase("leave"));
    }

    private ArenaController findByPlayer(java.util.UUID uuid) {
        return arenaLookup.apply(uuid);
    }

    private ArenaController activeArena(Player player) {
        return activeArenaLookup.apply(player);
    }

    private boolean isQueued(java.util.UUID uuid) {
        return queuedLookup.test(uuid);
    }

    private boolean isMember(java.util.UUID uuid) {
        return memberLookup.test(uuid);
    }

    private void handleMove(Player player) {
        matchmaking.handleMove(player);
    }
}
