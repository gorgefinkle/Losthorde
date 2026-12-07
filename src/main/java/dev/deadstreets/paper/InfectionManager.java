package dev.deadstreets.paper;

import dev.deadstreets.core.InfectionRules;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Drowned;
import org.bukkit.entity.Husk;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Persistent bite infection. The PDC flag survives logout/death; poison is refreshed
 * while infected and can only be cleared by milk or the legacy LOSTLootz Antibiotics item.
 */
final class InfectionManager implements Listener {
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey infectionKey;
    private final NamespacedKey crawlerKey;
    private final NamespacedKey hordeKey;
    private BukkitTask refreshTask;
    private final Set<String> invalidChanceWarnings = new HashSet<>();

    InfectionManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.infectionKey = new NamespacedKey(plugin, "infection_active_v1");
        this.crawlerKey = new NamespacedKey(plugin, "crawler_infectious");
        this.hordeKey = new NamespacedKey(plugin, "horde_id");
    }

    void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        for (Player player : Bukkit.getOnlinePlayers()) restore(player);
        int requestedInterval = Math.max(20, Math.min(1200,
                plugin.getConfig().getInt("infection.poison.refresh-interval-ticks", 100)));
        int interval = Math.min(requestedInterval, Math.max(20, poisonDurationTicks() / 2));
        refreshTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshOnlinePlayers, interval, interval);
    }

    void stop() {
        if (refreshTask != null) refreshTask.cancel();
        refreshTask = null;
    }

    boolean isInfected(Player player) {
        Byte value = player.getPersistentDataContainer().get(infectionKey, PersistentDataType.BYTE);
        return value != null && value == (byte) 1;
    }

    void markCrawler(Zombie zombie) {
        zombie.getPersistentDataContainer().set(crawlerKey, PersistentDataType.BYTE, (byte) 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onZombieHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Zombie zombie) || !(event.getEntity() instanceof Player player)) return;
        if (event.getFinalDamage() <= 0.0 || isInfected(player)) return;
        if (player.getGameMode() == org.bukkit.GameMode.CREATIVE
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) return;
        if (!plugin.getConfig().getBoolean("infection.enabled", true)) return;

        InfectionRules.Profile profile = profile(zombie);
        double chance = InfectionRules.chancePercent(profile, chances());
        double roll = ThreadLocalRandom.current().nextDouble(100.0);
        if (InfectionRules.rollSucceeds(chance, roll)) infect(player, profile);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMilk(PlayerItemConsumeEvent event) {
        if (event.getItem().getType() == Material.MILK_BUCKET && isInfected(event.getPlayer())) {
            cure(event.getPlayer(), "Milk cleared the infection. The poison is gone.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAntibiotics(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !isAntibiotics(event.getItem())) return;
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!isInfected(player)) {
            player.sendMessage(ChatColor.GRAY + "You are not infected. The Antibiotics were not used.");
            return;
        }
        consumeOne(player);
        cure(player, "The Antibiotics cleared the infection. The poison is gone.");
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> restore(event.getPlayer()));
    }

    @EventHandler public void onRespawn(PlayerRespawnEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> restore(event.getPlayer()));
    }

    private void infect(Player player, InfectionRules.Profile profile) {
        player.getPersistentDataContainer().set(infectionKey, PersistentDataType.BYTE, (byte) 1);
        applyPoison(player);
        String source = profile.name().toLowerCase(Locale.ROOT);
        plugin.getLogger().fine("Player " + player.getUniqueId() + " infected by " + source + " zombie.");
        player.sendTitle(ChatColor.DARK_RED + "YOU ARE INFECTED",
                ChatColor.YELLOW + "Antibiotics or milk will clear the poison.", 5, 80, 15);
        player.sendMessage(ChatColor.DARK_RED + "[INFECTION] " + ChatColor.RED
                + "A zombie bite has infected you.");
        player.sendMessage(ChatColor.GOLD + "The poison will keep returning until treated. Use the "
                + ChatColor.GREEN + "Antibiotics" + ChatColor.GOLD + " item (right-click), or drink a "
                + ChatColor.WHITE + "Milk Bucket" + ChatColor.GOLD + " to clear it.");
    }

    private void cure(Player player, String message) {
        player.getPersistentDataContainer().remove(infectionKey);
        player.removePotionEffect(PotionEffectType.POISON);
        player.sendTitle(ChatColor.GREEN + "INFECTION CLEARED",
                ChatColor.WHITE + "The poison has been removed.", 5, 50, 10);
        player.sendMessage(ChatColor.GREEN + "[INFECTION] " + message);
    }

    private void restore(Player player) {
        if (!isInfected(player)) return;
        applyPoison(player);
        player.sendMessage(ChatColor.DARK_RED + "[INFECTION] " + ChatColor.RED
                + "You are still infected. Right-click Antibiotics or drink a Milk Bucket to clear it.");
    }

    private void refreshOnlinePlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!isInfected(player)) continue;
            PotionEffect current = player.getPotionEffect(PotionEffectType.POISON);
            if (current == null || current.getDuration() < Math.max(40, poisonDurationTicks() / 2))
                applyPoison(player);
        }
    }

    private void applyPoison(Player player) {
        int duration = poisonDurationTicks();
        int amplifier = Math.max(0, Math.min(4,
                plugin.getConfig().getInt("infection.poison.amplifier", 0)));
        player.addPotionEffect(new PotionEffect(PotionEffectType.POISON, duration,
                amplifier, false, true, true), true);
    }

    private void consumeOne(Player player) {
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held.getAmount() <= 1) player.getInventory().setItemInMainHand(new ItemStack(Material.AIR));
        else held.setAmount(held.getAmount() - 1);
    }

    /** Exact legacy LOSTLootz item: PUMPKIN_SEEDS named "Antibiotics". */
    private static boolean isAntibiotics(ItemStack item) {
        if (item == null || item.getType() != Material.PUMPKIN_SEEDS || !item.hasItemMeta()) return false;
        var meta = item.getItemMeta();
        if (meta == null || !meta.hasDisplayName()) return false;
        String name = ChatColor.stripColor(meta.getDisplayName());
        return name != null && name.trim().equalsIgnoreCase("Antibiotics");
    }

    private InfectionRules.Profile profile(Zombie zombie) {
        if (isCrawler(zombie)) return InfectionRules.Profile.CRAWLER;
        if (zombie.getPersistentDataContainer().has(hordeKey, PersistentDataType.STRING))
            return InfectionRules.Profile.HORDE;
        if (zombie instanceof Husk) return InfectionRules.Profile.HUSK;
        if (zombie instanceof Drowned) return InfectionRules.Profile.DROWNED;
        if (plugin.isManagedWalker(zombie)) return InfectionRules.Profile.MANAGED;
        return InfectionRules.Profile.ORDINARY;
    }

    private boolean isCrawler(Zombie zombie) {
        if (zombie.getPersistentDataContainer().has(crawlerKey, PersistentDataType.BYTE)) return true;
        for (String tag : zombie.getScoreboardTags()) {
            if (tag.equalsIgnoreCase("crawler") || tag.equalsIgnoreCase("deadstreets:crawler")
                    || tag.equalsIgnoreCase("deadstreets-crawler")) return true;
        }
        String customName = zombie.getCustomName();
        return customName != null && ChatColor.stripColor(customName).toLowerCase(Locale.ROOT).contains("crawler");
    }

    private int poisonDurationTicks() {
        return Math.max(100, Math.min(72000,
                plugin.getConfig().getInt("infection.poison.effect-duration-ticks", 300)));
    }

    private InfectionRules.Chances chances() {
        return new InfectionRules.Chances(
                chance("infection.chance.ordinary-percent", 1.0),
                chance("infection.chance.managed-percent", 1.5),
                chance("infection.chance.drowned-percent", 2.5),
                chance("infection.chance.husk-percent", 3.5),
                chance("infection.chance.horde-percent", 5.0),
                chance("infection.chance.crawler-percent", 10.0));
    }

    private double chance(String path, double fallback) {
        double value = plugin.getConfig().getDouble(path, fallback);
        if (!Double.isFinite(value) || value < 0.0 || value > 100.0) {
            if (invalidChanceWarnings.add(path))
                plugin.getLogger().warning("Invalid " + path + " value; using " + fallback + " percent.");
            return fallback;
        }
        return value;
    }
}
