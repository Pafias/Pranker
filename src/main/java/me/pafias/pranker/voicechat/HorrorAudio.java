package me.pafias.pranker.voicechat;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.ServerLevel;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import me.pafias.pranker.Pranker;
import me.pafias.pranker.pranks.modules.horror.Cue;
import me.pafias.pranker.pranks.modules.horror.SoundBackend;
import me.pafias.pranker.utils.audio.HorrorSounds;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Plays the Horror prank sounds to a single player through Simple Voice Chat.
 * Static channels play "inside their head", locational channels come from a point in the world.
 * Both are only heard by the victim.
 */
final class HorrorAudio implements SoundBackend {

    private static final int FRAME_SIZE = 960; // 20ms at 48kHz
    private static final float LOCATIONAL_DISTANCE = 48;

    private final VoicechatServerApi api;
    private final Player player;
    private final UUID playerId;
    private final VoicechatConnection connection;
    private final StaticAudioChannel ambientChannel;
    private final List<AudioPlayer> cuePlayers = new CopyOnWriteArrayList<>();

    private AmbientStream ambientStream;
    private AudioPlayer ambientPlayer;
    private volatile boolean stopped;

    private HorrorAudio(VoicechatServerApi api, Player player, VoicechatConnection connection, StaticAudioChannel ambientChannel) {
        this.api = api;
        this.player = player;
        this.playerId = player.getUniqueId();
        this.connection = connection;
        this.ambientChannel = ambientChannel;
    }

    /**
     * @return a HorrorAudio for the player, or null if they don't have voice chat installed, connected and undeafened
     */
    static HorrorAudio create(Player player) {
        if (unavailableReason(player) != null) return null;
        final VoicechatServerApi api = VoicechatBridge.getApi();
        final VoicechatConnection connection = api.getConnectionOf(player.getUniqueId());

        final StaticAudioChannel ambient = api.createStaticAudioChannel(UUID.randomUUID(), api.fromServerLevel(player.getWorld()), connection);
        if (ambient == null) return null;
        // Still reach the player if they're in an isolated voice chat group
        ambient.setBypassGroupIsolation(true);
        return new HorrorAudio(api, player, connection, ambient);
    }

    /**
     * @return why the player can't hear voice chat audio right now, or null if they can
     */
    @Nullable
    static String unavailableReason(Player player) {
        final VoicechatServerApi api = VoicechatBridge.getApi();
        if (api == null) return "the voice chat server API isn't available yet";
        if (HorrorSounds.getAmbientTracks().isEmpty() && HorrorSounds.getEffects().isEmpty())
            return "no horror sounds were found in the jar";
        final VoicechatConnection connection = api.getConnectionOf(player.getUniqueId());
        if (connection == null) return "they have no voice chat connection";
        if (!connection.isInstalled()) return "they don't have the voice chat mod installed";
        if (!connection.isConnected()) return "they aren't connected to voice chat";
        if (connection.isDisabled()) return "they have voice chat sound disabled";
        return null;
    }

    @Override
    public void startAmbient() {
        if (stopped || ambientPlayer != null || HorrorSounds.getAmbientTracks().isEmpty()) return;
        ambientStream = new AmbientStream(HorrorSounds.getAmbientTracks());
        ambientPlayer = api.createAudioPlayer(ambientChannel, api.createEncoder(OpusEncoderMode.AUDIO), ambientStream);
        ambientPlayer.startPlaying();
    }

    @Override
    public void setAmbientMuted(boolean muted) {
        if (ambientStream != null) ambientStream.muted = muted;
    }

    @Override
    public void playCue(Cue cue, @Nullable Location at, float volume) {
        if (stopped) return;
        // Grab the world/position on the main thread, play once decoded
        final ServerLevel level = api.fromServerLevel(player.getWorld());
        final double x = at != null ? at.getX() : 0, y = at != null ? at.getY() : 0, z = at != null ? at.getZ() : 0;
        HorrorSounds.loadCueAsync(cue).whenComplete((audio, ex) -> {
            if (ex != null) {
                Pranker.get().getLogger().warning("Failed to load horror sound: " + ex.getMessage());
                return;
            }
            if (audio == null || audio.length == 0) return;
            synchronized (this) {
                if (stopped) return;
                final AudioChannel channel;
                // Locational audio doesn't reach players in isolated groups, those get it "in their head" instead
                final Group group = connection.getGroup();
                if (at == null || (group != null && group.getType() == Group.Type.ISOLATED)) {
                    final StaticAudioChannel staticChannel = api.createStaticAudioChannel(UUID.randomUUID(), level, connection);
                    if (staticChannel == null) return;
                    staticChannel.setBypassGroupIsolation(true);
                    channel = staticChannel;
                } else {
                    final LocationalAudioChannel locational = api.createLocationalAudioChannel(UUID.randomUUID(), level, api.createPosition(x, y, z));
                    if (locational == null) return;
                    locational.setDistance(LOCATIONAL_DISTANCE);
                    locational.setFilter(listener -> listener.getUuid().equals(playerId));
                    channel = locational;
                }
                final AudioPlayer audioPlayer = api.createAudioPlayer(channel, api.createEncoder(OpusEncoderMode.AUDIO), scale(audio, volume));
                cuePlayers.add(audioPlayer);
                audioPlayer.setOnStopped(() -> cuePlayers.remove(audioPlayer));
                audioPlayer.startPlaying();
            }
        });
    }

    private static short[] scale(short[] audio, float volume) {
        if (volume == 1f) return audio;
        final short[] scaled = new short[audio.length];
        for (int i = 0; i < audio.length; i++)
            scaled[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(audio[i] * volume)));
        return scaled;
    }

    @Override
    public synchronized void stop() {
        stopped = true;
        if (ambientStream != null) ambientStream.stopped = true;
        if (ambientPlayer != null) ambientPlayer.stopPlaying();
        cuePlayers.forEach(AudioPlayer::stopPlaying);
        cuePlayers.clear();
        ambientChannel.flush();
        ambientChannel.clearTargets();
    }

    /**
     * Supplies 20ms frames from the ambient chunks, decoding the next chunk in the background
     * while the current one plays. Returns null once stopped, which ends the audio player.
     */
    private static final class AmbientStream implements Supplier<short[]> {

        private final List<List<String>> tracks;
        private volatile boolean stopped;
        private volatile boolean muted;

        private int trackIndex = -1;
        private int chunkIndex = -1;
        private short[] current;
        private int position;
        private CompletableFuture<short[]> next;

        private AmbientStream(List<List<String>> tracks) {
            this.tracks = tracks;
            this.next = HorrorSounds.loadAsync(advance());
        }

        @Override
        public short[] get() {
            if (stopped) return null;
            final short[] frame = new short[FRAME_SIZE];
            if (muted) return frame;
            int filled = 0;
            while (filled < FRAME_SIZE) {
                if (current != null && position < current.length) {
                    final int count = Math.min(FRAME_SIZE - filled, current.length - position);
                    System.arraycopy(current, position, frame, filled, count);
                    position += count;
                    filled += count;
                    continue;
                }
                // Current chunk finished, swap to the next one if it's decoded (otherwise pad with silence)
                if (!next.isDone()) break;
                current = next.isCompletedExceptionally() ? null : next.join();
                position = 0;
                next = HorrorSounds.loadAsync(advance());
                if (current == null) break;
            }
            return frame;
        }

        // Moves to the next chunk, or a random different track once the current track is over
        private String advance() {
            if (trackIndex < 0 || ++chunkIndex >= tracks.get(trackIndex).size()) {
                int newTrack = ThreadLocalRandom.current().nextInt(tracks.size());
                if (tracks.size() > 1 && newTrack == trackIndex)
                    newTrack = (newTrack + 1) % tracks.size();
                trackIndex = newTrack;
                chunkIndex = 0;
            }
            return tracks.get(trackIndex).get(chunkIndex);
        }

    }

}
