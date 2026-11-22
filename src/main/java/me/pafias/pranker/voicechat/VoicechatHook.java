package me.pafias.pranker.voicechat;

import me.pafias.pranker.pranks.modules.horror.SoundBackend;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

/**
 * Safe entry point to Simple Voice Chat: this class never references the voice chat API itself,
 * so it can be used whether or not the "voicechat" plugin is installed.
 */
public final class VoicechatHook {

    private static boolean enabled = false;

    private VoicechatHook() {
    }

    /**
     * Only call after checking the "voicechat" plugin is enabled
     */
    public static void register(JavaPlugin plugin) {
        enabled = VoicechatBridge.register(plugin);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * @return a voice chat sound backend for the player, or null if they can't hear voice chat
     */
    @Nullable
    public static SoundBackend createHorrorAudio(Player player) {
        if (!enabled) return null;
        try {
            return VoicechatBridge.createHorrorAudio(player);
        } catch (LinkageError e) {
            // Installed voice chat version is missing something we use
            Bukkit.getLogger().warning("[Pranker] Voice chat audio failed (" + e + "), is Simple Voice Chat up to date?");
            return null;
        }
    }

    /**
     * @return why voice chat audio can't be used for the player right now, or null if it can
     */
    @Nullable
    public static String unavailableReason(Player player) {
        if (!enabled) return "Simple Voice Chat isn't installed or didn't hook";
        try {
            return VoicechatBridge.unavailableReason(player);
        } catch (LinkageError e) {
            return "incompatible Simple Voice Chat version (" + e + ")";
        }
    }

}
