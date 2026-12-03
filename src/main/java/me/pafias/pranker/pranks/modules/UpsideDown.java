package me.pafias.pranker.pranks.modules;

import com.destroystokyo.paper.profile.PlayerProfile;
import me.pafias.pranker.Victim;
import me.pafias.pranker.pranks.Prank;
import me.pafias.pranker.pranks.Pranks;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public class UpsideDown extends Prank {

    public UpsideDown(Victim victim) {
        super(Pranks.UPSIDE_DOWN, victim);
    }

    private PlayerProfile originalProfile;

    @Override
    public void onStart() {
        final Player player = getPlayer();
        originalProfile = player.getPlayerProfile();
        final PlayerProfile dinnerbone = Bukkit.createProfileExact(originalProfile.getId(), "Dinnerbone");
        dinnerbone.setProperties(originalProfile.getProperties());
        player.setPlayerProfile(dinnerbone);
    }

    @Override
    public void onStop() {
        if (originalProfile == null)
            return;

        final Player player = getPlayer();
        if (player != null && player.isOnline())
            player.setPlayerProfile(originalProfile);

        originalProfile = null;
    }

}
