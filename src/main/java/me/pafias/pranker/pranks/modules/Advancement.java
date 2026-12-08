package me.pafias.pranker.pranks.modules;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementDisplay;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementHolder;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementProgress;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementType;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAdvancements;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import me.pafias.pranker.Victim;
import me.pafias.pranker.pranks.Prank;
import me.pafias.pranker.pranks.Pranks;
import me.pafias.putils.Tasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.*;

/**
 * Pops a fake "Advancement Made!" toast up on the player's screen. Nobody else sees anything: the advancement only
 * ever exists on the player's client, and is removed again right after the toast shows
 * <p>
 * Args: leading options ({@code type=<task|goal|challenge>}, {@code icon=<item>}), then the title, which takes &
 * color codes
 */
public class Advancement extends Prank {

    private static final String CRITERION = "pranked";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final AdvancementType advancementType;
    private final Material icon;
    private final Component title;

    public Advancement(Victim victim, String... args) {
        super(Pranks.ADVANCEMENT, victim, args);

        AdvancementType type = AdvancementType.TASK;
        Material icon = Material.GRASS_BLOCK;
        int i = 0;
        for (; i < args.length; i++) {
            final String arg = args[i].toLowerCase(Locale.ROOT);
            if (arg.startsWith("type=")) {
                type = parseType(arg.substring(5));
                if (type == null)
                    throw new IllegalArgumentException("Invalid type: " + arg.substring(5) + " (task, goal or challenge)");
            } else if (arg.startsWith("icon=")) {
                icon = Material.matchMaterial(arg.substring(5));
                if (icon == null || !icon.isItem() || icon.isAir())
                    throw new IllegalArgumentException("Invalid icon item: " + arg.substring(5));
            } else {
                break;
            }
        }

        // Everything after the options is the title
        final String titleText = String.join(" ", Arrays.copyOfRange(args, i, args.length)).trim();

        this.advancementType = type;
        this.icon = icon;
        if (titleText.isEmpty())
            throw new IllegalArgumentException("Missing the title, e.g. advancement type=challenge icon=dirt &6Dirt Connoisseur");
        this.title = LEGACY.deserialize(titleText);
    }

    @Override
    public void onStart() throws Exception {
        final Player player = getPlayer();
        // Fresh id every time, so the client never thinks it's already been granted
        final ResourceLocation id = new ResourceLocation("pranker", "prank_" + UUID.randomUUID().toString().replace("-", ""));

        final AdvancementDisplay display = new AdvancementDisplay(title, Component.empty(),
                SpigotConversionUtil.fromBukkitItemStack(new ItemStack(icon)), advancementType,
                null, true, true);
        final List<String> criteria = Collections.singletonList(CRITERION);
        // The criteria list is only written before 1.20.2, the requirements always
        final com.github.retrooper.packetevents.protocol.advancements.Advancement advancement =
                new com.github.retrooper.packetevents.protocol.advancements.Advancement(null, display, criteria,
                        Collections.singletonList(criteria), false);
        final Map<String, AdvancementProgress.CriterionProgress> progress =
                Collections.singletonMap(CRITERION, new AdvancementProgress.CriterionProgress(System.currentTimeMillis()));

        // Added already complete, which is what makes the client show the toast (and play the challenge jingle)
        send(player, new WrapperPlayServerUpdateAdvancements(false,
                Collections.singletonList(new AdvancementHolder(id, advancement, 0, 0)),
                Collections.emptySet(),
                Collections.singletonMap(id, new AdvancementProgress(progress)),
                true));
        // The toast keeps its own copy, so it can leave the advancement screen right away
        Tasks.runLaterSync(20, () -> {
            if (player.isOnline())
                send(player, new WrapperPlayServerUpdateAdvancements(false, Collections.emptyList(),
                        Collections.singleton(id), Collections.emptyMap(), true));
        });

        plugin.getPrankManager().removePlayer(getVictim(), getType());
    }

    @Override
    public void onStop() throws Exception {
    }

    private void send(Player player, WrapperPlayServerUpdateAdvancements packet) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(player, packet);
    }

    private static AdvancementType parseType(String input) {
        for (AdvancementType type : AdvancementType.values())
            if (type.name().equalsIgnoreCase(input))
                return type;
        return null;
    }

    public static List<String> options(String[] args) {
        // Only complete options while every argument before this one was an option too
        for (int i = 2; i < args.length - 1; i++) {
            final String arg = args[i].toLowerCase(Locale.ROOT);
            if (!arg.startsWith("type=") && !arg.startsWith("icon="))
                return Collections.emptyList();
        }
        final String current = args[args.length - 1].toLowerCase(Locale.ROOT);
        final List<String> options = new ArrayList<>();
        if (current.startsWith("type=")) {
            for (AdvancementType type : AdvancementType.values())
                options.add("type=" + type.name().toLowerCase(Locale.ROOT));
        } else if (current.startsWith("icon=")) {
            for (Material material : Material.values())
                if (!material.isLegacy() && material.isItem() && !material.isAir())
                    options.add("icon=" + material.name().toLowerCase(Locale.ROOT));
        } else {
            options.addAll(List.of("type=", "icon=", "<title>"));
        }
        return options.stream().filter(o -> o.startsWith(current)).toList();
    }

}
