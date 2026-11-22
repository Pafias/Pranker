package me.pafias.pranker.utils.audio;

import me.pafias.pranker.Pranker;
import me.pafias.pranker.pranks.modules.horror.Cue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Indexes and decodes the sounds bundled under resources/horror.
 * <ul>
 *     <li>horror/ambient: tracks split into chunks named &lt;track letter&gt;&lt;chunk index&gt;.ogg (a0, a1, ... b0, b1, ...)</li>
 *     <li>horror/effect: standalone one-shot sound effects</li>
 * </ul>
 */
public final class HorrorSounds {

    private static final String AMBIENT_DIR = "horror/ambient/";
    private static final String EFFECT_DIR = "horror/effect/";
    private static final Pattern CHUNK_PATTERN = Pattern.compile("([a-z]+)(\\d+)\\.ogg");

    private static List<List<String>> ambientTracks;
    private static List<String> effects;
    // Effects are short so they're cached; ambient chunks are streamed (decoded on demand) to save memory
    private static final Map<String, short[]> effectCache = new ConcurrentHashMap<>();

    private HorrorSounds() {
    }

    /**
     * @return every ambient track, each one being its chunk resource paths in playback order
     */
    public static synchronized List<List<String>> getAmbientTracks() {
        if (ambientTracks == null) index();
        return ambientTracks;
    }

    public static synchronized List<String> getEffects() {
        if (effects == null) index();
        return effects;
    }

    public static CompletableFuture<short[]> loadAsync(String path) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return decode(path);
            } catch (IOException ex) {
                throw new RuntimeException("Failed to decode " + path, ex);
            }
        });
    }

    public static CompletableFuture<short[]> loadEffectAsync(String path) {
        final short[] cached = effectCache.get(path);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        return loadAsync(path).thenApply(audio -> {
            effectCache.put(path, audio);
            return audio;
        });
    }

    /**
     * Picks a random sound for the cue. Chains rattle: all chain sounds back to back with short gaps.
     */
    public static CompletableFuture<short[]> loadCueAsync(Cue cue) {
        final List<String> paths = new ArrayList<>();
        for (String group : cue.getGroups())
            paths.addAll(getEffectGroup(group));
        if (paths.isEmpty()) return CompletableFuture.completedFuture(new short[0]);
        if (cue != Cue.CHAINS)
            return loadEffectAsync(paths.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(paths.size())));

        Collections.shuffle(paths);
        final List<CompletableFuture<short[]>> parts = paths.stream().map(HorrorSounds::loadEffectAsync).toList();
        return CompletableFuture.allOf(parts.toArray(new CompletableFuture[0])).thenApply(v -> {
            final java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
            final List<short[]> clips = parts.stream().map(CompletableFuture::join).toList();
            final int[] gaps = clips.stream().mapToInt(c -> random.nextInt(OggDecoder.TARGET_SAMPLE_RATE / 6, OggDecoder.TARGET_SAMPLE_RATE / 2)).toArray();
            int length = 0;
            for (int i = 0; i < clips.size(); i++) length += clips.get(i).length + gaps[i];
            final short[] out = new short[length];
            int position = 0;
            for (int i = 0; i < clips.size(); i++) {
                System.arraycopy(clips.get(i), 0, out, position, clips.get(i).length);
                position += clips.get(i).length + gaps[i];
            }
            return out;
        });
    }

    /**
     * @param group the file name without its trailing number (e.g. "laugh" for laugh0..laugh5, but not laughlong)
     */
    public static List<String> getEffectGroup(String group) {
        final List<String> paths = new ArrayList<>();
        for (String path : getEffects()) {
            final String name = path.substring(path.lastIndexOf('/') + 1, path.length() - ".ogg".length());
            if (name.replaceAll("\\d+$", "").equals(group))
                paths.add(path);
        }
        return paths;
    }

    private static short[] decode(String path) throws IOException {
        final InputStream in = Pranker.get().getResource(path);
        if (in == null) throw new IOException("Missing resource " + path);
        return OggDecoder.decode(in);
    }

    // Resources inside a jar can't be listed through the class loader, so read the jar's entries directly
    private static void index() {
        final Map<String, TreeMap<Integer, String>> tracks = new TreeMap<>();
        final List<String> effectList = new ArrayList<>();
        try {
            final File jar = new File(HorrorSounds.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            try (JarFile file = new JarFile(jar)) {
                final Enumeration<JarEntry> entries = file.entries();
                while (entries.hasMoreElements()) {
                    final String name = entries.nextElement().getName();
                    if (!name.endsWith(".ogg")) continue;
                    if (name.startsWith(AMBIENT_DIR)) {
                        final Matcher matcher = CHUNK_PATTERN.matcher(name.substring(AMBIENT_DIR.length()));
                        if (matcher.matches())
                            tracks.computeIfAbsent(matcher.group(1), k -> new TreeMap<>()).put(Integer.parseInt(matcher.group(2)), name);
                    } else if (name.startsWith(EFFECT_DIR)) {
                        effectList.add(name);
                    }
                }
            }
        } catch (Exception ex) {
            Pranker.get().getLogger().warning("Failed to index horror sounds: " + ex.getMessage());
        }
        final List<List<String>> trackList = new ArrayList<>();
        tracks.values().forEach(chunks -> trackList.add(List.copyOf(chunks.values())));
        ambientTracks = Collections.unmodifiableList(trackList);
        effects = Collections.unmodifiableList(effectList);
    }

}
