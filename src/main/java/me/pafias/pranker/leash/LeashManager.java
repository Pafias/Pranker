package me.pafias.pranker.leash;

import me.pafias.pranker.utils.Compat;
import me.pafias.putils.Tasks;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Lets players with the prank.leash permission put players on a lead: right-click a player while holding a lead to
 * leash them, right-click them again (with anything) to let go. Like with mobs, right-clicking a fence ties them to it.
 * <p>
 * Vanilla can't leash players, so every leashed player gets an invisible baby chicken that follows them around and is
 * the thing actually on the lead. That way the lead renders for everyone and all the vanilla lead behaviour (fence
 * knots, snapping when stretched too far, shears) works on its own. The plugin just keeps the chicken on the player
 * and yanks the player back toward whatever holds the lead when they wander too far.
 * <p>
 * Leads are never used up, and the chicken never drops anything, so leads can't be duplicated.
 */
public class LeashManager implements Listener {

    public static final String PERMISSION = "prank.leash";

    // Free to move around within this distance of the holder, past it they get pulled back
    private static final double SLACK = 4;
    private static final double PULL_BASE = 0.25;
    private static final double PULL_PER_BLOCK = 0.3;
    private static final double MAX_PULL = 1.5;
    // Vanilla snaps leads at 10 blocks (12 since 1.21.6); in case the chicken outlives that somehow
    private static final double MAX_DISTANCE = 12;
    // Where on the player the lead attaches, as a fraction of their height
    private static final double ATTACH_HEIGHT = 0.55;

    // Renamed in 1.21.6
    private static final Sound TIE_SOUND = Compat.constant(Sound.class, "ITEM_LEAD_TIED", "ENTITY_LEASH_KNOT_PLACE");
    private static final Sound UNTIE_SOUND = Compat.constant(Sound.class, "ITEM_LEAD_UNTIED", "ENTITY_LEASH_KNOT_BREAK");

    // Victim UUID -> their leash
    private final Map<UUID, Leash> leashes = new HashMap<>();
    private final BukkitTask task;

    public LeashManager() {
        task = Tasks.runRepeatingSync(1, 1, this::tick);
    }

    private static final class Leash {
        private final Player victim;
        private final Chicken proxy;
        private final boolean hadAllowFlight;

        private Leash(Player victim, Chicken proxy) {
            this.victim = victim;
            this.proxy = proxy;
            this.hadAllowFlight = victim.getAllowFlight();
        }
    }

    public boolean isLeashed(Player player) {
        return leashes.containsKey(player.getUniqueId());
    }

    /**
     * Puts the victim on a lead held by the holder. False if they couldn't be leashed
     */
    public boolean leash(Player victim, Player holder) {
        if (victim.equals(holder) || isLeashed(victim) || victim.isDead()) return false;
        final Chicken proxy = victim.getWorld().spawn(attachPoint(victim), Chicken.class);
        // Configured after spawning: the spawn(..., Consumer) overload changed signature between versions. The
        // entity only gets sent to clients on the next tracker tick, so nobody sees it unconfigured
        proxy.setPersistent(false);
        proxy.setBaby();
        proxy.setAgeLock(true);
        proxy.setInvisible(true);
        proxy.setSilent(true);
        proxy.setInvulnerable(true);
        proxy.setAI(false);
        proxy.setGravity(false);
        proxy.setCollidable(false);
        if (!proxy.setLeashHolder(holder)) {
            proxy.remove();
            return false;
        }
        leashes.put(victim.getUniqueId(), new Leash(victim, proxy));
        // Otherwise the server kicks them for flying when they're left dangling off the lead
        victim.setAllowFlight(true);
        if (TIE_SOUND != null)
            victim.getWorld().playSound(victim.getLocation(), TIE_SOUND, 1F, 1F);
        return true;
    }

    /**
     * Takes the victim off the lead, if they're on one
     */
    public void release(Player victim) {
        final Leash leash = leashes.remove(victim.getUniqueId());
        if (leash == null) return;
        if (leash.proxy.isValid()) {
            if (leash.proxy.isLeashed()) {
                leash.proxy.setLeashHolder(null);
                if (UNTIE_SOUND != null)
                    victim.getWorld().playSound(victim.getLocation(), UNTIE_SOUND, 1F, 1F);
            }
            leash.proxy.remove();
        }
        if (victim.isOnline() && !leash.hadAllowFlight) {
            victim.setFlying(false);
            victim.setAllowFlight(false);
        }
    }

    public void shutdown() {
        task.cancel();
        new ArrayList<>(leashes.values()).forEach(leash -> release(leash.victim));
    }

    private void tick() {
        for (Leash leash : new ArrayList<>(leashes.values())) {
            final Player victim = leash.victim;
            final Chicken proxy = leash.proxy;
            // The lead can come off in plenty of vanilla ways (snapping, the knot getting broken, shears, the holder
            // logging off...), so check every tick rather than relying on events
            if (!victim.isOnline() || victim.isDead() || !proxy.isValid() || !proxy.isLeashed()) {
                release(victim);
                continue;
            }
            final Entity holder;
            try {
                holder = proxy.getLeashHolder();
            } catch (IllegalStateException e) {
                release(victim);
                continue;
            }
            if (!holder.isValid() || !holder.getWorld().equals(victim.getWorld())
                    || (holder instanceof Player player && (!player.isOnline() || player.getGameMode() == GameMode.SPECTATOR))) {
                release(victim);
                continue;
            }

            proxy.teleport(attachPoint(victim));

            final Location anchor = anchor(holder);
            final Vector toHolder = anchor.toVector().subtract(attachPoint(victim).toVector());
            final double distance = toHolder.length();
            if (distance > MAX_DISTANCE) {
                release(victim);
                continue;
            }
            if (distance <= SLACK) continue;

            // Only pull when they're past the slack: velocity replaces the client's own movement, so pulling all the
            // time would leave them unable to walk
            final double strength = Math.min(MAX_PULL, PULL_BASE + (distance - SLACK) * PULL_PER_BLOCK);
            final Vector pull = toHolder.normalize().multiply(strength);
            // A little lift so ground friction doesn't eat the pull
            if (victim.isOnGround())
                pull.setY(Math.max(pull.getY(), 0.1));
            victim.setVelocity(pull);
            victim.setFallDistance(0);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEntityEvent event) {
        // Fires once per hand, only act on the main hand one or the off hand one would undo it right away
        final Player clicker = event.getPlayer();
        final Player victim = victimOf(event.getRightClicked());
        if (victim == null) return;
        final Leash leash = leashes.get(victim.getUniqueId());
        if (leash == null && (clicker.getInventory().getItemInMainHand().getType() != Material.LEAD || !clicker.hasPermission(PERMISSION)))
            return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) return;

        if (leash != null) {
            // Like with mobs, whoever holds the lead lets go by right-clicking them
            if (leash.proxy.isLeashed() && clicker.equals(leash.proxy.getLeashHolder()))
                release(victim);
            return;
        }
        leash(victim, clicker);
    }

    /**
     * The player behind the clicked entity: the player themselves, or the player a proxy chicken belongs to
     */
    private Player victimOf(Entity entity) {
        if (entity instanceof Player player)
            return player;
        if (entity instanceof Chicken)
            for (Leash leash : leashes.values())
                if (leash.proxy.equals(entity))
                    return leash.victim;
        return null;
    }

    private boolean isProxy(Entity entity) {
        if (!(entity instanceof Chicken)) return false;
        for (Leash leash : leashes.values())
            if (leash.proxy.equals(entity))
                return true;
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(EntityDropItemEvent event) {
        // No leads when it comes off (leads are never used up) and no eggs either
        if (isProxy(event.getEntity()))
            event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (isProxy(event.getEntity()))
            event.setCancelled(true);
    }

    @EventHandler
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        // Flight is only allowed so they don't get kicked while dangling, they don't get to actually fly
        final Leash leash = leashes.get(event.getPlayer().getUniqueId());
        if (leash != null && !leash.hadAllowFlight && event.isFlying())
            event.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        release(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        release(event.getEntity());
    }

    @EventHandler
    public void onChangeWorld(PlayerChangedWorldEvent event) {
        release(event.getPlayer());
    }

    private static Location attachPoint(Player victim) {
        return victim.getLocation().add(0, victim.getHeight() * ATTACH_HEIGHT, 0);
    }

    private static Location anchor(Entity holder) {
        if (holder instanceof Player player)
            return player.getLocation().add(0, player.getHeight() * ATTACH_HEIGHT, 0);
        return holder.getLocation();
    }

}
