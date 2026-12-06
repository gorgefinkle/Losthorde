package dev.deadstreets.paper;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Dependency-free Hulk: a real vanilla Zombie scaled to approximately three blocks tall.
 * Native rendering, collision, AI and combat all use the same scaled entity.
 */
final class HulkManager {
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey hulkKey;
    private static final double THREE_BLOCK_SCALE = 1.53846; // 1.95-block zombie -> ~3.0 blocks
    private long assigned;

    HulkManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.hulkKey = new NamespacedKey(plugin, "special_infected_hulk_v1");
    }

    boolean enabled() { return plugin.getConfig().getBoolean("special-infected.hulk.enabled", true); }

    void assign(Zombie zombie) {
        if (!enabled() || isHulk(zombie)) return;
        double chance = clamp(plugin.getConfig().getDouble("special-infected.hulk.spawn-chance", 0.02), 0, 1);
        if (ThreadLocalRandom.current().nextDouble() < chance) apply(zombie);
    }

    boolean isHulk(Zombie zombie) {
        return zombie.getPersistentDataContainer().has(hulkKey, PersistentDataType.BYTE);
    }

    void refresh(Zombie zombie) {
        if (isHulk(zombie)) applyAttributes(zombie);
    }

    void prepareTest(Zombie zombie) {
        zombie.getPersistentDataContainer().set(hulkKey, PersistentDataType.BYTE, (byte) 1);
        applyAttributes(zombie);
    }

    private void apply(Zombie zombie) {
        zombie.getPersistentDataContainer().set(hulkKey, PersistentDataType.BYTE, (byte) 1);
        assigned++;
        applyAttributes(zombie);
    }

    private void applyAttributes(Zombie zombie) {
        // Hulks are never baby zombies. Java 26.2 baby zombie hitboxes are only 0.98 blocks tall,
        // which would defeat the three-block scale target even though the SCALE attribute is correct.
        zombie.setAdult();
        double scale = clamp(plugin.getConfig().getDouble("special-infected.hulk.scale", THREE_BLOCK_SCALE), 1.0, THREE_BLOCK_SCALE);
        set(zombie, Attribute.SCALE, scale);
        refreshNativeDimensions(zombie);
        set(zombie, Attribute.MAX_HEALTH, clamp(plugin.getConfig().getDouble("special-infected.hulk.max-health", 50.0), 20.0, 200.0));
        set(zombie, Attribute.MOVEMENT_SPEED, clamp(plugin.getConfig().getDouble("special-infected.hulk.movement-speed", 0.16), 0.05, 0.30));
        set(zombie, Attribute.ATTACK_DAMAGE, clamp(plugin.getConfig().getDouble("special-infected.hulk.attack-damage", 16.0), 4.0, 40.0));
        set(zombie, Attribute.ATTACK_KNOCKBACK, clamp(plugin.getConfig().getDouble("special-infected.hulk.attack-knockback", 1.6), 0.0, 5.0));
        set(zombie, Attribute.KNOCKBACK_RESISTANCE, clamp(plugin.getConfig().getDouble("special-infected.hulk.knockback-resistance", 0.70), 0.0, 1.0));
        AttributeInstance health = zombie.getAttribute(Attribute.MAX_HEALTH);
        double maximum = health == null ? 50.0 : health.getValue();
        if (zombie.getHealth() > maximum) zombie.setHealth(maximum);
        // Hulks fight bare-handed. Clear all six vanilla equipment slots, disable pickup,
        // and set every drop chance to zero so a Hulk can neither acquire nor drop gear.
        enforceNoEquipment(zombie);
        zombie.setPersistent(true);
        zombie.setRemoveWhenFarAway(false);
        zombie.setShouldBurnInDay(false);
        plugin.models().attach(zombie, "deadstreets_hulk", null);
    }

    /** Reapply the no-gear rule after any Paper-detected equipment mutation. */
    void enforceNoEquipment(Zombie zombie) {
        if (!isHulk(zombie)) return;
        zombie.setCanPickupItems(false);
        var equipment = zombie.getEquipment();
        if (equipment == null) return;
        equipment.setHelmet(null);
        equipment.setChestplate(null);
        equipment.setLeggings(null);
        equipment.setBoots(null);
        equipment.setItemInMainHand(null);
        equipment.setItemInOffHand(null);
        equipment.setHelmetDropChance(0.0f);
        equipment.setChestplateDropChance(0.0f);
        equipment.setLeggingsDropChance(0.0f);
        equipment.setBootsDropChance(0.0f);
        equipment.setItemInMainHandDropChance(0.0f);
        equipment.setItemInOffHandDropChance(0.0f);
    }

    /**
     * The Hulk's death payout: a substantial amount of infected tissue, a small
     * quantity of bone, and one weighted practical salvage item.
     */
    List<ItemStack> createLoot() {
        var config = plugin.getConfig();
        List<ItemStack> drops = new ArrayList<>();

        int fleshMin = boundedInt(config.getInt("special-infected.hulk.drops.rotten-flesh.min", 8), 0, 64);
        int fleshMax = boundedInt(config.getInt("special-infected.hulk.drops.rotten-flesh.max", 19), fleshMin, 64);
        int flesh = roll(fleshMin, fleshMax);
        if (flesh > 0) drops.add(new ItemStack(Material.ROTTEN_FLESH, flesh));

        int boneMin = boundedInt(config.getInt("special-infected.hulk.drops.bones.min", 1), 0, 2);
        int boneMax = boundedInt(config.getInt("special-infected.hulk.drops.bones.max", 2), boneMin, 2);
        int bones = roll(boneMin, boneMax);
        if (bones > 0) drops.add(new ItemStack(Material.BONE, bones));

        // Independent salvage odds: a Hulk can drop multiple practical materials.
        for (Map<?, ?> entry : salvageEntries()) {
            Object rawChance = entry.get("chance");
            double chance = rawChance instanceof Number n ? Math.max(0.0, Math.min(1.0, n.doubleValue())) : 0.0;
            if (ThreadLocalRandom.current().nextDouble() >= chance) continue;

            Object rawItem = entry.get("item");
            Material material = rawItem == null ? null : Material.matchMaterial(rawItem.toString());
            if (material == null || material.isAir()) continue;
            Object rawMin = entry.get("min"), rawMax = entry.get("max");
            int min = rawMin instanceof Number n ? boundedInt(n.intValue(), 1, 64) : 1;
            int max = rawMax instanceof Number n ? boundedInt(n.intValue(), min, 64) : min;
            drops.add(new ItemStack(material, roll(min, max)));
        }
        return drops;
    }

    /** New loot defaults are also applied on upgraded servers whose old config lacks this section. */
    List<Map<?, ?>> salvageEntries() {
        List<Map<?, ?>> configured = plugin.getConfig().getMapList("special-infected.hulk.drops.salvage");
        if (!configured.isEmpty()) return configured;
        return List.of(
                Map.of("item", "COAL", "chance", 0.35, "min", 2, "max", 5),
                Map.of("item", "COPPER_INGOT", "chance", 0.25, "min", 1, "max", 3),
                Map.of("item", "LEATHER", "chance", 0.20, "min", 2, "max", 4),
                Map.of("item", "STRING", "chance", 0.20, "min", 2, "max", 5),
                Map.of("item", "IRON_INGOT", "chance", 0.15, "min", 1, "max", 2),
                Map.of("item", "GUNPOWDER", "chance", 0.10, "min", 1, "max", 2),
                Map.of("item", "REDSTONE", "chance", 0.08, "min", 1, "max", 3),
                Map.of("item", "GOLD_NUGGET", "chance", 0.04, "min", 1, "max", 2),
                Map.of("item", "FLINT", "chance", 0.10, "min", 1, "max", 2)
        );
    }

    void applyDrops(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie) || !isHulk(zombie)) return;
        // Replace only the vanilla zombie loot entries; unrelated drops from other plugins remain.
        event.getDrops().removeIf(item -> item.getType() == Material.ROTTEN_FLESH
                || item.getType() == Material.BONE
                || item.getType() == Material.IRON_INGOT
                || item.getType() == Material.CARROT
                || item.getType() == Material.POTATO);
        event.getDrops().addAll(createLoot());
    }

    private static int roll(int min, int max) {
        return min == max ? min : ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    private static int boundedInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    boolean hasEquipment(Zombie zombie) {
        var equipment = zombie.getEquipment();
        if (equipment == null) return false;
        return hasItem(equipment.getHelmet()) || hasItem(equipment.getChestplate())
                || hasItem(equipment.getLeggings()) || hasItem(equipment.getBoots())
                || hasItem(equipment.getItemInMainHand()) || hasItem(equipment.getItemInOffHand());
    }

    private static boolean hasItem(org.bukkit.inventory.ItemStack item) {
        return item != null && !item.getType().isAir() && item.getAmount() > 0;
    }

    /**
     * Paper's attribute setter updates the scale attribute, but on the target 26.2
     * runtime the Bukkit bounding box remained cached at vanilla dimensions. Ask the
     * native entity to rebuild its dimensions after changing SCALE. Reflection keeps
     * this plugin compile-time dependency-free while still using the server's own
     * Entity.refreshDimensions implementation and synced scale attribute.
     */
    private static void refreshNativeDimensions(Zombie zombie) {
        try {
            Object handle = zombie.getClass().getMethod("getHandle").invoke(zombie);
            java.lang.reflect.Method refresh = handle.getClass().getMethod("refreshDimensions");
            refresh.invoke(handle);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Paper 26.2 could not refresh native Hulk dimensions", failure);
        }
    }

    private static void set(Zombie zombie, Attribute attribute, double value) {
        AttributeInstance instance = zombie.getAttribute(attribute);
        if (instance != null) instance.setBaseValue(value);
    }

    String spawnTest(Player player, boolean force) {
        if (!enabled()) return "Hulk is disabled in config.";
        if (!plugin.budget().reserve(force)) return plugin.budget().denialReason() + " No test Hulk was spawned.";
        Location origin = player.getLocation();
        Location destination = null;
        for (int radius = 2; radius <= 4 && destination == null; radius++) {
            for (int dx = -radius; dx <= radius && destination == null; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = origin.getBlockX() + dx, z = origin.getBlockZ() + dz, y = origin.getBlockY();
                    if (!origin.getWorld().isChunkLoaded(x >> 4, z >> 4)) continue;
                    var feet = origin.getWorld().getBlockAt(x, y, z);
                    var head = origin.getWorld().getBlockAt(x, y + 1, z);
                    var upper = origin.getWorld().getBlockAt(x, y + 2, z);
                    var floor = origin.getWorld().getBlockAt(x, y - 1, z);
                    if (feet.isPassable() && head.isPassable() && upper.isPassable()
                            && !feet.isLiquid() && !head.isLiquid() && !upper.isLiquid()
                            && floor.getType().isSolid()) {
                        destination = new Location(origin.getWorld(), x + 0.5, y, z + 0.5);
                        break;
                    }
                }
            }
        }
        if (destination == null) {
            if (!force) plugin.budget().rollback();
            return "No safe spawn position found in already-loaded nearby chunks.";
        }
        try {
            Location at = destination;
            Zombie zombie = at.getWorld().spawn(at, Zombie.class, created -> {
                plugin.markTestWalker(created);
                if (!isHulk(created)) prepareTest(created);
                if (!force) plugin.budget().tag(created);
            });
            return (force ? "DEV FORCE: spawned uncounted test Hulk " : "Spawned test Hulk ") + zombie.getUniqueId() + " at native three-block scale (" + String.format(java.util.Locale.ROOT, "%.3f", zombie.getBoundingBox().getHeight()) + " blocks tall); BetterModel visual: " + (plugin.models().attach(zombie, "deadstreets_hulk", null) ? "attached" : "not loaded; vanilla fallback active") + ".";
        } catch (RuntimeException failure) {
            if (!force) plugin.budget().rollback();
            return "Test Hulk spawn failed: " + failure.getMessage();
        }
    }

    long assignedCount() { return assigned; }
    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
}
