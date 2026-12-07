package dev.deadstreets.paper;

import dev.deadstreets.core.PopperRules;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.entity.CaveSpider;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.concurrent.ThreadLocalRandom;

/** Marks managed walkers as Poppers and handles their death-only explosion/offspring. */
final class PoppersManager {
    private static final int MAX_SPIDERS = 4;
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey popperKey;
    private final NamespacedKey bellyKey;

    PoppersManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.popperKey = new NamespacedKey(plugin, "popper_v1");
        this.bellyKey = new NamespacedKey(plugin, "popper_belly_v1");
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
        setAttribute(zombie, Attribute.SCALE, 1.28);
        setAttribute(zombie, Attribute.MAX_HEALTH, 40.0);
        setAttribute(zombie, Attribute.MOVEMENT_SPEED, 0.155);
        setAttribute(zombie, Attribute.KNOCKBACK_RESISTANCE, 0.45);
        var maxHealth = zombie.getAttribute(Attribute.MAX_HEALTH);
        if (maxHealth != null) zombie.setHealth(Math.min(maxHealth.getValue(), 40.0));
        zombie.setCanPickupItems(false);
        addBloatedBelly(zombie);
    }

    private static void setAttribute(Zombie zombie, Attribute attribute, double value) {
        var instance = zombie.getAttribute(attribute);
        if (instance != null) instance.setBaseValue(value);
    }

    /**
     * A scaled slime-ball ItemDisplay rides low on the zombie's torso, giving the vanilla
     * zombie a swollen, wet-looking belly without requiring a resource pack or new mob AI.
     */
    private void addBloatedBelly(Zombie zombie) {
        ItemDisplay belly = zombie.getWorld().spawn(zombie.getLocation(), ItemDisplay.class, display -> {
            display.getPersistentDataContainer().set(bellyKey, PersistentDataType.BYTE, (byte) 1);
            display.setItemStack(new ItemStack(Material.SLIME_BALL));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setTransformation(new Transformation(
                    new Vector3f(0.0f, -0.85f, 0.0f),
                    new Quaternionf(),
                    new Vector3f(2.15f, 2.0f, 1.8f),
                    new Quaternionf()));
            display.setPersistent(true);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setViewRange(1.0f);
        });
        if (!zombie.addPassenger(belly)) belly.remove();
    }

    /** This is called only from the zombie's death event: there is no fuse or proximity trigger. */
    void onDeath(Zombie zombie) {
        if (!isPopper(zombie)) return;
        removeBelly(zombie);

        Location origin = zombie.getLocation().clone();
        float power = (float) plugin.getConfig().getDouble("poppers.explosion-power", 2.5);
        if (!Float.isFinite(power) || power < 0.0f || power > 8.0f) {
            plugin.getLogger().warning("Invalid poppers.explosion-power; using 2.5.");
            power = 2.5f;
        }
        if (power > 0.0f) {
            boolean breakBlocks = plugin.getConfig().getBoolean("poppers.break-blocks", false);
            // No fire. Terrain damage is off by default so Poppers do not wreck builds.
            origin.getWorld().createExplosion(origin, power, false, breakBlocks, null);
        }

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

    private static int clampSpiderBound(int value) {
        return Math.max(0, Math.min(MAX_SPIDERS, value));
    }

    private void removeBelly(Zombie zombie) {
        for (Entity passenger : zombie.getPassengers()) {
            Byte marked = passenger.getPersistentDataContainer().get(bellyKey, PersistentDataType.BYTE);
            if (marked != null && marked == (byte) 1) passenger.remove();
        }
        // Passengers can be ejected by the server as the vehicle enters its death pipeline.
        for (Entity nearby : zombie.getWorld().getNearbyEntities(zombie.getLocation(), 2.5, 2.5, 2.5)) {
            Byte marked = nearby.getPersistentDataContainer().get(bellyKey, PersistentDataType.BYTE);
            if (marked != null && marked == (byte) 1) nearby.remove();
        }
        zombie.eject();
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
                // Let the small spiders follow normal vanilla despawn rules instead of
                // allowing Poppers to create an unbounded permanent spider population.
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
