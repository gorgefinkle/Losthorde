package dev.deadstreets.paper;

import dev.deadstreets.core.PopperRules;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.entity.CaveSpider;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Zombie;
import org.bukkit.persistence.PersistentDataType;

import java.util.concurrent.ThreadLocalRandom;

/** Marks managed walkers as Poppers and handles their death-only explosion/offspring. */
final class PoppersManager {
    private static final int MAX_SPIDERS = 4;
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey popperKey;
    private final NamespacedKey legacyBellyKey;
    private final PoppersModelBridge modelBridge;

    PoppersManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.popperKey = new NamespacedKey(plugin, "popper_v1");
        this.legacyBellyKey = new NamespacedKey(plugin, "popper_belly_v1");
        PoppersModelBridge bridge;
        try {
            bridge = new PoppersModelBridge(plugin);
        } catch (LinkageError | RuntimeException error) {
            // BetterModel is optional. Infection, loot, explosions and offspring must still work.
            plugin.getLogger().warning("BetterModel API unavailable; Poppers will use their vanilla fallback appearance: "
                    + error.getMessage());
            bridge = null;
        }
        this.modelBridge = bridge;
    }

    boolean isPopper(Zombie zombie) {
        Byte marked = zombie.getPersistentDataContainer().get(popperKey, PersistentDataType.BYTE);
        return marked != null && marked == (byte) 1;
    }

    /** Called once when a new Dead Streets walker is created. */
    void maybeMark(Zombie zombie) {
        if (!plugin.getConfig().getBoolean("poppers.enabled", true) || isPopper(zombie)) return;
        double chance = plugin.getConfig().getDouble("poppers.spawn-chance-percent", 2.0);
        if (!Double.isFinite(chance) || chance < 0.0 || chance > 100.0) {
            plugin.getLogger().warning("Invalid poppers.spawn-chance-percent; using 2.0 percent.");
            chance = 2.0;
        }
        if (!PopperRules.spawnSucceeds(chance, ThreadLocalRandom.current().nextDouble(100.0))) return;
        markPopper(zombie);
    }

    private void markPopper(Zombie zombie) {
        zombie.getPersistentDataContainer().set(popperKey, PersistentDataType.BYTE, (byte) 1);
        zombie.addScoreboardTag("deadstreets:popper");
        zombie.setCustomName(ChatColor.DARK_GREEN + "POPPER");
        zombie.setCustomNameVisible(true);
        configurePopper(zombie, true);
    }

    /** Marks a reanimated player as a Popper while keeping its player-skin model. */
    void markPlayerPopper(Zombie zombie) {
        markPopper(zombie);
    }

    /** Restores the Popper behavior of a persisted player-Popper after a chunk reload. */
    void restorePlayerPopper(Zombie zombie) {
        if (zombie == null || !isPopper(zombie)) return;
        zombie.addScoreboardTag("deadstreets:popper");
        configurePopper(zombie, false);
    }

    /** Reattaches models and restores attributes for persistent Poppers after chunk loads. */
    void onChunkLoad(Chunk chunk) {
        if (chunk == null || !chunk.isEntitiesLoaded()) return;
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof Zombie zombie) || !isPopper(zombie)) continue;
            zombie.addScoreboardTag("deadstreets:popper");
            zombie.setCustomName(ChatColor.DARK_GREEN + "POPPER");
            zombie.setCustomNameVisible(true);
            configurePopper(zombie, false);
        }
    }

    private void configurePopper(Zombie zombie, boolean fillHealth) {
        // R11's temporary slime-ball passenger is stripped during migration to the real model.
        removeLegacyBelly(zombie);
        setAttribute(zombie, Attribute.SCALE, 1.08);
        setAttribute(zombie, Attribute.MAX_HEALTH, 40.0);
        setAttribute(zombie, Attribute.MOVEMENT_SPEED, 0.155);
        setAttribute(zombie, Attribute.KNOCKBACK_RESISTANCE, 0.45);
        var maxHealth = zombie.getAttribute(Attribute.MAX_HEALTH);
        if (fillHealth && maxHealth != null) zombie.setHealth(maxHealth.getValue());
        zombie.setCanPickupItems(false);
        if (plugin.playerZombies() != null && plugin.playerZombies().isPlayerZombie(zombie)) {
            plugin.playerZombies().attach(zombie);
        } else if (modelBridge != null) {
            modelBridge.attach(zombie);
        }
    }

    private static void setAttribute(Zombie zombie, Attribute attribute, double value) {
        var instance = zombie.getAttribute(attribute);
        if (instance != null) instance.setBaseValue(value);
    }

    private void removeLegacyBelly(Zombie zombie) {
        for (Entity passenger : zombie.getPassengers()) {
            if (isLegacyBelly(passenger)) passenger.remove();
        }
        // Paper may already have ejected passengers by the time a chunk/death lifecycle event runs.
        for (Entity nearby : zombie.getWorld().getNearbyEntities(zombie.getLocation(), 2.5, 2.5, 2.5)) {
            if (nearby != zombie && isLegacyBelly(nearby)) nearby.remove();
        }
    }

    private boolean isLegacyBelly(Entity entity) {
        Byte marked = entity.getPersistentDataContainer().get(legacyBellyKey, PersistentDataType.BYTE);
        return marked != null && marked == (byte) 1;
    }

    /** Called only from EntityDeathEvent: the death animation, if available, then detonation. */
    void onDeath(Zombie zombie) {
        if (!isPopper(zombie)) return;
        Location origin = zombie.getLocation().clone();
        removeLegacyBelly(zombie);
        boolean playerPopper = plugin.playerZombies() != null
                && plugin.playerZombies().isPlayerZombie(zombie);
        if (playerPopper) plugin.playerZombies().detach(zombie);
        else if (modelBridge != null) modelBridge.detach(zombie);

        Runnable detonate = () -> detonateAndSpawn(origin);
        if (playerPopper && plugin.playerZombies().playPopperDeathAnimation(zombie, origin, detonate)) return;
        if (!playerPopper && modelBridge != null && modelBridge.playDeathAnimation(origin, detonate)) return;
        detonate.run();
    }

    private void detonateAndSpawn(Location origin) {
        float power = (float) plugin.getConfig().getDouble("poppers.explosion-power", 2.5);
        if (!Float.isFinite(power) || power < 0.0f || power > 8.0f) {
            plugin.getLogger().warning("Invalid poppers.explosion-power; using 2.5.");
            power = 2.5f;
        }
        if (power > 0.0f) {
            boolean breakBlocks = plugin.getConfig().getBoolean("poppers.break-blocks", false);
            // No fuse, no proximity trigger, and no fire. Terrain damage stays off by default.
            origin.getWorld().createExplosion(origin, power, false, breakBlocks, null);
        }

        // Exactly one crawler is attempted per Popper death.
        spawnCrawler(origin);

        int minimum = clampSpiderBound(plugin.getConfig().getInt("poppers.spider-count-min", 0));
        int maximum = clampSpiderBound(plugin.getConfig().getInt("poppers.spider-count-max", MAX_SPIDERS));
        if (minimum > maximum) {
            plugin.getLogger().warning("poppers.spider-count-min exceeds max; using 0-4 small spiders.");
            minimum = 0;
            maximum = MAX_SPIDERS;
        }
        int count = PopperRules.spiderCount(minimum, maximum,
                ThreadLocalRandom.current().nextInt(maximum - minimum + 1));
        spawnSmallSpiders(origin, count);
    }

    void shutdown() {
        if (modelBridge != null) modelBridge.shutdown();
    }

    private static int clampSpiderBound(int value) {
        return Math.max(0, Math.min(MAX_SPIDERS, value));
    }

    private void spawnCrawler(Location origin) {
        if (!plugin.budget().reserve()) {
            plugin.getLogger().warning("A Popper died at the managed-walker cap; its crawler offspring could not be admitted.");
            return;
        }
        boolean spawned = false;
        try {
            Location at = findSpawnLocation(origin, 0, 1, true);
            if (at == null) at = origin.clone().add(0.5, 0.0, 0.5);
            origin.getWorld().spawn(at, Zombie.class, crawler -> {
                // A crawler is a managed walker, but must not be rerolled into a Popper.
                plugin.markWalker(crawler, false);
                plugin.budget().tag(crawler);
                plugin.markCrawlerForLoot(crawler);
                crawler.addScoreboardTag("crawler");
                crawler.addScoreboardTag("deadstreets:crawler");
                crawler.setCustomName(ChatColor.DARK_GREEN + "Crawler");
                crawler.setCustomNameVisible(false);
            });
            spawned = true;
        } catch (RuntimeException error) {
            plugin.getLogger().warning("Could not spawn Popper crawler offspring: " + error.getMessage());
        } finally {
            if (!spawned) plugin.budget().rollback();
        }
    }

    private void spawnSmallSpiders(Location origin, int count) {
        for (int i = 0; i < count; i++) {
            Location at = findSpawnLocation(origin, i, count, false);
            if (at == null) at = origin.clone().add(0.5 + (i % 2) * 0.8, 0.0, 0.5 + (i / 2) * 0.8);
            try {
                // Cave Spiders are the small vanilla spider variant and follow normal despawn rules.
                origin.getWorld().spawn(at, CaveSpider.class);
            } catch (RuntimeException error) {
                plugin.getLogger().warning("Could not spawn a Popper small-spider offspring: " + error.getMessage());
            }
        }
    }

    /** Finds a nearby loaded, open floor position. It never loads or generates another chunk. */
    private Location findSpawnLocation(Location origin, int index, int total, boolean needsTwoBlocks) {
        var world = origin.getWorld();
        double baseAngle = total <= 1 ? 0.0 : (Math.PI * 2.0 * index / total);
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = baseAngle + attempt * 2.399963229728653;
            double radius = 1.0 + (attempt % 4) * 0.55;
            double x = origin.getX() + Math.cos(angle) * radius;
            double z = origin.getZ() + Math.sin(angle) * radius;
            int bx = (int) Math.floor(x);
            int by = origin.getBlockY();
            int bz = (int) Math.floor(z);
            if (!world.isChunkLoaded(bx >> 4, bz >> 4)) continue;
            Block feet = world.getBlockAt(bx, by, bz);
            Block floor = world.getBlockAt(bx, by - 1, bz);
            Block head = world.getBlockAt(bx, by + 1, bz);
            if (!feet.isPassable() || feet.isLiquid() || !floor.getType().isSolid()) continue;
            if (needsTwoBlocks && (!head.isPassable() || head.isLiquid())) continue;
            return new Location(world, bx + 0.5, by, bz + 0.5, origin.getYaw(), 0.0f);
        }
        return null;
    }
}
