package me.pafias.pranker.pranks.modules.horror;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ThreadLocalRandom;

public final class HorrorUtil {

    public static final double EYE_HEIGHT = 1.62;

    private HorrorUtil() {
    }

    public static ThreadLocalRandom random() {
        return ThreadLocalRandom.current();
    }

    public static double random(double min, double max) {
        return min >= max ? min : random().nextDouble(min, max);
    }

    public static long randomMillis(int minSeconds, int maxSeconds) {
        return (long) (random(minSeconds, maxSeconds) * 1000);
    }

    /**
     * The player's horizontal look direction (normalized)
     */
    public static Vector horizontalDirection(Location location) {
        final double yaw = Math.toRadians(location.getYaw());
        return new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
    }

    /**
     * Finds a spot to stand on near the given Y (solid block below, two passable blocks above)
     *
     * @return the feet Y, or null if there's none within range
     */
    @Nullable
    public static Integer findGround(World world, double x, double z, int aroundY, int range) {
        final int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!world.isChunkLoaded(bx >> 4, bz >> 4)) return null;
        for (int i = 0; i <= range * 2; i++) {
            final int y = aroundY + ((i % 2 == 0) ? i / 2 : -(i / 2 + 1));
            if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) continue;
            final Block below = world.getBlockAt(bx, y - 1, bz);
            final Block feet = world.getBlockAt(bx, y, bz);
            final Block head = world.getBlockAt(bx, y + 1, bz);
            if (below.getType().isSolid() && feet.isPassable() && !feet.isLiquid() && head.isPassable() && !head.isLiquid())
                return y;
        }
        return null;
    }

    /**
     * A standing spot around the player
     *
     * @param yawOffset degrees relative to where the player is looking (0 = in front, 180 = behind)
     */
    @Nullable
    public static Location groundAround(Player player, double distance, double yawOffset, int yRange) {
        final Location base = player.getLocation();
        final Vector direction = horizontalDirection(base).rotateAroundY(-Math.toRadians(yawOffset));
        final Location target = base.clone().add(direction.multiply(distance));
        final Integer y = findGround(base.getWorld(), target.getX(), target.getZ(), base.getBlockY(), yRange);
        if (y == null) return null;
        return new Location(base.getWorld(), Math.floor(target.getX()) + 0.5, y, Math.floor(target.getZ()) + 0.5);
    }

    /**
     * @return the angle in degrees between where the player looks and the target
     */
    public static double angleTo(Player player, Location target) {
        final Location eye = player.getEyeLocation();
        final Vector to = target.toVector().subtract(eye.toVector());
        if (to.lengthSquared() < 1.0E-6) return 0;
        return Math.toDegrees(eye.getDirection().angle(to));
    }

    public static boolean hasLineOfSight(Player player, Location target) {
        final Location eye = player.getEyeLocation();
        if (target.getWorld() != eye.getWorld()) return false;
        final Vector to = target.toVector().subtract(eye.toVector());
        final double distance = to.length();
        if (distance < 0.5) return true;
        return eye.getWorld().rayTraceBlocks(eye, to.normalize(), distance, FluidCollisionMode.NEVER, true) == null;
    }

    public static double horizontalDistance(Location a, Location b) {
        final double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * Sets the yaw/pitch of from so it looks at the target
     */
    public static Location lookAt(Location from, Location target) {
        final Vector dir = target.toVector().subtract(from.toVector());
        from.setYaw((float) Math.toDegrees(Math.atan2(-dir.getX(), dir.getZ())));
        from.setPitch((float) Math.toDegrees(-Math.atan2(dir.getY(), Math.sqrt(dir.getX() * dir.getX() + dir.getZ() * dir.getZ()))));
        return from;
    }

}
