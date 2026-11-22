package me.pafias.pranker.voicechat;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import me.pafias.pranker.pranks.modules.horror.SoundBackend;
import me.pafias.pranker.Pranker;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Everything that touches the voice chat API directly. Only used through {@link VoicechatHook}.
 */
final class VoicechatBridge {

    private VoicechatBridge() {
    }

    static boolean register(JavaPlugin plugin) {
        final BukkitVoicechatService service = plugin.getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) return false;
        service.registerPlugin(new PrankerVoicechatPlugin());
        plugin.getLogger().info("Hooked into Simple Voice Chat");
        // Check a second later, so a late load shows up in the console right away instead of on the first prank
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (getApi() == null)
                plugin.getLogger().warning("Couldn't connect to Simple Voice Chat, the Horror prank will use vanilla sounds. Restarting the server should fix it.");
        }, 20);
        return true;
    }

    /**
     * @return the voicechat server API, or null if voice chat isn't running yet
     */
    static VoicechatServerApi getApi() {
        final VoicechatServerApi api = PrankerVoicechatPlugin.getServerApi();
        if (api != null) return api;
        // Voice chat only initializes its add-ons once, on the first tick after it starts. If Pranker was (re)loaded
        // after that, initialize() is never called on us, so grab the API from inside voice chat (same as MapPlayer)
        final Plugin voicechat = Bukkit.getPluginManager().getPlugin("voicechat");
        if (voicechat == null || !voicechat.isEnabled()) return null;
        try {
            final Class<?> impl = Class.forName("de.maxhenkel.voicechat.plugins.impl.VoicechatServerApiImpl", true,
                    voicechat.getClass().getClassLoader());
            if (impl.getMethod("instance").invoke(null) instanceof VoicechatServerApi serverApi) {
                PrankerVoicechatPlugin.setServerApi(serverApi);
                Pranker.get().getLogger().info("Connected to Simple Voice Chat (Pranker was loaded after it had started)");
                return serverApi;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Pranker.get().getLogger().warning("Couldn't connect to Simple Voice Chat late: " + e);
        }
        return null;
    }

    static String unavailableReason(Player player) {
        return HorrorAudio.unavailableReason(player);
    }

    static SoundBackend createHorrorAudio(Player player) {
        return HorrorAudio.create(player);
    }

}
