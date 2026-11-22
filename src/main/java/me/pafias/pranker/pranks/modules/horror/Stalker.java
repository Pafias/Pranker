package me.pafias.pranker.pranks.modules.horror;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import me.pafias.pranker.Pranker;
import me.pafias.pranker.utils.FakeNpc;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

import static me.pafias.pranker.pranks.modules.horror.HorrorUtil.*;

/**
 * A fake player only the victim can see.
 * <ul>
 *     <li>WATCHING: stands far away at the edge of their view and vanishes once they look at it or come close</li>
 *     <li>BEHIND: follows a few blocks behind them, footsteps and all, and vanishes when they turn around</li>
 *     <li>RUSH: appears in front of them, stares, then sprints into their face</li>
 * </ul>
 */
public class Stalker {

    public enum Mode {WATCHING, BEHIND, RUSH}

    private enum RushPhase {APPEAR, STARE, CHARGE, HIT}

    public interface Listener {
        /**
         * The stalker disappeared
         *
         * @param spottedAt where it was when the player saw it, or null if it left unseen
         */
        void onEnd(Mode mode, @Nullable Location spottedAt);

        /**
         * The rush reached the player's face
         */
        void onRushHit(Location at);
    }

    private final Pranker plugin = Pranker.get();
    private final Player player;
    private final PlayerProfile profile;
    private final boolean shadow;
    private final Listener listener;
    private final String teamName;

    private FakeNpc npc;
    private Location location;
    private Mode mode;
    private int age, lifetime, lookTicks, awayTicks, seenTicks, stillTicks;
    private double spawnDistance;
    private Location lastPlayerPos;
    private RushPhase phase;
    private int phaseTicks;

    public Stalker(Player player, PlayerProfile profile, boolean shadow, Listener listener) {
        this.player = player;
        this.profile = profile;
        this.shadow = shadow;
        this.listener = listener;
        this.teamName = "pr" + Integer.toHexString(profile.getId().hashCode());
    }

    public boolean isActive() {
        return npc != null;
    }

    @Nullable
    public Mode getMode() {
        return mode;
    }

    @Nullable
    public Location getLocation() {
        return location == null ? null : location.clone();
    }

    /**
     * The heartbeat goes silent while it stares before a rush
     */
    public boolean isHeartbeatAudible() {
        return isActive() && (mode != Mode.RUSH || phase == RushPhase.CHARGE);
    }

    public boolean isCharging() {
        return mode == Mode.RUSH && phase == RushPhase.CHARGE;
    }

    public boolean spawnWatching(double distance) {
        if (isActive()) return false;
        for (int attempt = 0; attempt < 16; attempt++) {
            final double side = random().nextBoolean() ? 1 : -1;
            final Location loc = groundAround(player, distance + random(0, 6), side * random(25, 50), 12);
            if (loc == null || !hasLineOfSight(player, loc.clone().add(0, EYE_HEIGHT, 0))) continue;
            spawn(loc, Mode.WATCHING);
            spawnDistance = horizontalDistance(loc, player.getLocation());
            lifetime = 60 * 20;
            return true;
        }
        return false;
    }

    public boolean spawnBehind() {
        if (isActive()) return false;
        for (int attempt = 0; attempt < 10; attempt++) {
            final Location loc = groundAround(player, random(4, 6.5), 180 + random(-25, 25), 3);
            if (loc == null || angleTo(player, loc.clone().add(0, 1, 0)) < 100) continue;
            spawn(loc, Mode.BEHIND);
            lifetime = (int) random(30, 45) * 20;
            return true;
        }
        return false;
    }

    public boolean startRush() {
        if (isActive()) return false;
        for (int attempt = 0; attempt < 16; attempt++) {
            final Location loc = groundAround(player, random(10, 13), random(-15, 15), 4);
            if (loc == null || !hasLineOfSight(player, loc.clone().add(0, EYE_HEIGHT, 0))) continue;
            spawn(loc, Mode.RUSH);
            phase = RushPhase.APPEAR;
            phaseTicks = 0;
            return true;
        }
        return false;
    }

    private void spawn(Location loc, Mode mode) {
        lookAt(loc, player.getEyeLocation().subtract(0, EYE_HEIGHT, 0));
        loc.setPitch(0);
        this.location = loc;
        this.mode = mode;
        age = lookTicks = awayTicks = seenTicks = stillTicks = 0;
        lastPlayerPos = player.getLocation();

        // Hide the nametag
        sendPacket(new WrapperPlayServerTeams(teamName, WrapperPlayServerTeams.TeamMode.REMOVE, Optional.empty()));
        sendPacket(new WrapperPlayServerTeams(teamName, WrapperPlayServerTeams.TeamMode.CREATE,
                new WrapperPlayServerTeams.ScoreBoardTeamInfo(
                        Component.empty(), Component.empty(), Component.empty(),
                        WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.NEVER,
                        NamedTextColor.WHITE, WrapperPlayServerTeams.OptionData.NONE
                ), profile.getName()));

        npc = new FakeNpc(plugin.getPacketHandler(), SpigotReflectionUtil.generateEntityId(), profile, Component.empty(), loc);
        npc.spawn(player);
        if (shadow)
            plugin.getPacketHandler().changeEquipment(player, npc,
                    new Equipment(EquipmentSlot.CHEST_PLATE, blackArmor(Material.LEATHER_CHESTPLATE)),
                    new Equipment(EquipmentSlot.LEGGINGS, blackArmor(Material.LEATHER_LEGGINGS)),
                    new Equipment(EquipmentSlot.BOOTS, blackArmor(Material.LEATHER_BOOTS)));
    }

    private static com.github.retrooper.packetevents.protocol.item.ItemStack blackArmor(Material material) {
        final ItemStack item = new ItemStack(material);
        final LeatherArmorMeta meta = (LeatherArmorMeta) item.getItemMeta();
        meta.setColor(Color.fromRGB(0x0B0B0B));
        item.setItemMeta(meta);
        return SpigotConversionUtil.fromBukkitItemStack(item);
    }

    public void tick() {
        if (npc == null) return;
        age++;
        if (!player.isOnline() || player.getWorld() != location.getWorld()
                || location.distanceSquared(player.getLocation()) > 100 * 100) {
            end(null);
            return;
        }

        final Location playerPos = player.getLocation();
        stillTicks = playerPos.distanceSquared(lastPlayerPos) < 0.0025 ? stillTicks + 1 : 0;
        lastPlayerPos = playerPos;

        switch (mode) {
            case WATCHING -> tickWatching();
            case BEHIND -> tickBehind();
            case RUSH -> tickRush();
        }
    }

    private void tickWatching() {
        if (age % 2 == 0) face(0);
        final Location head = location.clone().add(0, EYE_HEIGHT, 0);
        final double angle = angleTo(player, head);
        final boolean visible = hasLineOfSight(player, head);

        // Looked straight at it for a moment, or walked towards it
        lookTicks = angle < 10 && visible ? lookTicks + 1 : Math.max(0, lookTicks - 1);
        if (lookTicks >= 8 || horizontalDistance(location, player.getLocation()) < Math.max(12, spawnDistance * 0.5)) {
            end(location.clone());
            return;
        }
        // Not there anymore once they look back
        awayTicks = angle > 75 ? awayTicks + 1 : 0;
        if (awayTicks > 60 || age > lifetime)
            end(null);
    }

    private void tickBehind() {
        if (age % 2 == 0) face(0);
        final Location head = location.clone().add(0, EYE_HEIGHT, 0);
        if (angleTo(player, head) < 35 && hasLineOfSight(player, head)) {
            // Only visible for a split second
            if (++seenTicks >= 3) {
                end(location.clone());
                return;
            }
        }

        final double distance = horizontalDistance(location, player.getLocation());
        if (age % 4 == 0 && distance > 5.5)
            step(Math.min(0.9, distance - 4.5), 0.25f);
        else if (stillTicks > 40 && distance > 2.8 && random().nextInt(80) == 0)
            step(0.6, 0.3f); // creeps closer while they stand still

        if (age > lifetime)
            end(null);
    }

    private void tickRush() {
        phaseTicks++;
        switch (phase) {
            case APPEAR -> {
                face(0);
                final Location head = location.clone().add(0, EYE_HEIGHT, 0);
                if ((angleTo(player, head) < 30 && hasLineOfSight(player, head)) || phaseTicks > 100)
                    nextPhase(RushPhase.STARE);
            }
            case STARE -> {
                // Stares at the ground, then snaps its head up at them
                if (phaseTicks < 14) face(75);
                else face(0);
                if (phaseTicks >= 22)
                    nextPhase(RushPhase.CHARGE);
            }
            case CHARGE -> {
                final double distance = horizontalDistance(location, player.getLocation());
                if (distance <= 1.6 || phaseTicks > 60) {
                    hit();
                    return;
                }
                step(Math.min(0.95, distance - 1.2), phaseTicks % 2 == 0 ? 0.7f : 0);
            }
            case HIT -> {
                if (phaseTicks >= 10)
                    end(null);
            }
        }
    }

    private void nextPhase(RushPhase phase) {
        this.phase = phase;
        phaseTicks = 0;
    }

    private void hit() {
        // Right in their face, wherever they're looking
        final Location eye = player.getEyeLocation();
        final Location face = eye.clone().add(eye.getDirection().multiply(0.55));
        final Location loc = face.clone().subtract(0, EYE_HEIGHT, 0);
        lookAt(loc, eye.clone().subtract(0, EYE_HEIGHT, 0));
        location = loc;
        npc.teleport(loc);
        plugin.getPacketHandler().rotate(player, npc, loc.getYaw(), 0);
        nextPhase(RushPhase.HIT);
        listener.onRushHit(face);
    }

    /**
     * Walks towards the player, staying on the ground
     */
    private void step(double length, float footstepVolume) {
        if (length <= 0) return;
        final Location target = player.getLocation();
        final org.bukkit.util.Vector dir = target.toVector().subtract(location.toVector()).setY(0);
        if (dir.lengthSquared() < 1.0E-4) return;
        final Location next = location.clone().add(dir.normalize().multiply(length));
        final Integer y = findGround(next.getWorld(), next.getX(), next.getZ(), next.getBlockY(), 2);
        if (y != null) next.setY(y);
        lookAt(next, player.getEyeLocation().subtract(0, EYE_HEIGHT, 0));
        next.setPitch(0);
        location = next;
        npc.teleport(next);
        plugin.getPacketHandler().rotate(player, npc, next.getYaw(), 0);
        if (footstepVolume > 0) footstep(footstepVolume);
    }

    private void footstep(float volume) {
        final Sound sound = location.clone().subtract(0, 0.5, 0).getBlock().getBlockData().getSoundGroup().getStepSound();
        player.playSound(location, sound, SoundCategory.PLAYERS, volume, 1f);
    }

    /**
     * @param pitch fixed head pitch, or 0 to look at the player's eyes
     */
    private void face(float pitch) {
        final Location from = location.clone().add(0, EYE_HEIGHT, 0);
        lookAt(from, player.getEyeLocation());
        plugin.getPacketHandler().rotate(player, npc, from.getYaw(), pitch != 0 ? pitch : from.getPitch());
    }

    private void end(@Nullable Location spottedAt) {
        final Mode endedMode = mode;
        despawn();
        if (endedMode != null)
            listener.onEnd(endedMode, spottedAt);
    }

    /**
     * Removes it without notifying the listener
     */
    public void despawn() {
        if (npc != null && player.isOnline())
            npc.destroy(player);
        npc = null;
        mode = null;
        phase = null;
        location = null;
    }

    public void stop() {
        despawn();
        if (player.isOnline())
            sendPacket(new WrapperPlayServerTeams(teamName, WrapperPlayServerTeams.TeamMode.REMOVE, Optional.empty()));
    }

    private void sendPacket(com.github.retrooper.packetevents.wrapper.PacketWrapper<?> packet) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(player, packet);
    }

}
