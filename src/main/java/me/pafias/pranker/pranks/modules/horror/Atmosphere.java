package me.pafias.pranker.pranks.modules.horror;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.WeatherType;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;

/**
 * The victim-only mood of the Horror prank, used instead of a constant darkness effect:
 * <ul>
 *     <li>Time slowly moving into night (player time, nobody else sees it)</li>
 *     <li>Rain (player weather)</li>
 *     <li>Fog closing in, by lowering the view distance the server tells their client.
 *     The client renders at most that far and puts its fog right at the edge</li>
 *     <li>A red tint at the edges of the screen, from a fake world border with a huge warning distance</li>
 * </ul>
 * Everything is put back by {@link #restore()}.
 */
public final class Atmosphere {

    private static final int DAY = 24000;
    private static final int DAWN = 23000;
    // Distance from the player (at the centre) to the fake border's edge, far enough to never see the border itself
    private static final double BORDER_RADIUS = 1000;
    private static final int MIN_FOG = 2;

    private final Player player;

    // Time
    private boolean timeTouched;
    private long fullTime;
    private long targetDayTime = -1;
    private int timeSpeed;
    private boolean timeReached = true;

    private boolean weatherTouched;

    // Fog (view distance in chunks)
    private final int originalView;
    private int view;
    private int viewTarget = -1;
    private int viewStepTicks;
    private int viewCooldown;
    private boolean viewTouched;

    // Red tint, 0 to 1
    private float tint, tintTarget;
    private float sentTint;
    private int tintCooldown;

    public Atmosphere(Player player) {
        this.player = player;
        this.originalView = Math.max(MIN_FOG, Math.min(player.getSendViewDistance(), player.getClientViewDistance()));
        this.view = originalView;
    }

    /**
     * Moves their time forward to the given time of day, unless it's already between that and dawn
     *
     * @param speed game ticks per tick (1 is normal speed)
     */
    public void nightfall(long dayTime, int speed) {
        if (!timeTouched) {
            fullTime = player.getPlayerTime();
            timeTouched = true;
        }
        targetDayTime = dayTime;
        timeSpeed = speed;
        final long current = fullTime % DAY;
        timeReached = current >= dayTime && current < DAWN;
        if (timeReached) sendTime();
    }

    public void setRain(boolean rain) {
        if (rain) {
            player.setPlayerWeather(WeatherType.DOWNFALL);
            weatherTouched = true;
        } else if (weatherTouched) {
            player.resetPlayerWeather();
            weatherTouched = false;
        }
    }

    /**
     * Moves the fog edge towards the given distance one chunk at a time
     *
     * @param chunks    how far they can see, -1 for their normal distance
     * @param stepTicks ticks between each chunk
     */
    public void setFog(int chunks, int stepTicks) {
        viewTarget = chunks < 0 ? originalView : Math.max(MIN_FOG, Math.min(chunks, originalView));
        viewStepTicks = Math.max(1, stepTicks);
    }

    public int getOriginalView() {
        return originalView;
    }

    /**
     * @param intensity 0 (none) to 1 (fully red edges), faded towards smoothly
     */
    public void setTint(float intensity) {
        tintTarget = Math.max(0, Math.min(0.95f, intensity));
    }

    public void tick() {
        if (!player.isOnline()) return;

        if (!timeReached) {
            final long current = fullTime % DAY;
            final long left = Math.floorMod(targetDayTime - current, DAY);
            if (left <= timeSpeed) {
                fullTime += left;
                timeReached = true;
            } else {
                fullTime += timeSpeed;
            }
            sendTime();
        }

        if (viewTarget >= 0 && view != viewTarget && --viewCooldown <= 0) {
            viewCooldown = viewStepTicks;
            view += view < viewTarget ? 1 : -1;
            sendView();
        }

        tint += (tintTarget - tint) * (tintTarget > tint ? 0.15f : 0.05f);
        if (tintTarget == 0 && tint < 0.02f) tint = 0;
        if (--tintCooldown <= 0 && (Math.abs(tint - sentTint) >= 0.03f || (tint == 0 && sentTint != 0))) {
            tintCooldown = 2;
            sendTint();
        }
    }

    /**
     * Sends everything again, after something on their side was reset (respawn, changing worlds)
     */
    public void resend() {
        if (timeTouched) sendTime();
        if (weatherTouched) player.setPlayerWeather(WeatherType.DOWNFALL);
        if (viewTouched) sendView();
        if (sentTint != 0) sendTint();
    }

    public void restore() {
        if (!player.isOnline()) return;
        if (timeTouched) player.resetPlayerTime();
        if (weatherTouched) player.resetPlayerWeather();
        if (viewTouched) {
            try {
                player.setSendViewDistance(-1); // back to the server's default
            } catch (IllegalArgumentException e) {
                player.setSendViewDistance(originalView);
            }
        }
        if (sentTint != 0) player.setWorldBorder(null);
        timeTouched = weatherTouched = viewTouched = false;
        sentTint = tint = tintTarget = 0;
    }

    private void sendTime() {
        player.setPlayerTime(fullTime, false);
    }

    private void sendView() {
        viewTouched = true;
        player.setSendViewDistance(view);
    }

    private void sendTint() {
        sentTint = tint;
        if (tint <= 0) {
            player.setWorldBorder(null);
            return;
        }
        // The client tints the screen by 1 - (distance to border / warning distance)
        final Location at = player.getLocation();
        final WorldBorder border = Bukkit.createWorldBorder();
        border.setCenter(at.getX(), at.getZ());
        border.setSize(BORDER_RADIUS * 2);
        // setWarningTimeTicks is 1.21.11+
        border.setWarningTime(0);
        border.setWarningDistance((int) Math.ceil(BORDER_RADIUS / (1 - tint)));
        player.setWorldBorder(border);
    }

}
