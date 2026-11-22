package me.pafias.pranker.pranks.modules.horror;

import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

/**
 * Plays the horror sounds to the victim only, either through Simple Voice Chat or with vanilla sounds.
 */
public interface SoundBackend {

    /**
     * Starts the looping background music
     */
    void startAmbient();

    void setAmbientMuted(boolean muted);

    /**
     * @param at where the sound comes from, or null to play it "inside their head"
     */
    void playCue(Cue cue, @Nullable Location at, float volume);

    void stop();

}
