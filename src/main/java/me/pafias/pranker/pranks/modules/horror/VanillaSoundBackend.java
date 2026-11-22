package me.pafias.pranker.pranks.modules.horror;

import me.pafias.putils.Tasks;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Fallback for players without Simple Voice Chat: vanilla sounds sent only to the victim.
 */
public class VanillaSoundBackend implements SoundBackend {

    // Descending minor melody for the "piano" cue (semitones relative to F#3, note block pitch range)
    private static final int[] PIANO_NOTES = {19, 17, 14, 12, 10, 12, 7};

    private final Player player;
    private final List<BukkitTask> tasks = new ArrayList<>();
    private BukkitTask ambientTask;
    private boolean muted;

    public VanillaSoundBackend(Player player) {
        this.player = player;
    }

    @Override
    public void startAmbient() {
        if (ambientTask != null) return;
        // Loop disc 11 (it's ~71 seconds long)
        ambientTask = Tasks.runRepeatingSync(0, 90 * 20, () -> {
            if (!muted && player.isOnline())
                player.playSound(player, Sound.MUSIC_DISC_11, SoundCategory.RECORDS, 1f, 1f);
        });
    }

    @Override
    public void setAmbientMuted(boolean muted) {
        if (this.muted == muted) return;
        this.muted = muted;
        if (muted)
            player.stopSound(Sound.MUSIC_DISC_11, SoundCategory.RECORDS);
        else if (ambientTask != null)
            player.playSound(player, Sound.MUSIC_DISC_11, SoundCategory.RECORDS, 1f, 1f);
    }

    @Override
    public void playCue(Cue cue, @Nullable Location at, float volume) {
        final Location loc = at != null ? at : player.getLocation();
        switch (cue) {
            case CREEPY -> play(loc, Sound.AMBIENT_CAVE, SoundCategory.AMBIENT, volume, 0.8f);
            case CRIES -> play(loc, Sound.ENTITY_GHAST_AMBIENT, SoundCategory.AMBIENT, volume * 0.5f, 0.7f);
            case LAUGH -> play(loc, Sound.ENTITY_WITCH_CELEBRATE, SoundCategory.HOSTILE, volume, 0.5f);
            case STATIC -> play(loc, Sound.ENTITY_ENDERMAN_TELEPORT, SoundCategory.HOSTILE, volume * 0.6f, 0.5f);
            case SCREAM -> {
                play(loc, Sound.ENTITY_ENDERMAN_SCREAM, SoundCategory.HOSTILE, volume, 0.5f);
                play(loc, Sound.ENTITY_GHAST_SCREAM, SoundCategory.HOSTILE, volume, 0.6f);
            }
            case CHAINS -> {
                for (int i = 0; i < 5; i++)
                    later(i * 5L, () -> play(loc, Sound.BLOCK_CHAIN_STEP, SoundCategory.BLOCKS, volume, 0.6f));
            }
            case PIANO -> {
                for (int i = 0; i < PIANO_NOTES.length; i++) {
                    final float pitch = (float) Math.pow(2, (PIANO_NOTES[i] - 12) / 12.0);
                    later(i * 9L, () -> play(loc, Sound.BLOCK_NOTE_BLOCK_HARP, SoundCategory.RECORDS, volume, pitch));
                }
            }
        }
    }

    private void play(Location loc, Sound sound, SoundCategory category, float volume, float pitch) {
        if (player.isOnline())
            player.playSound(loc, sound, category, volume, pitch);
    }

    private void later(long delay, Runnable runnable) {
        if (delay <= 0) runnable.run();
        else tasks.add(Tasks.runLaterSync(delay, runnable));
    }

    @Override
    public void stop() {
        if (ambientTask != null) ambientTask.cancel();
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        if (player.isOnline())
            player.stopSound(Sound.MUSIC_DISC_11, SoundCategory.RECORDS);
    }

}
