package dev.deadstreets.paper;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleSupplier;
import java.util.function.IntBinaryOperator;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Dependency-free Hulk: a real vanilla Zombie scaled to approximately three blocks tall.
 * Native rendering, collision, AI and combat all use the same scaled entity.
 */
final class HulkManager {
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey hulkKey;
    private final NamespacedKey rustedKeyItemKey;
    private static final double THREE_BLOCK_SCALE = 1.53846; // 1.95-block zombie -> ~3.0 blocks
    private long assigned;

    HulkManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.hulkKey = new NamespacedKey(plugin, "special_infected_hulk_v1");
        this.rustedKeyItemKey = new NamespacedKey(plugin, "rusted_key_v1");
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
     * The Hulk's approved vanilla loot, plus the one explicitly approved custom item:
     * a uniquely tagged Rusted Key. Each optional drop is an independent roll.
     */
    List<ItemStack> createLoot() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return createLoot(random::nextDouble, (min, max) ->
                min == max ? min : random.nextInt(min, max + 1));
    }

    /** Injectable rolls keep the entire loot table testable without statistical flakiness. */
    List<ItemStack> createLoot(DoubleSupplier chanceRoll, IntBinaryOperator amountRoll) {
        var config = plugin.getConfig();
        List<ItemStack> drops = new ArrayList<>();

        int fleshMin = configuredAmount(config.getInt("special-infected.hulk.drops.rotten-flesh.min", 8), 8, 0, 64);
        int fleshMax = configuredAmount(config.getInt("special-infected.hulk.drops.rotten-flesh.max", 19), 19, fleshMin, 64);
        drops.add(new ItemStack(Material.ROTTEN_FLESH, roll(fleshMin, fleshMax, amountRoll)));

        int boneMin = configuredAmount(config.getInt("special-infected.hulk.drops.bones.min", 1), 1, 1, 2);
        int boneMax = configuredAmount(config.getInt("special-infected.hulk.drops.bones.max", 2), 2, boneMin, 2);
        drops.add(new ItemStack(Material.BONE, roll(boneMin, boneMax, amountRoll)));

        addMaterialRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.leather", Material.LEATHER, 0.20, 1, 6);
        addMaterialRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.slimeballs", Material.SLIME_BALL, 0.15, 1, 2);

        // Splash Instant Health I: 20%, 1-2 separate potions.
        addPotionRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.potions.splash-healing-i",
                Material.SPLASH_POTION, PotionType.HEALING, 0.20, 1, 2);
        // Splash Instant Health II: 10%, one potion.
        addPotionRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.potions.splash-healing-ii",
                Material.SPLASH_POTION, PotionType.STRONG_HEALING, 0.10, 1, 1);
        // Drinkable Strength I (3:00): 20%, 1-2 separate potions.
        addPotionRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.potions.strength-i",
                Material.POTION, PotionType.STRENGTH, 0.20, 1, 2);
        // Drinkable Strength I (8:00): 10%, one potion.
        addPotionRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.potions.strength-i-long",
                Material.POTION, PotionType.LONG_STRENGTH, 0.10, 1, 1);
        // Drinkable Strength II (1:30): 5%, one potion.
        addPotionRoll(drops, chanceRoll, amountRoll,
                "special-infected.hulk.drops.potions.strength-ii",
                Material.POTION, PotionType.STRONG_STRENGTH, 0.05, 1, 1);

        double keyChance = clamp(config.getDouble("special-infected.hulk.drops.rusted-key.chance", 0.005), 0.0, 1.0);
        if (chanceRoll.getAsDouble() < keyChance) drops.add(createRustedKey());

        // The Evil Eye is an exceptionally rare utility drop. Its working default is
        // intentionally configurable until the final drop rate is approved.
        double pendantChance = clamp(config.getDouble(
                "special-infected.hulk.drops.evil-eye-pendant.chance", 0.005), 0.0, 1.0);
        if (chanceRoll.getAsDouble() < pendantChance) drops.add(plugin.evilEye().createPendant());
        return drops;
    }

    private void addMaterialRoll(List<ItemStack> drops, DoubleSupplier chanceRoll,
                                 IntBinaryOperator amountRoll, String path, Material material,
                                 double defaultChance, int defaultMin, int defaultMax) {
        var config = plugin.getConfig();
        double chance = clamp(config.getDouble(path + ".chance", defaultChance), 0.0, 1.0);
        if (chanceRoll.getAsDouble() >= chance) return;

        int min = configuredAmount(config.getInt(path + ".min", defaultMin), defaultMin, 1, 64);
        int max = configuredAmount(config.getInt(path + ".max", defaultMax), defaultMax, min, 64);
        drops.add(new ItemStack(material, roll(min, max, amountRoll)));
    }

    private void addPotionRoll(List<ItemStack> drops, DoubleSupplier chanceRoll,
                               IntBinaryOperator amountRoll, String path, Material container,
                               PotionType potionType, double defaultChance, int defaultMin, int defaultMax) {
        var config = plugin.getConfig();
        double chance = clamp(config.getDouble(path + ".chance", defaultChance), 0.0, 1.0);
        if (chanceRoll.getAsDouble() >= chance) return;

        int min = configuredAmount(config.getInt(path + ".min", defaultMin), defaultMin, 1, 16);
        int max = configuredAmount(config.getInt(path + ".max", defaultMax), defaultMax, min, 16);
        int amount = roll(min, max, amountRoll);

        // Potions are non-stackable. Emit separate one-item drops rather than illegal stacks.
        for (int i = 0; i < amount; i++) drops.add(createPotion(container, potionType));
    }

    private ItemStack createPotion(Material container, PotionType potionType) {
        ItemStack item = new ItemStack(container, 1);
        if (!(item.getItemMeta() instanceof PotionMeta meta)) {
            throw new IllegalStateException("Paper did not provide PotionMeta for " + container);
        }
        meta.setBasePotionType(potionType);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createRustedKey() {
        ItemStack item = new ItemStack(Material.TRIPWIRE_HOOK, 1);
        var meta = item.getItemMeta();
        meta.displayName(Component.text("Rusted Key", NamedTextColor.GRAY));
        meta.getPersistentDataContainer().set(rustedKeyItemKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    boolean isRustedKey(ItemStack item) {
        if (item == null || item.getType() != Material.TRIPWIRE_HOOK || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(rustedKeyItemKey, PersistentDataType.BYTE);
    }

    int experienceDrop() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return experienceDrop((min, max) -> min == max ? min : random.nextInt(min, max + 1));
    }

    int experienceDrop(IntBinaryOperator amountRoll) {
        var config = plugin.getConfig();
        int min = configuredAmount(config.getInt("special-infected.hulk.drops.experience.min", 20), 20, 0, 1000);
        int max = configuredAmount(config.getInt("special-infected.hulk.drops.experience.max", 30), 30, min, 1000);
        return roll(min, max, amountRoll);
    }

    void applyDrops(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie) || !isHulk(zombie)) return;
        // Replace vanilla zombie loot while retaining unrelated items added by other plugins.
        event.getDrops().removeIf(item -> item.getType() == Material.ROTTEN_FLESH
                || item.getType() == Material.BONE
                || item.getType() == Material.IRON_INGOT
                || item.getType() == Material.CARROT
                || item.getType() == Material.POTATO);
        event.getDrops().addAll(createLoot());
        event.setDroppedExp(experienceDrop());
    }

    private static int roll(int min, int max, IntBinaryOperator amountRoll) {
        return min == max ? min : Math.max(min, Math.min(max, amountRoll.applyAsInt(min, max)));
    }

    private static int configuredAmount(int value, int fallback, int min, int max) {
        int selected = value < min || value > max ? fallback : value;
        return Math.max(min, Math.min(max, selected));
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
