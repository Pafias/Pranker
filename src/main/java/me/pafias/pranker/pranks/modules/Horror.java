package me.pafias.pranker.pranks.modules;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import me.pafias.pranker.Victim;
import me.pafias.pranker.pranks.Prank;
import me.pafias.pranker.pranks.Pranks;
import me.pafias.pranker.pranks.modules.horror.*;
import me.pafias.pranker.voicechat.VoicechatHook;
import me.pafias.putils.Tasks;
import me.pafias.putils.builders.PlayerProfileBuilder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.regex.Pattern;

import static me.pafias.pranker.pranks.modules.horror.HorrorUtil.*;

/**
 * Slowly turns Minecraft into a horror game for the player. It starts out barely noticeable and escalates:
 * <ol start="0">
 *     <li>Uneasy: cave sounds, footsteps behind them, a door opening, a torch gone. Could all be normal Minecraft.</li>
 *     <li>Wrong: a figure far away that's gone once they look, the lights dimming for a moment, signs going blank, whispers.</li>
 *     <li>Haunted: night, rain and fog closing in, with short lulls, horror music, the stalker following them, heartbeat, lightning, and finally the rush.</li>
 * </ol>
 * Usage: /prank &lt;player&gt; horror [self|&lt;skin&gt;] [shadow] [fast] [debug]
 */
public class Horror extends Prank implements Stalker.Listener {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final double[] WATCH_DISTANCES = {40, 30, 22, 15};
    private static final int RUSH_AFTER_SIGHTINGS = 3;

    private enum Timer {CAVE, FOOTSTEPS, WORLD, WATCH, FLICKER, WHISPER, BEHIND, EFFECT, LIGHTNING, CRACK}

    public Horror(Victim victim, @NotNull String... args) {
        super(Pranks.HORROR, victim, args);
    }

    public static List<String> options(String[] args) {
        final String current = args[args.length - 1].toLowerCase(Locale.ROOT);
        final List<String> options = new ArrayList<>(List.of("shadow", "fast", "debug"));
        if (args.length == 3) {
            options.add("self");
            Bukkit.getOnlinePlayers().forEach(p -> options.add(p.getName()));
        }
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(current)).toList();
    }

    private String skin = "self";
    private boolean shadow, fast, debug;

    private SoundBackend sound;
    private FakeWorld fakeWorld;
    private Atmosphere atmosphere;
    private Stalker stalker;
    private BukkitTask director, ticker;
    private final List<BukkitTask> tasks = new ArrayList<>();
    private final Set<Integer> lightningIds = new HashSet<>();
    private final Map<Timer, Long> timers = new EnumMap<>(Timer.class);
    private boolean stopped;

    private long startedAt, stage1At, stage2At;
    private int stage;

    // Stage 2 darkness cycle
    private boolean darkPhase;
    private long phaseEndsAt, lullStalkerAt;
    private boolean lullStalkerShown;
    private long flickerUntil;

    private long nextVoiceCheckAt;
    private boolean ambientStarted, ambientMuted;
    private long ambientStartAt, ambientResumeAt;

    private int sightings;
    private long nextRushAt = Long.MAX_VALUE;
    private boolean rushing;
    private int heartbeatCooldown;

    // Where the player was, for things to show up there later
    private final Deque<Map.Entry<Long, Location>> trail = new ArrayDeque<>();
    private Location lastPosition;
    private long stillSince;

    @Override
    public void onStart() throws Exception {
        parseArgs();
        final Player player = getPlayer();
        fakeWorld = new FakeWorld(player);
        atmosphere = new Atmosphere(player);
        sound = VoicechatHook.createHorrorAudio(player);
        if (sound == null) {
            sound = new VanillaSoundBackend(player);
            plugin.getLogger().info("Horror: using vanilla sounds for " + player.getName() + " for now, because "
                    + VoicechatHook.unavailableReason(player) + ". Will switch to voice chat if that changes.");
        }

        startedAt = now();
        stage1At = startedAt + (fast ? 15_000 : randomMillis(45, 75));
        stage2At = startedAt + (fast ? 45_000 : randomMillis(3 * 60, 4 * 60));
        // Something small happens right away, so it doesn't feel like the prank didn't start
        timers.put(Timer.CAVE, startedAt + paced(3, 6));
        timers.put(Timer.FOOTSTEPS, startedAt + paced(8, 14));
        timers.put(Timer.CRACK, startedAt + paced(15, 25));
        timers.put(Timer.WORLD, startedAt + paced(20, 30));
        lastPosition = player.getLocation();
        stillSince = startedAt;

        loadStalker();
        director = Tasks.runRepeatingSync(20, 20, this::direct);
        ticker = Tasks.runRepeatingSync(1, 1, this::tick);
    }

    private void parseArgs() {
        if (!hasArgs()) return;
        for (String arg : getArgs()) {
            if (arg.equalsIgnoreCase("shadow")) shadow = true;
            else if (arg.equalsIgnoreCase("fast")) fast = true;
            else if (arg.equalsIgnoreCase("debug")) debug = true;
            else if (USERNAME.matcher(arg).matches()) skin = arg;
            else throw new IllegalArgumentException("Invalid skin: " + arg);
        }
    }

    private void loadStalker() {
        final Player player = getPlayer();
        final Player skinOwner = skin.equalsIgnoreCase("self") ? player : Bukkit.getPlayerExact(skin);
        if (skinOwner != null) {
            createStalker(skinOwner.getPlayerProfile());
            return;
        }
        new PlayerProfileBuilder().setName(skin).setFetchProperties(true).buildAsync().whenComplete((profile, ex) ->
                Tasks.runSync(() -> {
                    if (stopped) return;
                    if (ex != null || profile == null || profile.getProperties().isEmpty()) {
                        plugin.getLogger().warning("Horror: couldn't load the skin of " + skin + ", using the victim's own skin");
                        createStalker(getPlayer().getPlayerProfile());
                    } else {
                        createStalker(profile);
                    }
                }));
    }

    private void createStalker(PlayerProfile skinProfile) {
        // New identity with the same skin, a short random name (hidden anyway) so it can't clash with a real player
        final PlayerProfile profile = Bukkit.createProfile(UUID.randomUUID(), Integer.toHexString(random().nextInt(0x10000000, Integer.MAX_VALUE)));
        profile.setProperties(skinProfile.getProperties());
        stalker = new Stalker(getPlayer(), profile, shadow, this);
    }

    /**
     * With the "debug" argument, logs what the prank is doing to the console
     */
    private void debug(String message) {
        if (debug) plugin.getLogger().info("[Horror debug] " + message);
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    /**
     * @return true when the timer ran out (and restarts it), false while waiting. The first call only starts it.
     */
    private boolean due(Timer timer, long now, int minSeconds, int maxSeconds) {
        final Long at = timers.get(timer);
        if (at == null) {
            // The first one comes sooner, so the prank doesn't seem dead at the start
            timers.put(timer, now + paced(Math.max(1, minSeconds / 4), Math.max(2, minSeconds / 2)));
            return false;
        }
        if (now < at) return false;
        timers.put(timer, now + paced(minSeconds, maxSeconds));
        return true;
    }

    /**
     * Random delay in millis, shortened in fast mode
     */
    private long paced(int minSeconds, int maxSeconds) {
        final long millis = randomMillis(minSeconds, maxSeconds);
        return fast ? millis * 3 / 10 : millis;
    }

    private void postpone(Timer timer, long now, int seconds) {
        timers.put(timer, now + seconds * 1000L);
    }

    private boolean stalkerIdle() {
        return stalker != null && !stalker.isActive() && !rushing;
    }

    // Runs every second: decides what happens next
    private void direct() {
        final Player player = getPlayer();
        if (stopped || player == null || !player.isOnline() || player.isDead()) return;
        final long now = now();

        track(player, now);
        fakeWorld.tick(now);
        if (now >= nextVoiceCheckAt) {
            nextVoiceCheckAt = now + 5000;
            upgradeToVoicechat(player);
        }

        final int newStage = now >= stage2At ? 2 : now >= stage1At ? 1 : 0;
        if (newStage != stage) {
            stage = newStage;
            debug("stage " + stage);
            if (stage == 1) atmosphere.nightfall(12500, fast ? 6 : 2); // the sun slowly going down, a bit fast
            if (stage == 2) enterHaunted(now);
        }

        if (stage == 2) {
            if (!ambientStarted && now >= ambientStartAt) {
                ambientStarted = true;
                sound.startAmbient();
            }
            if (ambientResumeAt > 0 && now >= ambientResumeAt) {
                ambientResumeAt = 0;
                setAmbientMuted(false);
            }
        }
        if (rushing) return; // let it play out

        // Stage 0+: things that could be normal Minecraft
        if (due(Timer.CAVE, now, stage == 0 ? 60 : 45, stage == 0 ? 150 : 120)) {
            caveSound(player);
            debug("cave sound");
        }
        if (due(Timer.FOOTSTEPS, now, 45, 90)) {
            if (now - stillSince >= 1500 && (stalker == null || !stalker.isActive())) {
                footstepsBehind(player);
                debug("footsteps behind");
            } else postpone(Timer.FOOTSTEPS, now, 3); // wait until they stand still
        }
        if (due(Timer.WORLD, now, stage == 0 ? 60 : stage == 1 ? 45 : 40, stage == 0 ? 120 : stage == 1 ? 90 : 90)) {
            final boolean done = worldChange(now);
            debug(done ? "world change" : "world change: nothing suitable nearby, retrying in 10s");
            if (!done) postpone(Timer.WORLD, now, 10);
        }

        // Blocks cracking for a second, later as a trail coming at them
        // Stage 0: a block or two, could be a glitch. Later more, and as a trail coming at them
        if (due(Timer.CRACK, now, stage == 0 ? 60 : stage == 1 ? 60 : 45, stage == 0 ? 120 : stage == 1 ? 120 : 100)) {
            int cracked = 0;
            String kind = "cluster";
            if (stage == 2 && random().nextBoolean()) {
                cracked = fakeWorld.crackTrail();
                kind = "trail";
            }
            if (cracked == 0) {
                cracked = stage == 0 ? fakeWorld.crackBlocks(1, 2) : fakeWorld.crackBlocks(3, 7);
                kind = "cluster";
            }
            debug(cracked > 0 ? "cracking " + cracked + " blocks (" + kind + ") in front of them"
                    : "cracks: no suitable blocks 2-7 blocks in front of them, retrying in 10s");
            if (cracked == 0) postpone(Timer.CRACK, now, 10);
        }

        if (stage == 1) {
            if (due(Timer.WATCH, now, 40, 100) && stalkerIdle())
                stalker.spawnWatching(random(45, 55));
            if (due(Timer.FLICKER, now, 120, 240))
                flicker(40);
            // Faint muttering somewhere behind them, easy to brush off
            if (due(Timer.WHISPER, now, 180, 300))
                sound.playCue(Cue.CREEPY, aroundPlayer(player, 14, 20, 180, 90), 0.25f);
        } else if (stage == 2) {
            haunt(player, now);
        }
    }

    private void setAmbientMuted(boolean muted) {
        ambientMuted = muted;
        sound.setAmbientMuted(muted);
    }

    /**
     * If we fell back to vanilla sounds (voice chat not connected yet at the start), switch over once they can hear voice chat
     */
    private void upgradeToVoicechat(Player player) {
        if (!(sound instanceof VanillaSoundBackend) || !VoicechatHook.isEnabled()) return;
        final SoundBackend voice = VoicechatHook.createHorrorAudio(player);
        if (voice == null) return;
        sound.stop();
        player.stopSound(Sound.MUSIC_DISC_11, SoundCategory.RECORDS);
        sound = voice;
        if (ambientStarted) {
            sound.startAmbient();
            sound.setAmbientMuted(ambientMuted);
        }
        plugin.getLogger().info("Horror: switched " + player.getName() + " to voice chat audio");
    }

    private void enterHaunted(long now) {
        // The music fades in a little after the night sets in
        ambientStartAt = now + paced(8, 15);
        sightings = 0;
        darkPhase = true;
        phaseEndsAt = now + paced(120, 240);
        atmosphere.nightfall(18000, fast ? 15 : 6);
        atmosphere.setRain(true);
        closeFog();
        timers.remove(Timer.EFFECT);
        timers.remove(Timer.BEHIND);
        timers.remove(Timer.LIGHTNING);
        timers.remove(Timer.FLICKER);
    }

    private void haunt(Player player, long now) {
        // Darkness cycle: long dark phases, short lulls where it's watching from afar
        if (now >= phaseEndsAt) {
            if (darkPhase) startLull(now);
            else endLull(now);
        }

        if (!darkPhase) {
            if (!lullStalkerShown && now >= lullStalkerAt && stalkerIdle())
                lullStalkerShown = stalker.spawnWatching(WATCH_DISTANCES[Math.min(sightings, WATCH_DISTANCES.length - 1)]);
        } else {
            if (due(Timer.FLICKER, now, 30, 70) && now >= flickerUntil)
                flicker(random().nextInt(25, 45));
            if (due(Timer.BEHIND, now, 40, 90) && stalkerIdle())
                stalker.spawnBehind();

            if (sightings >= RUSH_AFTER_SIGHTINGS && nextRushAt == Long.MAX_VALUE)
                nextRushAt = now + paced(20, 60);
            if (now >= nextRushAt && stalkerIdle() && now >= flickerUntil)
                startRush();
        }

        if (due(Timer.EFFECT, now, 30, 120))
            playEffect(player);
        if (due(Timer.LIGHTNING, now, 60, 300))
            strikeLightningInView(player);
    }

    /**
     * A sound that fits what's going on:
     * the stalker laughs or mutters when it's out, otherwise chains nearby, someone crying for help far away,
     * muttering right behind them or a laugh behind them
     */
    private void playEffect(Player player) {
        if (stalker != null && stalker.isActive() && stalker.getLocation() != null) {
            final Location at = stalker.getLocation().add(0, EYE_HEIGHT, 0);
            if (stalker.getMode() == Stalker.Mode.WATCHING || random().nextBoolean())
                sound.playCue(Cue.LAUGH, at, 0.8f);
            else
                sound.playCue(Cue.CREEPY, at, 0.5f);
            return;
        }
        final int roll = random().nextInt(100);
        if (roll < 35) sound.playCue(Cue.CHAINS, aroundPlayer(player, 8, 16, 0, 180), 0.7f);
        else if (roll < 60) sound.playCue(Cue.CRIES, aroundPlayer(player, 22, 35, 0, 180), 0.6f);
        else if (roll < 85) sound.playCue(Cue.CREEPY, aroundPlayer(player, 3, 6, 180, 40), 0.45f);
        else sound.playCue(Cue.LAUGH, aroundPlayer(player, 6, 14, 180, 70), 0.7f);
    }

    private void startLull(long now) {
        darkPhase = false;
        phaseEndsAt = now + paced(30, 60);
        lullStalkerAt = now + randomMillis(5, 10);
        lullStalkerShown = false;
        // Sometimes a piano starts playing somewhere in the distance while it's calm
        if (random().nextInt(100) < 40)
            sound.playCue(Cue.PIANO, aroundPlayer(getPlayer(), 20, 30, 0, 180), 0.6f);
        // The fog lifts a bit, far enough to see it watching
        atmosphere.setFog(Math.max(6, (int) Math.ceil(WATCH_DISTANCES[0] / 16.0) + 2), 20);
    }

    private void endLull(long now) {
        darkPhase = true;
        phaseEndsAt = now + paced(120, 240);
        if (stalker != null && stalker.isActive() && stalker.getMode() == Stalker.Mode.WATCHING)
            stalker.despawn();
        closeFog();
    }

    // The fog slowly closes in until they can barely see 2 chunks
    private void closeFog() {
        atmosphere.setFog(2, fast ? 60 : 200);
    }

    private void startRush() {
        rushing = stalker.startRush();
        if (!rushing) return;
        // Everything goes quiet first
        setAmbientMuted(true);
        ambientResumeAt = 0;
    }

    @Override
    public void onEnd(Stalker.Mode mode, @Nullable Location spottedAt) {
        final long now = now();
        if (mode == Stalker.Mode.RUSH) {
            rushing = false;
            sightings = 0;
            nextRushAt = Long.MAX_VALUE;
            ambientResumeAt = now + 8000;
            return;
        }
        if (spottedAt == null) return;
        sightings++;
        if (stage < 2) return; // in stage 1 it's just gone, nothing else
        sound.playCue(Cue.STATIC, spottedAt, 0.6f);
        // The lights go out as soon as they spot it
        if (mode == Stalker.Mode.WATCHING && !darkPhase)
            endLull(now);
    }

    @Override
    public void onRushHit(Location at) {
        final Player player = getPlayer();
        sound.playCue(Cue.SCREAM, at, 1f);
        debug("rush hit");
        // The lightning flash lights up its face
        final Location behind = at.clone().add(player.getEyeLocation().getDirection().multiply(6));
        behind.setY(behind.getWorld().getHighestBlockYAt(behind) + 1);
        strikeFakeLightning(player, behind);
        player.sendHurtAnimation(player.getLocation().getYaw());
        // Then the lights go out for a moment
        tasks.add(Tasks.runLaterSync(10, () -> {
            if (!stopped) flicker(40);
        }));
    }

    // Runs every tick: the stalker and the heartbeat
    private void tick() {
        if (stopped) return;
        atmosphere.tick();
        if (stalker == null) return;
        stalker.tick();

        if (stage < 2 || !stalker.isHeartbeatAudible()) {
            heartbeatCooldown = 0;
            atmosphere.setTint(0);
            return;
        }
        if (--heartbeatCooldown > 0) return;
        final Player player = getPlayer();
        final Location at = stalker.getLocation();
        if (at == null) return;
        final double distance = at.distance(player.getLocation());
        final double far = Math.max(0, Math.min(1, (distance - 2) / 38));
        // The screen edges go red as it gets close
        // It can only take colour away (no red is added), so it has to be strong to show up at night
        atmosphere.setTint(stalker.isCharging() ? 0.95f : (float) (0.4 + (1 - far) * 0.5));
        heartbeatCooldown = stalker.isCharging() ? 5 : (int) Math.round(8 + far * 22);
        player.playSound(player, Sound.ENTITY_WARDEN_HEARTBEAT, SoundCategory.AMBIENT, (float) (1 - far * 0.6), 1f);
    }

    private void track(Player player, long now) {
        final Location location = player.getLocation();
        if (lastPosition.getWorld() != location.getWorld() || lastPosition.distanceSquared(location) > 0.04)
            stillSince = now;
        lastPosition = location;
        if (trail.isEmpty() || now - trail.peekLast().getKey() >= 10_000) {
            trail.addLast(Map.entry(now, location.getBlock().getLocation()));
            while (trail.size() > 18) trail.removeFirst();
        }
    }

    private boolean worldChange(long now) {
        final List<Runnable> attempts = new ArrayList<>();
        final boolean[] done = {false};
        attempts.add(() -> done[0] = fakeWorld.openDoor(now));
        attempts.add(() -> done[0] = fakeWorld.torchesOut(now, stage == 0 ? 1 : stage == 1 ? random().nextInt(1, 3) : random().nextInt(2, 5)));
        if (stage >= 1) {
            attempts.add(() -> done[0] = fakeWorld.openChest(now));
            attempts.add(() -> done[0] = fakeWorld.changeSign(now, stage == 2));
            attempts.add(() -> {
                final Location old = trail.stream().filter(e -> now - e.getKey() >= 60_000)
                        .reduce((a, b) -> b).map(Map.Entry::getValue).orElse(null);
                done[0] = old != null && fakeWorld.leaveBehind(now, old, stage == 2);
            });
        }
        Collections.shuffle(attempts);
        for (Runnable attempt : attempts) {
            attempt.run();
            if (done[0]) return true;
        }
        return false;
    }

    private void caveSound(Player player) {
        final Location at = aroundPlayer(player, 10, 16, 0, 180);
        player.playSound(at, Sound.AMBIENT_CAVE, SoundCategory.AMBIENT, 0.7f, (float) random(0.8, 1.0));
    }

    private void footstepsBehind(Player player) {
        final Location start = groundAround(player, 7, 180 + random(-30, 30), 3);
        if (start == null) return;
        final Vector towards = player.getLocation().toVector().subtract(start.toVector()).setY(0).normalize().multiply(0.7);
        final int steps = random().nextInt(2, 5);
        for (int i = 0; i < steps; i++) {
            final Location at = start.clone().add(towards.clone().multiply(i));
            tasks.add(Tasks.runLaterSync(1 + i * 7L, () -> {
                if (stopped || !player.isOnline()) return;
                final Sound step = at.clone().subtract(0, 0.5, 0).getBlock().getBlockData().getSoundGroup().getStepSound();
                player.playSound(at, step, SoundCategory.PLAYERS, 0.6f, 1f);
            }));
        }
    }

    /**
     * A random point around the player
     *
     * @param yawCenter degrees from their look direction (180 = behind)
     * @param spread    up to this many degrees either way
     */
    private static Location aroundPlayer(Player player, double minDistance, double maxDistance, double yawCenter, double spread) {
        final Location base = player.getLocation();
        final Vector dir = horizontalDirection(base).rotateAroundY(-Math.toRadians(yawCenter + random(-spread, spread)));
        return base.add(dir.multiply(random(minDistance, maxDistance))).add(0, random(0, 2), 0);
    }

    private void applyDarkness() {
        final Player player = getPlayer();
        if (!player.hasPotionEffect(PotionEffectType.DARKNESS))
            player.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, PotionEffect.INFINITE_DURATION, 0, false, false, false));
    }

    private void removeDarkness() {
        getPlayer().removePotionEffect(PotionEffectType.DARKNESS);
    }

    /**
     * The lights go out for a moment (the only place the darkness effect is still used)
     */
    private void flicker(int ticks) {
        // The lights go out for a moment
        flickerUntil = now() + ticks * 50L;
        applyDarkness();
        // In the haunted stage the blackout sometimes comes with a burst of static
        if (stage == 2 && random().nextInt(100) < 35)
            sound.playCue(Cue.STATIC, null, 0.3f);
        tasks.add(Tasks.runLaterSync(ticks, () -> {
            if (!stopped) removeDarkness();
        }));
    }

    private void strikeLightningInView(Player player) {
        final Location eye = player.getEyeLocation();
        final Vector direction = horizontalDirection(eye).rotateAroundY(Math.toRadians(random(-30, 30)));
        final Location target = eye.clone().add(direction.multiply(random(20, 50)));
        final World world = target.getWorld();
        target.setY(world.getHighestBlockYAt(target) + 1);
        strikeFakeLightning(player, target);
    }

    // Client-side only bolt, so nobody else sees or hears it
    private void strikeFakeLightning(Player player, Location at) {
        final int id = SpigotReflectionUtil.generateEntityId();
        plugin.getPacketHandler().spawnLightning(player, id, UUID.randomUUID(), at.getX(), at.getY(), at.getZ());
        lightningIds.add(id);
        // A bolt only lasts a few ticks, but make sure the entity is gone
        tasks.add(Tasks.runLaterSync(40, () -> {
            if (lightningIds.remove(id) && player.isOnline())
                plugin.getPacketHandler().destroyEntities(player, id);
        }));
    }

    // The client drops fake entities and blocks on respawn / world change
    @EventHandler
    public void onChangeWorld(PlayerChangedWorldEvent event) {
        if (isTarget(event.getPlayer())) {
            resetClientState();
            tasks.add(Tasks.runLaterSync(5, () -> {
                if (!stopped) atmosphere.resend();
            }));
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (isTarget(event.getPlayer())) {
            resetClientState();
            tasks.add(Tasks.runLaterSync(5, () -> {
                if (!stopped) atmosphere.resend();
            }));
        }
    }

    private void resetClientState() {
        if (stalker != null && stalker.isActive()) {
            final boolean wasRush = stalker.getMode() == Stalker.Mode.RUSH;
            stalker.despawn();
            if (wasRush) onEnd(Stalker.Mode.RUSH, null);
        }
        fakeWorld.forget();
        lightningIds.clear();
    }

    @Override
    public void onStop() throws Exception {
        stopped = true;
        if (director != null) director.cancel();
        if (ticker != null) ticker.cancel();
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        if (sound != null) sound.stop();
        if (stalker != null) stalker.stop();

        final Player player = getPlayer();
        if (player == null || !player.isOnline()) return;
        if (fakeWorld != null) fakeWorld.restoreAll();
        if (!lightningIds.isEmpty())
            plugin.getPacketHandler().destroyEntities(player, lightningIds.stream().mapToInt(Integer::intValue).toArray());
        lightningIds.clear();
        player.removePotionEffect(PotionEffectType.DARKNESS);
        if (atmosphere != null) atmosphere.restore();
        player.stopSound(Sound.ENTITY_WARDEN_HEARTBEAT, SoundCategory.AMBIENT);
    }

}
