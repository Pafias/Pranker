package me.pafias.pranker.pranks.modules;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import me.pafias.pranker.Victim;
import me.pafias.pranker.pranks.Prank;
import me.pafias.pranker.pranks.Pranks;
import me.pafias.pranker.utils.FakeNpc;
import me.pafias.putils.Tasks;
import me.pafias.putils.builders.PlayerProfileBuilder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.regex.Pattern;

import static me.pafias.pranker.pranks.modules.horror.HorrorUtil.*;

/**
 * A fake player only the victim (and whoever started the prank) can see, always standing some distance away and staring at them. It never runs, it
 * just walks after them, and somehow it's always there again once they look away. Walk up to it and it backs off
 * into cover, still staring, and is behind them again once it's out of sight
 */
public class StalkerPrank extends Prank {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final double MAX_DISTANCE = 20;
    // Fog closes in well before the edge of the loaded chunks, especially on low render distances
    private static final double VISIBLE_FRACTION = 0.55;
    // Vanilla walking speed, in blocks per tick
    private static final double WALK_SPEED = 0.2158;
    // Following speeds up the further behind it is, so it settles into their pace instead of stopping and starting.
    // Walking speed once it's this many blocks behind
    private static final double FOLLOW_EASING = 0.35;
    private static final double MIN_FOLLOW_STEP = 0.01;
    // Staring right at it for this long makes it flash a sword, a moment in each hand
    private static final int STARE_TICKS = 5 * 20;
    private static final double STARE_ANGLE = 12;
    private static final int FLASH_TICKS = 10;
    // How far behind it may fall while out of sight before it just shows up closer again
    private static final double LEFT_BEHIND = 1.75;
    // Further than this, or in another world, and it gets placed again no matter what
    private static final double LOST_DISTANCE = 64;
    // Closer than this and they'd walk right into it, so it's gone no matter what
    private static final double TOO_CLOSE = 1.5;
    // Coming closer than this fraction of its usual distance, however slowly, makes it back off too
    private static final double CREPT_UP = 0.6;
    // A player moving this much in one tick got teleported
    private static final double TELEPORT_DISTANCE = 8;
    // Closing in by this much within APPROACH_TICKS while facing it counts as walking up to it
    private static final double APPROACH_DISTANCE = 3;
    private static final int APPROACH_TICKS = 30;
    private static final double APPROACH_ANGLE = 60;
    // Sprinting at it gets noticed right away: closing in this fast over the last few ticks
    private static final double RUSH_SPEED = 0.15;
    private static final int RUSH_TICKS = 5;
    // Planned for as their top speed while sprinting, sprint-jumping included
    private static final double SPRINT_SPEED = 0.36;
    // It has to be out of sight while they're still at least this far from where it hides
    private static final double SAFE_GAP = 8;
    // Cover search: longest walk it considers, how many blocks it may look at, and how close the walk may take it to
    // the player
    private static final double MAX_PATH_LENGTH = 24;
    private static final int MAX_SEARCH_NODES = 2500;
    private static final double KEEP_AWAY = 6;
    // Its walk to cover may take it at most this much closer to them than it already is
    private static final double MAX_CLOSER = 2;
    private static final int MAX_DROP = 3;
    // Spacing of the points it walks along
    private static final double PATH_STEP = 0.5;
    // Speeds up to reach cover before they catch it, up to this
    private static final double MAX_RETREAT_SPEED = 2.5;
    // With no cover it backs straight off, this much faster than they're coming
    private static final double FLEE_MARGIN = 1.15;
    // Out of their view by more than this counts as unseen
    private static final double FIELD_OF_VIEW = 100;
    // Their client shows entities this many ticks behind where the server has them
    private static final int INTERPOLATION_TICKS = 3;
    private static final int MAX_LAG_TICKS = 10;
    private static final int MAX_RETREAT_TICKS = 300;
    // They stopped coming at it for this long, so it stops backing off and goes back to stalking
    private static final int CALM_TICKS = 40;
    private static final double CALM_SPEED = 0.02;
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    // Feet, chest and the top of the head, each down the middle and at both shoulders. It's hidden once none of them
    // can be seen, so no arm sticks out from behind a tree
    private static final double[] BODY_HEIGHTS = {0.1, 0.9, 1.75};
    private static final double[] BODY_SIDES = {0, -0.3, 0.3};

    public static List<String> options(String[] args) {
        if (args.length != 3) return Collections.emptyList();
        final String current = args[2].toLowerCase(Locale.ROOT);
        final List<String> options = new ArrayList<>();
        options.add("self");
        Bukkit.getOnlinePlayers().forEach(p -> options.add(p.getName()));
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(current)).toList();
    }

    public StalkerPrank(Victim victim, String... args) {
        super(Pranks.STALKER, victim, args);
    }

    private String skin = "self";
    private PlayerProfile profile;
    private String teamName;
    private FakeNpc npc;
    private Location location;
    private Location lastPlayerPos;
    // Ticks left before it gets placed again, after the client dropped all entities (respawn, world change)
    private int respawnIn = -1;
    private BukkitTask task;
    private boolean stopped;
    // Where the player was for the last APPROACH_TICKS ticks, newest first. Only the player's own movement counts as
    // closing in, not the stalker walking up to them
    private final Deque<Location> playerTrail = new ArrayDeque<>();
    private boolean retreating;
    // Walk to the cover it's backing off to, null while there's none and it's backing straight off
    private Route retreat;
    private double retreatProgress;
    private int retreatTicks;
    // How long it's been out of their sight in a row, and how long they haven't been coming at it
    private int hiddenTicks, calmTicks;
    private int stareTicks;
    // Ticks into the sword flash, -1 when not flashing
    private int flashTick = -1;
    // Set when it moved this tick, so the position goes out together with the rotation
    private boolean moved;
    // Whoever started the prank also sees it, to watch the fun
    private UUID observerId;
    private Location observerLastPos;
    private int observerRespawnIn;

    @Override
    public void onStart() throws Exception {
        if (hasArgs()) {
            if (getArgs().length > 1 || !USERNAME.matcher(getArgs()[0]).matches())
                throw new IllegalArgumentException("Invalid skin: " + String.join(" ", getArgs()));
            skin = getArgs()[0];
        }
        if (getInitiator() instanceof Player initiator && !initiator.equals(getPlayer()))
            observerId = initiator.getUniqueId();
        loadProfile();
        task = Tasks.runRepeatingSync(1, 1, this::tick);
    }

    @Override
    public void onStop() throws Exception {
        stopped = true;
        if (task != null) {
            task.cancel();
            task = null;
        }
        despawn();
        if (teamName != null) {
            if (getPlayer().isOnline()) removeTeam(getPlayer());
            final Player observer = observer();
            if (observer != null) removeTeam(observer);
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        // The client forgets every entity on respawn, place it again once the new chunks have arrived
        if (isTarget(event.getPlayer()))
            placeLater();
        else if (npc != null && event.getPlayer().getUniqueId().equals(observerId)) {
            npc.destroy(event.getPlayer());
            observerRespawnIn = 10;
        }
    }

    @Nullable
    private Player observer() {
        if (observerId == null) return null;
        final Player observer = Bukkit.getPlayer(observerId);
        return observer != null && observer.isOnline() ? observer : null;
    }

    /**
     * Keeps it shown to the observer while they're in its world, and shows it again after their client dropped it
     * (teleporting far, changing worlds, respawning, reconnecting)
     */
    private void tickObserver() {
        // Viewers that logged off, they get a new player object when they come back
        npc.getViewers().removeIf(viewer -> !viewer.isOnline());
        final Player observer = observer();
        if (observer == null) {
            observerLastPos = null;
            return;
        }
        final Location pos = observer.getLocation();
        final boolean jumped = observerLastPos != null && (observerLastPos.getWorld() != pos.getWorld()
                || observerLastPos.distanceSquared(pos) > TELEPORT_DISTANCE * TELEPORT_DISTANCE);
        observerLastPos = pos;
        if (jumped) {
            npc.destroy(observer);
            observerRespawnIn = 10;
        }
        if (observerRespawnIn > 0) {
            observerRespawnIn--;
            return;
        }
        final boolean sameWorld = pos.getWorld() == location.getWorld();
        if (sameWorld && !npc.getViewers().contains(observer))
            show(observer);
        else if (!sameWorld)
            npc.destroy(observer);
    }

    private void show(Player viewer) {
        sendTeam(viewer);
        npc.spawn(viewer);
        // It spawns where it was first placed, catch them up to where it is now
        plugin.getPacketHandler().teleport(viewer, npc, location);
    }

    /**
     * A team just for it, so its nametag never shows
     */
    private void sendTeam(Player viewer) {
        removeTeam(viewer);
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerTeams(teamName, WrapperPlayServerTeams.TeamMode.CREATE,
                new WrapperPlayServerTeams.ScoreBoardTeamInfo(
                        Component.empty(), Component.empty(), Component.empty(),
                        WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.NEVER,
                        NamedTextColor.WHITE, WrapperPlayServerTeams.OptionData.NONE
                ), profile.getName()));
    }

    private void removeTeam(Player viewer) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                new WrapperPlayServerTeams(teamName, WrapperPlayServerTeams.TeamMode.REMOVE, Optional.empty()));
    }

    private void loadProfile() {
        final Player skinOwner = skin.equalsIgnoreCase("self") ? getPlayer() : Bukkit.getPlayerExact(skin);
        if (skinOwner != null) {
            createProfile(skinOwner.getPlayerProfile());
            return;
        }
        new PlayerProfileBuilder().setName(skin).setFetchProperties(true).buildAsync().whenComplete((loaded, ex) ->
                Tasks.runSync(() -> {
                    if (stopped) return;
                    if (ex != null || loaded == null || loaded.getProperties().isEmpty()) {
                        plugin.getLogger().warning("Stalker: couldn't load the skin of " + skin + ", using the victim's own skin");
                        createProfile(getPlayer().getPlayerProfile());
                    } else {
                        createProfile(loaded);
                    }
                }));
    }

    private void createProfile(PlayerProfile skinProfile) {
        // New identity with the same skin, a short random name (hidden anyway) so it can't clash with a real player
        profile = Bukkit.createProfile(UUID.randomUUID(), Integer.toHexString(random().nextInt(0x10000000, Integer.MAX_VALUE)));
        profile.setProperties(skinProfile.getProperties());
        teamName = "pr" + Integer.toHexString(profile.getId().hashCode());
    }

    private void tick() {
        final Player player = getPlayer();
        if (profile == null || !player.isOnline()) return;

        final Location playerPos = player.getLocation();
        final boolean teleported = lastPlayerPos != null && (lastPlayerPos.getWorld() != playerPos.getWorld()
                || lastPlayerPos.distanceSquared(playerPos) > TELEPORT_DISTANCE * TELEPORT_DISTANCE);
        lastPlayerPos = playerPos;

        if (teleported) {
            // Far teleports and world changes unload the chunk it was standing in, and the entity with it
            despawn();
            placeLater();
        }
        if (respawnIn > 0) {
            respawnIn--;
            return;
        }
        if (npc == null) {
            // Retried every tick until there's ground behind them to stand on
            if (place()) respawnIn = -1;
            return;
        }

        if (location.getWorld() != playerPos.getWorld()) {
            hide();
            return;
        }
        final double distance = horizontalDistance(location, playerPos);
        playerTrail.addFirst(playerPos);
        if (playerTrail.size() > APPROACH_TICKS + 1) playerTrail.removeLast();

        if (distance > LOST_DISTANCE) {
            hide();
            return;
        }
        if (distance < TOO_CLOSE) {
            hide();
            return;
        }
        if (retreating) {
            tickRetreat(player, distance);
        } else {
            final double wanted = wantedDistance(player);
            if (distance > wanted * LEFT_BEHIND && !inView(player)) {
                hide();
                return;
            }
            if (isApproaching(player, distance) || distance < wanted * CREPT_UP)
                startRetreat(player, distance);
            else {
                final double step = Math.min(WALK_SPEED, (distance - wanted) * FOLLOW_EASING);
                if (step > MIN_FOLLOW_STEP)
                    walkTowards(step);
            }
        }
        if (npc == null) return;
        tickObserver();
        stare(player);
        tickFlash(player);
    }

    /**
     * Stared at long enough: a sword in its main hand, then its off hand, then gone again
     */
    private void tickFlash(Player player) {
        if (flashTick < 0) {
            final boolean staring = !retreating && angleTo(player, location.clone().add(0, EYE_HEIGHT, 0)) < STARE_ANGLE
                    && isSeen(player, eyes(player), location);
            // Glancing away for a moment doesn't start the count over
            stareTicks = staring ? stareTicks + 1 : Math.max(0, stareTicks - 2);
            if (stareTicks < STARE_TICKS) return;
            stareTicks = 0;
            flashTick = 0;
        }
        final com.github.retrooper.packetevents.protocol.item.ItemStack sword =
                SpigotConversionUtil.fromBukkitItemStack(new ItemStack(Material.IRON_SWORD));
        final com.github.retrooper.packetevents.protocol.item.ItemStack empty =
                com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY;
        if (flashTick == 0)
            showEquipment(new Equipment(EquipmentSlot.MAIN_HAND, sword));
        else if (flashTick == FLASH_TICKS)
            showEquipment(new Equipment(EquipmentSlot.MAIN_HAND, empty), new Equipment(EquipmentSlot.OFF_HAND, sword));
        else if (flashTick == FLASH_TICKS * 2) {
            showEquipment(new Equipment(EquipmentSlot.OFF_HAND, empty));
            flashTick = -1;
            return;
        }
        flashTick++;
    }

    private void showEquipment(Equipment... equipment) {
        for (Player viewer : npc.getViewers())
            plugin.getPacketHandler().changeEquipment(viewer, npc, equipment);
    }

    private boolean isApproaching(Player player, double distance) {
        if (angleTo(player, location.clone().add(0, EYE_HEIGHT, 0)) >= APPROACH_ANGLE) return false;
        if (player.isSprinting() && closedIn(RUSH_TICKS, distance) > RUSH_SPEED * RUSH_TICKS) return true;
        return playerTrail.size() > APPROACH_TICKS && closedIn(APPROACH_TICKS, distance) > APPROACH_DISTANCE;
    }

    /**
     * How much closer the player got to where it stands now over the last ticks. Only their own movement counts
     */
    private double closedIn(int ticks, double distance) {
        if (playerTrail.size() <= ticks) return 0;
        final Iterator<Location> trail = playerTrail.iterator();
        Location then = null;
        for (int i = 0; i <= ticks; i++) then = trail.next();
        return horizontalDistance(then, location) - distance;
    }

    private void startRetreat(Player player, double distance) {
        retreating = true;
        retreat = findCover(player, distance);
        retreatProgress = 0;
        retreatTicks = 0;
        hiddenTicks = 0;
        calmTicks = 0;
    }

    /**
     * Heads for cover, or backs straight off while there's none, and only vanishes once it's been out of their sight
     * long enough for their client to have caught up with that
     */
    private void tickRetreat(Player player, double distance) {
        final List<Vector> eyes = eyes(player);
        hiddenTicks = isSeen(player, eyes, location) ? 0 : hiddenTicks + 1;
        if (hiddenTicks >= INTERPOLATION_TICKS + lagTicks(player) + 1) {
            hide();
            return;
        }
        calmTicks = closingSpeed(player, distance) < CALM_SPEED ? calmTicks + 1 : 0;
        if ((calmTicks >= CALM_TICKS && distance > wantedDistance(player) * CREPT_UP) || ++retreatTicks > MAX_RETREAT_TICKS) {
            // Just stands there staring again
            retreating = false;
            retreat = null;
            playerTrail.clear();
            return;
        }
        // Out of sight, stay put while that sinks in on their end
        if (hiddenTicks > 0) return;

        double speed = retreat == null ? Double.NaN : retreatSpeed(player, distance);
        // No cover yet, or the cover stopped hiding it from where they are now, or they're coming in too fast for it to
        // get there in time: look again, other cover may be nearer
        if (retreat == null ? retreatTicks % 5 == 0
                : speed > MAX_RETREAT_SPEED || (retreatTicks % 5 == 0 && isSeen(player, eyes, retreat.end()))) {
            retreat = findCover(player, distance);
            retreatProgress = 0;
            if (retreat != null) speed = retreatSpeed(player, distance);
        }
        if (retreat == null) {
            flee(player, distance);
            return;
        }
        retreatProgress = Math.min(retreat.length(), retreatProgress + Math.min(speed, MAX_RETREAT_SPEED));
        move(retreat.at(retreatProgress));
    }

    /**
     * Backs straight away from them, a bit faster than they're coming, veering off if something's in the way
     */
    private void flee(Player player, double distance) {
        final double speed = Math.min(MAX_RETREAT_SPEED, Math.max(WALK_SPEED, closingSpeed(player, distance) * FLEE_MARGIN));
        final Vector away = location.toVector().subtract(player.getLocation().toVector()).setY(0);
        if (away.lengthSquared() < 1.0E-4) return;
        away.normalize();
        for (double angle : new double[]{0, 35, -35, 70, -70, 105, -105}) {
            final Location next = walkLine(location, away.clone().rotateAroundY(Math.toRadians(angle)), speed);
            if (next != null) {
                move(next);
                return;
            }
        }
    }

    /**
     * Where it ends up walking the length along the direction on the ground, in small steps so it can't skip over a
     * wall. Null if something's in the way
     */
    @Nullable
    private static Location walkLine(Location from, Vector direction, double length) {
        final int steps = Math.max(1, (int) Math.ceil(length / PATH_STEP));
        final Vector step = direction.clone().multiply(length / steps);
        Location current = from.clone();
        for (int i = 0; i < steps; i++) {
            final Location next = current.clone().add(step);
            final Integer y = groundStep(next, current.getBlockY());
            if (y == null) return null;
            next.setY(y);
            current = next;
        }
        return current;
    }

    /**
     * Where their eyes are as far as the server knows, and where they actually are on their screen by now, which is
     * ahead by their ping while they move
     */
    private List<Vector> eyes(Player player) {
        final Vector eye = player.getEyeLocation().toVector();
        final int lag = lagTicks(player);
        if (lag == 0 || playerTrail.size() < 2) return List.of(eye);
        final Iterator<Location> trail = playerTrail.iterator();
        final Vector velocity = trail.next().toVector().subtract(trail.next().toVector());
        return List.of(eye, eye.clone().add(velocity.multiply(lag)));
    }

    private static int lagTicks(Player player) {
        return Math.min(MAX_LAG_TICKS, (int) Math.round(player.getPing() / 50.0));
    }

    /**
     * Whether a body standing at feet could be on their screen: in their field of view, and visible from any of the eyes
     */
    private static boolean isSeen(Player player, List<Vector> eyes, Location feet) {
        if (angleTo(player, feet.clone().add(0, 1, 0)) > FIELD_OF_VIEW) return false;
        for (Vector eye : eyes)
            if (isVisible(eye, feet)) return true;
        return false;
    }

    /**
     * Walking speed, unless at the rate they're closing in they'd catch it before it gets to cover
     */
    private double retreatSpeed(Player player, double distance) {
        final double remaining = Math.max(0, retreat.length() - retreatProgress);
        return speedNeeded(remaining, horizontalDistance(player.getLocation(), retreat.end()),
                closingSpeed(player, distance));
    }

    /**
     * How fast it has to go to cover the walk before the player gets within SAFE_GAP of where it's going. Walking
     * speed at least, infinite if they're already too close
     */
    private static double speedNeeded(double walk, double playerToCover, double closing) {
        if (closing <= 0) return WALK_SPEED;
        final double ticksLeft = (playerToCover - SAFE_GAP) / closing;
        if (ticksLeft <= 1) return walk <= 0 ? WALK_SPEED : Double.POSITIVE_INFINITY;
        return Math.max(WALK_SPEED, walk / ticksLeft);
    }

    /**
     * How fast the player is coming at it, in blocks per tick. Uses the last few ticks so speeding up registers right
     * away, and their top speed whenever they're sprinting at it, so it errs on the side of getting to cover early
     */
    private double closingSpeed(Player player, double distance) {
        final double recent = Math.max(closedIn(RUSH_TICKS, distance) / RUSH_TICKS, closedIn(10, distance) / 10);
        if (recent <= 0) return 0;
        return player.isSprinting() ? Math.max(recent, SPRINT_SPEED) : recent;
    }

    private record Node(int x, int y, int z, double cost, Node parent) {
    }

    /**
     * The shortest walk to a spot they can't see it at, both from where they are now and from where they'll likely be
     * by the time it gets there, that it can reach before they get within SAFE_GAP of it. Dijkstra over the blocks it
     * can stand on, stepping up a block or dropping down a few, never getting more than MAX_CLOSER closer to them or
     * within KEEP_AWAY of them. Null if there's no such spot within reach
     */
    @Nullable
    private Route findCover(Player player, double distance) {
        final World world = location.getWorld();
        final Location playerPos = player.getLocation();
        final List<Vector> eyes = eyes(player);
        final double closing = closingSpeed(player, distance);
        // Never back off towards them
        final double minDistance = Math.max(KEEP_AWAY, distance - MAX_CLOSER);
        final Map<Long, Boolean> standable = new HashMap<>();
        final Map<Long, Double> costs = new HashMap<>();
        final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::cost));
        final Node start = new Node(location.getBlockX(), location.getBlockY(), location.getBlockZ(), 0, null);
        open.add(start);
        costs.put(key(start.x, start.y, start.z), 0.0);
        int searched = 0;
        while (!open.isEmpty() && searched < MAX_SEARCH_NODES) {
            final Node node = open.poll();
            if (node.cost > costs.getOrDefault(key(node.x, node.y, node.z), Double.POSITIVE_INFINITY)) continue;
            searched++;
            if (node != start && isCover(world, node, eyes, playerPos, closing))
                return toPath(node);
            for (int[] dir : DIRECTIONS) {
                final int nx = node.x + dir[0], nz = node.z + dir[1];
                final boolean diagonal = dir[0] != 0 && dir[1] != 0;
                // No cutting corners
                if (diagonal && (!isClear(world, node.x + dir[0], node.y, node.z) || !isClear(world, node.x, node.y, node.z + dir[1])))
                    continue;
                final Integer ny = stepTo(world, standable, node, nx, nz);
                if (ny == null) continue;
                final double cost = node.cost + (diagonal ? Math.sqrt(2) : 1) + (ny != node.y ? 0.5 : 0);
                if (cost > MAX_PATH_LENGTH) continue;
                if (distanceTo(playerPos, nx + 0.5, nz + 0.5) < minDistance) continue;
                final long key = key(nx, ny, nz);
                if (cost >= costs.getOrDefault(key, Double.POSITIVE_INFINITY)) continue;
                costs.put(key, cost);
                open.add(new Node(nx, ny, nz, cost, node));
            }
        }
        return null;
    }

    private static boolean isCover(World world, Node node, List<Vector> eyes, Location playerPos, double closing) {
        final Location feet = new Location(world, node.x + 0.5, node.y, node.z + 0.5);
        final Vector towards = feet.toVector().subtract(playerPos.toVector()).setY(0);
        final double playerToCover = towards.length();
        // Can't get there in time, even hurrying
        final double speed = speedNeeded(node.cost, playerToCover, closing);
        if (speed > MAX_RETREAT_SPEED) return false;
        for (Vector eye : eyes)
            if (isVisible(eye, feet)) return false;
        if (closing <= 0) return true;
        // Where they'll be by the time it gets there, if they keep coming at it
        final double travel = Math.min(playerToCover - SAFE_GAP, closing * node.cost / speed);
        return travel <= 0 || !isVisible(eyes.get(eyes.size() - 1).clone().add(towards.normalize().multiply(travel)), feet);
    }

    /**
     * The feet height it ends up at when walking from the node into the neighbouring column: level, a block up, or a
     * drop of up to MAX_DROP. Null if it can't go there
     */
    @Nullable
    private static Integer stepTo(World world, Map<Long, Boolean> cache, Node from, int x, int z) {
        if (isStandable(world, cache, x, from.y, z)) return from.y;
        // Stepping up needs headroom above where it stands now
        if (isPassable(world, from.x, from.y + 2, from.z) && isStandable(world, cache, x, from.y + 1, z))
            return from.y + 1;
        // Walking off an edge needs the column clear at its current height
        if (!isClear(world, x, from.y, z)) return null;
        for (int y = from.y - 1; y >= from.y - MAX_DROP; y--)
            if (isStandable(world, cache, x, y, z)) return y;
        return null;
    }

    private static boolean isStandable(World world, Map<Long, Boolean> cache, int x, int y, int z) {
        return cache.computeIfAbsent(key(x, y, z), k -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
            if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) return false;
            return world.getBlockAt(x, y - 1, z).getType().isSolid() && isClear(world, x, y, z);
        });
    }

    /**
     * Room for a body: feet and head blocks passable, and not water or lava
     */
    private static boolean isClear(World world, int x, int y, int z) {
        return isPassable(world, x, y, z) && isPassable(world, x, y + 1, z);
    }

    private static boolean isPassable(World world, int x, int y, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
        final org.bukkit.block.Block block = world.getBlockAt(x, y, z);
        return block.isPassable() && !block.isLiquid();
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private static double distanceTo(Location a, double x, double z) {
        final double dx = a.getX() - x, dz = a.getZ() - z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * A walk along waypoints, with the position anywhere along it interpolated, so it moves smoothly at any speed
     */
    private record Route(List<Location> points, double[] distances) {

        static Route of(List<Location> points) {
            final double[] distances = new double[points.size()];
            for (int i = 1; i < points.size(); i++)
                distances[i] = distances[i - 1] + horizontalDistance(points.get(i - 1), points.get(i));
            return new Route(points, distances);
        }

        double length() {
            return distances[distances.length - 1];
        }

        Location end() {
            return points.get(points.size() - 1);
        }

        /**
         * Where it is after walking the distance along it. Height changes ramp over their segment, which are always
         * short, see {@link #smooth}
         */
        Location at(double distance) {
            for (int i = 1; i < points.size(); i++) {
                if (distance > distances[i] && i < points.size() - 1) continue;
                final double segment = distances[i] - distances[i - 1];
                final double t = segment <= 0 ? 1 : Math.max(0, Math.min(1, (distance - distances[i - 1]) / segment));
                final Location from = points.get(i - 1);
                return from.clone().add(points.get(i).toVector().subtract(from.toVector()).multiply(t));
            }
            return end().clone();
        }
    }

    /**
     * The node chain from where it stands now, straightened out wherever it can walk a straight line on level ground
     * so it doesn't zigzag between block centres
     */
    private Route toPath(Node end) {
        final List<Location> nodes = new ArrayList<>();
        for (Node node = end; node.parent != null; node = node.parent)
            nodes.add(new Location(location.getWorld(), node.x + 0.5, node.y, node.z + 0.5));
        nodes.add(location.clone());
        Collections.reverse(nodes);
        return Route.of(smooth(nodes));
    }

    /**
     * String pulling: from each waypoint, skips ahead to the furthest one it can walk straight to without changing
     * height or brushing past anything. Steps up and down stay one block long, so they still ramp right
     */
    private static List<Location> smooth(List<Location> nodes) {
        final List<Location> result = new ArrayList<>();
        int i = 0;
        result.add(nodes.get(0));
        while (i < nodes.size() - 1) {
            int furthest = i + 1;
            for (int j = nodes.size() - 1; j > i + 1; j--) {
                if (isLevelWalk(nodes.get(i), nodes.get(j))) {
                    furthest = j;
                    break;
                }
            }
            result.add(nodes.get(furthest));
            i = furthest;
        }
        return result;
    }

    /**
     * Whether it can walk straight from a to b staying at a's height the whole way, with room for its shoulders
     */
    private static boolean isLevelWalk(Location a, Location b) {
        if (a.getBlockY() != b.getBlockY()) return false;
        final World world = a.getWorld();
        final Vector line = b.toVector().subtract(a.toVector()).setY(0);
        final double length = line.length();
        if (length < 1.0E-4) return true;
        final Vector dir = line.multiply(1 / length);
        final Vector side = new Vector(-dir.getZ(), 0, dir.getX()).multiply(0.3);
        final int y = a.getBlockY();
        for (double d = 0; d <= length; d += 0.25) {
            final Vector point = a.toVector().add(dir.clone().multiply(d));
            // Solid ground under the middle, and room for the body across its width
            if (!isGround(world, point, y)) return false;
            for (Vector offset : new Vector[]{side, side.clone().multiply(-1)})
                if (!isClear(world, (int) Math.floor(point.getX() + offset.getX()), y, (int) Math.floor(point.getZ() + offset.getZ())))
                    return false;
        }
        return true;
    }

    private static boolean isGround(World world, Vector point, int y) {
        final int x = (int) Math.floor(point.getX()), z = (int) Math.floor(point.getZ());
        return isClear(world, x, y, z) && world.getBlockAt(x, y - 1, z).getType().isSolid();
    }

    /**
     * Where it ends up standing after a step, from feet height y: up or down a block, or a short drop
     */
    @Nullable
    private static Integer groundStep(Location at, int y) {
        final Integer ground = findGround(at.getWorld(), at.getX(), at.getZ(), y, 1);
        return ground != null ? ground : findGround(at.getWorld(), at.getX(), at.getZ(), y - 2, 1);
    }

    /**
     * Whether any part of a body standing at feet can be seen from the eye. Glass, leaves, fences, slabs and the like
     * don't count as cover, only full opaque blocks do
     */
    private static boolean isVisible(Vector eye, Location feet) {
        // Shoulders are to the sides as seen from the eye
        final Vector side = new Vector(eye.getZ() - feet.getZ(), 0, feet.getX() - eye.getX());
        if (side.lengthSquared() > 1.0E-6) side.normalize();
        for (double height : BODY_HEIGHTS)
            for (double offset : BODY_SIDES)
                if (!isBlocked(feet.getWorld(), eye, feet.toVector().add(new Vector(0, height, 0)).add(side.clone().multiply(offset))))
                    return true;
        return false;
    }

    /**
     * Walks the blocks the line from -> to passes through, looking for one you can't see through
     */
    private static boolean isBlocked(World world, Vector from, Vector to) {
        final Vector dir = to.clone().subtract(from);
        final double length = dir.length();
        if (length < 1.0E-6) return false;
        dir.multiply(1 / length);
        int x = (int) Math.floor(from.getX()), y = (int) Math.floor(from.getY()), z = (int) Math.floor(from.getZ());
        final int stepX = (int) Math.signum(dir.getX()), stepY = (int) Math.signum(dir.getY()), stepZ = (int) Math.signum(dir.getZ());
        final double deltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dir.getX());
        final double deltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dir.getY());
        final double deltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dir.getZ());
        double maxX = stepX == 0 ? Double.POSITIVE_INFINITY : (stepX > 0 ? x + 1 - from.getX() : from.getX() - x) * deltaX;
        double maxY = stepY == 0 ? Double.POSITIVE_INFINITY : (stepY > 0 ? y + 1 - from.getY() : from.getY() - y) * deltaY;
        double maxZ = stepZ == 0 ? Double.POSITIVE_INFINITY : (stepZ > 0 ? z + 1 - from.getZ() : from.getZ() - z) * deltaZ;
        // The block the eye is in doesn't count
        while (true) {
            if (maxX < maxY && maxX < maxZ) {
                if (maxX > length) return false;
                x += stepX;
                maxX += deltaX;
            } else if (maxY < maxZ) {
                if (maxY > length) return false;
                y += stepY;
                maxY += deltaY;
            } else {
                if (maxZ > length) return false;
                z += stepZ;
                maxZ += deltaZ;
            }
            // Never load chunks for this, and don't assume it's visible through them either
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return true;
            if (world.getBlockAt(x, y, z).getType().isOccluding()) return true;
        }
    }

    /**
     * Gone, and right back behind them
     */
    private void hide() {
        despawn();
        place();
    }

    /**
     * 20 blocks, unless their render distance (or the server's) is too low to see that far
     */
    private static double wantedDistance(Player player) {
        final int chunks = Math.min(player.getClientViewDistance(), player.getSendViewDistance());
        return Math.max(TOO_CLOSE + 3, Math.min(MAX_DISTANCE, chunks * 16 * VISIBLE_FRACTION));
    }

    private boolean inView(Player player) {
        final Location head = location.clone().add(0, EYE_HEIGHT, 0);
        return angleTo(player, head) < 70 && isVisible(player.getEyeLocation().toVector(), location);
    }

    private void placeLater() {
        despawn();
        respawnIn = 10;
    }

    /**
     * Puts it behind them, where they can't see it appear
     */
    private boolean place() {
        final Player player = getPlayer();
        final double distance = wantedDistance(player);
        for (int attempt = 0; attempt < 16; attempt++) {
            // Straight behind first, widening the angle and coming closer when there's nowhere to stand
            final double spread = 15 + attempt * 5;
            final Location loc = groundAround(player, distance - attempt * 0.5, 180 + random(-spread, spread), 8);
            if (loc == null || angleTo(player, loc.clone().add(0, EYE_HEIGHT, 0)) < 90) continue;
            spawn(loc);
            return true;
        }
        return false;
    }

    private void spawn(Location loc) {
        final Player player = getPlayer();
        lookAt(loc, player.getEyeLocation().subtract(0, EYE_HEIGHT, 0));
        loc.setPitch(0);
        location = loc;
        playerTrail.clear();
        retreating = false;
        retreat = null;
        moved = false;
        stareTicks = 0;
        flashTick = -1;

        sendTeam(player);
        npc = new FakeNpc(plugin.getPacketHandler(), SpigotReflectionUtil.generateEntityId(), profile, Component.empty(), loc);
        npc.spawn(player);
        final Player observer = observer();
        if (observer != null && observer.getWorld() == loc.getWorld() && observerRespawnIn <= 0)
            show(observer);
    }

    private void despawn() {
        if (npc != null)
            for (Player viewer : new ArrayList<>(npc.getViewers()))
                if (viewer.isOnline()) npc.destroy(viewer);
        npc = null;
        location = null;
        retreating = false;
        retreat = null;
    }

    /**
     * One step towards the player along the ground. Steps up or down a block like a player would, and stays put if
     * there's a wall or a drop in the way
     */
    private void walkTowards(double length) {
        final Location target = getPlayer().getLocation();
        final Vector dir = target.toVector().subtract(location.toVector()).setY(0);
        if (dir.lengthSquared() < 1.0E-4) return;
        final Location next = location.clone().add(dir.normalize().multiply(length));
        final Integer y = groundStep(next, location.getBlockY());
        if (y == null) return;
        next.setY(y);
        move(next);
    }

    /**
     * Moves it, sent out together with the rotation by {@link #stare}
     */
    private void move(Location next) {
        next.setYaw(location.getYaw());
        next.setPitch(location.getPitch());
        location = next;
        moved = true;
    }

    /**
     * Head and body always turned right at their eyes. Sends this tick's movement along with it, in one packet
     */
    private void stare(Player player) {
        final Location eye = location.clone().add(0, EYE_HEIGHT, 0);
        lookAt(eye, player.getEyeLocation());
        location.setYaw(eye.getYaw());
        location.setPitch(eye.getPitch());
        if (moved)
            npc.teleport(location);
        else
            for (Player viewer : npc.getViewers())
                plugin.getPacketHandler().rotate(viewer, npc, eye.getYaw(), eye.getPitch());
        moved = false;
    }

}
