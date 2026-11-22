package me.pafias.pranker.pranks.modules;

import me.pafias.pranker.Victim;
import me.pafias.pranker.pranks.Prank;
import me.pafias.pranker.pranks.Pranks;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public class WeakArmor extends Prank {

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    public WeakArmor(Victim victim) {
        super(Pranks.WEAK_ARMOR, victim);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (!isTarget(player)) return;
        final PlayerInventory inventory = player.getInventory();
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            final ItemStack item = inventory.getItem(slot);
            // ItemStack#isEmpty is 1.20+
            if (item == null || item.getType().isAir()) continue;
            inventory.setItem(slot, null);
            try {
                player.broadcastSlotBreak(slot);
            } catch (NoSuchMethodError ex) {
                // 1.19+, older versions just get the sound
                player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ITEM_BREAK, 0.8F, 0.8F + (float) Math.random() * 0.4F);
            }
        }
    }

    @Override
    public void onStart() {

    }

    @Override
    public void onStop() {

    }
}
