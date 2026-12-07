package dev.deadstreets.paper;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/** Crawler-only death loot. Rewards use vanilla items and the legacy Antibiotics item format. */
final class CrawlerLootManager implements Listener {
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey crawlerKey;

    CrawlerLootManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.crawlerKey = new NamespacedKey(plugin, "crawler_loot_v1");
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    void stop() {
        HandlerList.unregisterAll(this);
    }

    @EventHandler
    public void onCrawlerDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie) || !isCrawler(zombie)) return;
        if (!plugin.getConfig().getBoolean("crawler-loot.enabled", true)) return;

        // Each category is rolled independently once per crawler death.
        ThreadLocalRandom random = ThreadLocalRandom.current();
        if (roll("crawler-loot.common-chance-percent", 55.0, random)) {
            event.getDrops().add(commonFind(random));
        }
        if (roll("crawler-loot.medical-chance-percent", 6.0, random)) {
            event.getDrops().add(antibiotics());
        }
        if (roll("crawler-loot.rare-chance-percent", 1.0, random)) {
            event.getDrops().add(rareFind(random));
        }
    }

    private boolean isCrawler(Zombie zombie) {
        Byte marked = zombie.getPersistentDataContainer().get(crawlerKey, PersistentDataType.BYTE);
        if (marked != null && marked == (byte) 1) return true;
        for (String tag : zombie.getScoreboardTags()) {
            if (tag.equalsIgnoreCase("crawler") || tag.equalsIgnoreCase("deadstreets:crawler")
                    || tag.equalsIgnoreCase("deadstreets-crawler")) return true;
        }
        String name = zombie.getCustomName();
        return name != null && ChatColor.stripColor(name).toLowerCase(Locale.ROOT).contains("crawler");
    }

    private boolean roll(String path, double fallback, ThreadLocalRandom random) {
        double chance = plugin.getConfig().getDouble(path, fallback);
        if (!Double.isFinite(chance) || chance < 0.0 || chance > 100.0) {
            chance = fallback;
            plugin.getLogger().warning("Invalid " + path + "; using " + fallback + " percent.");
        }
        return random.nextDouble(100.0) < chance;
    }

    private ItemStack commonFind(ThreadLocalRandom random) {
        Material[] pool = {
                Material.ROTTEN_FLESH, Material.BONE, Material.STRING, Material.LEATHER,
                Material.IRON_NUGGET, Material.ARROW, Material.PAPER, Material.GLASS_BOTTLE
        };
        Material material = pool[random.nextInt(pool.length)];
        int amount = material == Material.ROTTEN_FLESH || material == Material.BONE
                || material == Material.STRING ? random.nextInt(1, 3) : 1;
        return new ItemStack(material, amount);
    }

    /** Uses the item signature InfectionManager already recognizes; no LOSTLootz API is called. */
    private ItemStack antibiotics() {
        ItemStack item = new ItemStack(Material.PUMPKIN_SEEDS);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(ChatColor.GOLD + "Antibiotics");
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack rareFind(ThreadLocalRandom random) {
        Material[] pool = {
                Material.DIAMOND, Material.EMERALD, Material.GOLDEN_APPLE,
                Material.NAME_TAG, Material.SADDLE, Material.ENDER_PEARL
        };
        return new ItemStack(pool[random.nextInt(pool.length)]);
    }
}
