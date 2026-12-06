package dev.deadstreets.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.NamespacedKey;

import java.util.List;
import java.util.UUID;

/**
 * Server-wide Evil Eye ward. Its two-day duration uses a world's persisted full-time
 * clock, so it measures Minecraft days and survives server restarts.
 */
final class EvilEyeManager {
    private static final long TICKS_PER_DAY = 24_000L;
    private static final long DEFAULT_DURATION_DAYS = 2L;

    private final DeadStreetsPlugin plugin;
    private final NamespacedKey pendantKey;
    private UUID clockWorldId;
    private long expiresAtWorldTime;

    EvilEyeManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.pendantKey = new NamespacedKey(plugin, "evil_eye_pendant_v1");
        String savedWorld = plugin.getConfig().getString("evil-eye.clock-world", "");
        if (savedWorld != null && !savedWorld.isBlank()) {
            try { clockWorldId = UUID.fromString(savedWorld); }
            catch (IllegalArgumentException ignored) { clockWorldId = null; }
        }
        expiresAtWorldTime = Math.max(0L,
                plugin.getConfig().getLong("evil-eye.expires-at-world-time", 0L));
    }

    ItemStack createPendant() {
        ItemStack item = new ItemStack(Material.ECHO_SHARD, 1);
        var meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey(plugin, "evil_eye_pendant"));
        meta.displayName(Component.text("Evil Eye Pendant", NamedTextColor.DARK_PURPLE));
        meta.lore(List.of(
                Component.text("A cold eye watches the coming night.", NamedTextColor.GRAY),
                Component.text("Skips the next Blood Moon, or ends one already in progress.", NamedTextColor.RED),
                Component.text("Prevents new hordes from forming for 2 Minecraft days.", NamedTextColor.DARK_PURPLE),
                Component.text("Cannot be activated while another ward is still active.", NamedTextColor.DARK_GRAY)
        ));
        meta.getPersistentDataContainer().set(pendantKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    boolean isPendant(ItemStack item) {
        if (item == null || item.getType() != Material.ECHO_SHARD || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(pendantKey, PersistentDataType.BYTE);
    }

    /**
     * Activates the single server-wide ward. A second player cannot consume another
     * pendant while this effect remains active.
     */
    boolean activate() {
        if (active()) return false;
        World clock = clockWorld();
        if (clock == null) {
            plugin.getLogger().warning("Cannot activate Evil Eye: no loaded world clock is available.");
            return false;
        }

        long days = Math.max(1L, Math.min(7L,
                plugin.getConfig().getLong("evil-eye.duration-days", DEFAULT_DURATION_DAYS)));
        clockWorldId = clock.getUID();
        expiresAtWorldTime = Math.addExact(clock.getFullTime(), days * TICKS_PER_DAY);
        persist();

        if (plugin.bloodMoon() != null) plugin.bloodMoon().skipForEvilEye();
        plugin.getLogger().info("Evil Eye activated; new hordes are suppressed for "
                + days + " Minecraft days and the next Blood Moon is skipped.");
        return true;
    }

    boolean active() {
        if (expiresAtWorldTime <= 0L) return false;
        World clock = clockWorld();
        if (clock == null) return true; // Fail closed rather than silently losing an active ward.
        if (clock.getFullTime() < expiresAtWorldTime) return true;
        clear();
        return false;
    }

    long remainingTicks() {
        if (!active()) return 0L;
        World clock = clockWorld();
        return clock == null ? expiresAtWorldTime : Math.max(0L, expiresAtWorldTime - clock.getFullTime());
    }

    private World clockWorld() {
        if (clockWorldId != null) {
            World saved = Bukkit.getWorld(clockWorldId);
            if (saved != null) return saved;
        }
        if (expiresAtWorldTime > 0L) return null;
        return Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().getFirst();
    }

    private void persist() {
        plugin.getConfig().set("evil-eye.clock-world", clockWorldId == null ? "" : clockWorldId.toString());
        plugin.getConfig().set("evil-eye.expires-at-world-time", expiresAtWorldTime);
        plugin.saveConfig();
    }

    private void clear() {
        expiresAtWorldTime = 0L;
        clockWorldId = null;
        persist();
    }
}
