package me.pafias.pranker.voicechat;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import lombok.Getter;

public class PrankerVoicechatPlugin implements VoicechatPlugin {

    @Getter
    private static volatile VoicechatServerApi serverApi;

    static void setServerApi(VoicechatServerApi api) {
        serverApi = api;
    }

    @Override
    public String getPluginId() {
        return "pranker";
    }

    @Override
    public void initialize(VoicechatApi api) {
        // On Bukkit this is already the server API. The started event below won't fire
        // if we registered after the voice chat server came up (e.g. after a plugin reload)
        if (api instanceof VoicechatServerApi serverApi) PrankerVoicechatPlugin.serverApi = serverApi;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> serverApi = event.getVoicechat());
        registration.registerEvent(VoicechatServerStoppedEvent.class, event -> serverApi = null);
    }

}
