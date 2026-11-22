package me.pafias.pranker.pranks.modules.horror;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.Component;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import me.pafias.putils.Tasks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.type.Door;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.function.Predicate;

import static me.pafias.pranker.pranks.modules.horror.HorrorUtil.*;

/**
 * Block changes only the victim sees. Every change is tracked and undone later (or when the prank stops).
 */
public class FakeWorld {

    private static final Set<Material> LIGHTS = EnumSet.of(Material.TORCH, Material.WALL_TORCH,
            Material.SOUL_TORCH, Material.SOUL_WALL_TORCH, Material.LANTERN, Material.SOUL_LANTERN);
    private static final Set<Material> CHESTS = EnumSet.of(Material.CHEST, Material.TRAPPED_CHEST, Material.ENDER_CHEST);
    // Block break particles, named BLOCK_CRACK before 1.20.5
    private static final Particle BLOCK_PARTICLE = particle("BLOCK", "BLOCK_CRACK");
    private static final long FORCE_RESTORE_AFTER = 2 * 60 * 1000;

    private final Player player;
    private final List<Change> changes = new ArrayList<>();
    // Cracks currently shown, by the fake breaker id the client keys them by
    private final Map<Integer, Location> cracks = new HashMap<>();
    private final List<BukkitTask> tasks = new ArrayList<>();

    public FakeWorld(Player player) {
        this.player = player;
    }

    private static final class Change {
        private final List<Block> blocks;
        private final long restoreAt;
        private final boolean waitUntilOutOfView;
        private final Runnable restore;
        private final long forceAt;
        // Gone as soon as they look away after having seen it
        private boolean vanishAfterSeen, seen;

        private Change(List<Block> blocks, long restoreAt, boolean waitUntilOutOfView, Runnable restore) {
            this(blocks, restoreAt, waitUntilOutOfView, restoreAt + FORCE_RESTORE_AFTER, restore);
        }

        private Change(List<Block> blocks, long restoreAt, boolean waitUntilOutOfView, long forceAt, Runnable restore) {
            this.blocks = blocks;
            this.restoreAt = restoreAt;
            this.waitUntilOutOfView = waitUntilOutOfView;
            this.forceAt = forceAt;
            this.restore = restore;
        }
    }

    public void tick(long now) {
        changes.removeIf(change -> {
            final boolean visible = change.blocks.stream().anyMatch(this::inView);
            if (change.vanishAfterSeen) {
                if (visible) change.seen = true;
                else if (change.seen) {
                    change.restore.run();
                    return true;
                }
            }
            if (now < change.restoreAt) return false;
            if (change.waitUntilOutOfView && now < change.forceAt && visible) return false;
            change.restore.run();
            return true;
        });
    }

    public void restoreAll() {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        cracks.forEach((id, at) -> {
            if (player.isOnline() && at.getWorld() == player.getWorld()) player.sendBlockDamage(at, 0, id);
        });
        cracks.clear();
        changes.forEach(change -> change.restore.run());
        changes.clear();
    }

    /**
     * The world change was discarded by the client (respawn / world change)
     */
    public void forget() {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        cracks.clear();
        changes.clear();
    }

    /**
     * A nearby door swings open, and closes again a few seconds later
     */
    public boolean openDoor(long now) {
        final List<Block> doors = find(20, 5, b -> Tag.DOORS.isTagged(b.getType()) && b.getBlockData() instanceof Door door
                && door.getHalf() == Bisected.Half.BOTTOM && !door.isOpen(), 5, 20, 50, 360);
        if (doors.isEmpty()) return false;
        final Block bottom = doors.get(random().nextInt(doors.size()));
        final Block top = bottom.getRelative(BlockFace.UP);
        if (!(top.getBlockData() instanceof Door)) return false;

        sendOpen(bottom, true);
        sendOpen(top, true);
        final boolean iron = bottom.getType() == Material.IRON_DOOR;
        player.playSound(bottom.getLocation().add(0.5, 0.5, 0.5), iron ? Sound.BLOCK_IRON_DOOR_OPEN : Sound.BLOCK_WOODEN_DOOR_OPEN, SoundCategory.BLOCKS, 1f, 0.9f);
        changes.add(new Change(List.of(bottom, top), now + randomMillis(3, 10), false, () -> {
            sendReal(bottom);
            sendReal(top);
            if (bottom.getBlockData() instanceof Door door && !door.isOpen() && sameWorld(bottom))
                player.playSound(bottom.getLocation().add(0.5, 0.5, 0.5), iron ? Sound.BLOCK_IRON_DOOR_CLOSE : Sound.BLOCK_WOODEN_DOOR_CLOSE, SoundCategory.BLOCKS, 1f, 0.9f);
        }));
        return true;
    }

    private void sendOpen(Block block, boolean open) {
        final Door data = (Door) block.getBlockData().clone();
        data.setOpen(open);
        player.sendBlockChange(block.getLocation(), data);
    }

    /**
     * Torches / lanterns behind the player go out. They come back once the player isn't looking at them.
     */
    public boolean torchesOut(long now, int amount) {
        final List<Block> lights = find(14, 6, b -> LIGHTS.contains(b.getType()), 3, 14, 100, 360);
        if (lights.isEmpty()) return false;
        Collections.shuffle(lights);
        final List<Block> chosen = List.copyOf(lights.subList(0, Math.min(amount, lights.size())));
        final BlockData air = Material.AIR.createBlockData();
        chosen.forEach(b -> player.sendBlockChange(b.getLocation(), air));
        changes.add(new Change(chosen, now + randomMillis(120, 240), true, () -> chosen.forEach(this::sendReal)));
        return true;
    }

    /**
     * A nearby chest opens and closes by itself
     */
    public boolean openChest(long now) {
        final List<Block> chests = find(12, 4, b -> CHESTS.contains(b.getType()), 3, 12, 0, 360);
        if (chests.isEmpty()) return false;
        final Block chest = chests.get(random().nextInt(chests.size()));
        final boolean ender = chest.getType() == Material.ENDER_CHEST;
        final int typeId = SpigotConversionUtil.fromBukkitBlockData(chest.getBlockData()).getType().getMapped()
                .getId(PacketEvents.getAPI().getServerManager().getVersion().toClientVersion());
        final Vector3i pos = new Vector3i(chest.getX(), chest.getY(), chest.getZ());
        final Location center = chest.getLocation().add(0.5, 0.5, 0.5);

        PacketEvents.getAPI().getPlayerManager().sendPacket(player, new WrapperPlayServerBlockAction(pos, 1, 1, typeId));
        player.playSound(center, ender ? Sound.BLOCK_ENDER_CHEST_OPEN : Sound.BLOCK_CHEST_OPEN, SoundCategory.BLOCKS, 0.8f, 0.9f);
        changes.add(new Change(List.of(chest), now + randomMillis(1, 3), false, () -> {
            if (!sameWorld(chest)) return;
            PacketEvents.getAPI().getPlayerManager().sendPacket(player, new WrapperPlayServerBlockAction(pos, 1, 0, typeId));
            player.playSound(center, ender ? Sound.BLOCK_ENDER_CHEST_CLOSE : Sound.BLOCK_CHEST_CLOSE, SoundCategory.BLOCKS, 0.8f, 0.9f);
        }));
        return true;
    }

    /**
     * A sign out of view changes. Subtle: the text is just gone. Obvious: it talks to them.
     */
    public boolean changeSign(long now, boolean obvious) {
        final List<Block> signs = find(16, 6, b -> Tag.SIGNS.isTagged(b.getType()), 3, 16, 60, 360);
        if (signs.isEmpty()) return false;
        final Block sign = signs.get(random().nextInt(signs.size()));

        final List<Component> lines;
        if (!obvious) {
            lines = List.of(Component.empty(), Component.empty(), Component.empty(), Component.empty());
        } else {
            final String[][] messages = {
                    {"", "I SEE YOU", "", ""},
                    {"", "BEHIND YOU", "", ""},
                    {"", "turn around", "", ""},
                    {"DON'T", "LOOK", "BACK", ""},
                    {"", player.getName().toUpperCase(Locale.ROOT), "", ""},
            };
            lines = Arrays.stream(messages[random().nextInt(messages.length)]).map(s -> (Component) Component.text(s)).toList();
        }
        player.sendSignChange(sign.getLocation(), lines);
        changes.add(new Change(List.of(sign), now + randomMillis(120, 240), true, () -> {
            if (sameWorld(sign) && sign.getState() instanceof TileState state)
                player.sendBlockUpdate(sign.getLocation(), state);
        }));
        return true;
    }

    /**
     * Something appears where the player stood a while ago. Subtle: a torch. Obvious: a skull staring at them.
     */
    public boolean leaveBehind(long now, Location where, boolean obvious) {
        if (!sameWorld(where.getBlock())) return false;
        final Block block = where.getBlock();
        if (!block.getType().isAir() || !block.getRelative(BlockFace.DOWN).getType().isSolid()) return false;
        final Location center = block.getLocation().add(0.5, 0.5, 0.5);
        if (center.distanceSquared(player.getLocation()) < 12 * 12 || angleTo(player, center) < 70) return false;

        final BlockData data;
        if (obvious) {
            final Rotatable skull = (Rotatable) Material.SKELETON_SKULL.createBlockData();
            skull.setRotation(faceTowards(center, player.getLocation()));
            data = skull;
        } else {
            data = Material.TORCH.createBlockData();
        }
        player.sendBlockChange(block.getLocation(), data);
        // Gone the moment they look away from it, or after a minute or so
        final long restoreAt = now + randomMillis(45, 90);
        final Change change = new Change(List.of(block), restoreAt, true, restoreAt + 30_000, () -> sendReal(block));
        change.vanishAfterSeen = true;
        changes.add(change);
        return true;
    }

    /**
     * A few blocks in front of them crack for a second, like something is breaking them, then they're fine again
     */
    public int crackBlocks(int min, int max) {
        // Close enough to actually see the cracks in the dark
        final List<Block> exposed = find(7, 3, this::crackable, 2, 7, 0, 40);
        if (exposed.isEmpty()) return 0;
        final Block center = exposed.get(random().nextInt(exposed.size()));
        final List<Block> cluster = new ArrayList<>(exposed.stream()
                .filter(b -> b.getLocation().distanceSquared(center.getLocation()) <= 2 * 2).toList());
        Collections.shuffle(cluster);
        final List<Block> chosen = cluster.subList(0, Math.min(cluster.size(), random().nextInt(min, max + 1)));
        for (int i = 0; i < chosen.size(); i++)
            crack(chosen.get(i), i * random().nextInt(2, 5), random(0.75, 1.0), random().nextInt(30, 45));
        return chosen.size();
    }

    /**
     * Cracks run along the floor towards them, as if something invisible is walking up to them
     */
    public int crackTrail() {
        final Location start = groundAround(player, random(9, 12), random(-25, 25), 3);
        if (start == null || !hasLineOfSight(player, start.clone().add(0, 0.5, 0))) return 0;
        final Location end = player.getLocation();
        final org.bukkit.util.Vector step = end.toVector().subtract(start.toVector()).setY(0);
        final int steps = (int) step.length() - 2;
        if (steps < 4) return 0;
        step.normalize();
        int delay = 0, cracked = 0;
        Integer lastY = start.getBlockY();
        for (int i = 0; i < steps; i++) {
            final Location at = start.clone().add(step.clone().multiply(i));
            final Integer y = findGround(at.getWorld(), at.getX(), at.getZ(), lastY, 2);
            if (y == null) break;
            lastY = y;
            final Block floor = at.getWorld().getBlockAt(at.getBlockX(), y - 1, at.getBlockZ());
            if (!floor.getType().isOccluding()) continue;
            crack(floor, delay, 1.0, 30);
            delay += 6;
            cracked++;
        }
        return cracked;
    }

    private static Particle particle(String... names) {
        for (String name : names)
            try {
                return Particle.valueOf(name);
            } catch (IllegalArgumentException ignored) {
            }
        return null;
    }

    private boolean crackable(Block block) {
        if (!block.getType().isOccluding()) return false;
        for (BlockFace face : new BlockFace[]{BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.DOWN})
            // Visible from that side (air, but also grass, flowers, snow, torches...)
            if (!block.getRelative(face).getType().isOccluding()) return true;
        return false;
    }

    /**
     * Cracks the block up to the given progress over a few ticks, holds it, then removes the cracks
     */
    private void crack(Block block, int delay, double progress, int holdTicks) {
        final Location at = block.getLocation();
        final int id = SpigotReflectionUtil.generateEntityId();
        final int growTicks = 6;
        for (int t = 0; t <= growTicks; t++) {
            final float value = (float) (progress * t / growTicks);
            final boolean first = t == 0;
            tasks.add(Tasks.runLaterSync(delay + t, () -> {
                if (!sameWorld(block)) return;
                if (first) {
                    cracks.put(id, at);
                    final Location center = at.clone().add(0.5, 0.5, 0.5);
                    final Sound hit = block.getBlockData().getSoundGroup().getHitSound();
                    player.playSound(center, hit, SoundCategory.BLOCKS, 0.9f, 0.6f);
                    if (BLOCK_PARTICLE != null)
                        player.spawnParticle(BLOCK_PARTICLE, center, 6, 0.3, 0.3, 0.3, 0, block.getBlockData());
                }
                player.sendBlockDamage(at, value, id);
            }));
        }
        tasks.add(Tasks.runLaterSync(delay + growTicks + holdTicks, () -> {
            cracks.remove(id);
            if (sameWorld(block)) player.sendBlockDamage(at, 0, id);
        }));
        tasks.removeIf(task -> task.isCancelled() || !Bukkit.getScheduler().isQueued(task.getTaskId()));
    }

    private static BlockFace faceTowards(Location from, Location to) {
        final double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ();
        if (Math.abs(dx) > Math.abs(dz)) return dx > 0 ? BlockFace.EAST : BlockFace.WEST;
        return dz > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    private boolean inView(Block block) {
        return sameWorld(block) && angleTo(player, block.getLocation().add(0.5, 0.5, 0.5)) < 70
                && block.getLocation().distanceSquared(player.getLocation()) < 48 * 48;
    }

    private boolean sameWorld(Block block) {
        return player.isOnline() && block.getWorld() == player.getWorld();
    }

    private void sendReal(Block block) {
        if (sameWorld(block))
            player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    private boolean isChanged(Block block) {
        return changes.stream().anyMatch(change -> change.blocks.contains(block));
    }

    /**
     * Blocks around the player matching the filter, within a distance range and angle (from their look direction) range
     */
    private List<Block> find(int radius, int yRadius, Predicate<Block> filter, double minDistance, double maxDistance,
                             double minAngle, double maxAngle) {
        final List<Block> found = new ArrayList<>();
        final Location base = player.getLocation();
        final Block origin = base.getBlock();
        for (int x = -radius; x <= radius; x++)
            for (int z = -radius; z <= radius; z++) {
                if (!base.getWorld().isChunkLoaded((origin.getX() + x) >> 4, (origin.getZ() + z) >> 4)) continue;
                for (int y = -yRadius; y <= yRadius; y++) {
                    final Block block = origin.getRelative(x, y, z);
                    if (block.getType().isAir() || !filter.test(block) || isChanged(block)) continue;
                    final double distance = block.getLocation().add(0.5, 0.5, 0.5).distance(base);
                    if (distance < minDistance || distance > maxDistance) continue;
                    final double angle = angleTo(player, block.getLocation().add(0.5, 0.5, 0.5));
                    if (angle < minAngle || angle > maxAngle) continue;
                    found.add(block);
                }
            }
        return found;
    }

}
