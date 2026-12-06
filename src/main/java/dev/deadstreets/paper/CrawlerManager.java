package dev.deadstreets.paper;

import dev.deadstreets.core.CrawlerLimbLoss;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/** Native Zombie gameplay with an optional horizontal, animated BetterModel visual. */
final class CrawlerManager implements Listener {
    private final DeadStreetsPlugin plugin;
    private final NamespacedKey crawlerKey;
    private final NamespacedKey limbLossKey;
    private final Map<UUID, Long> attackCooldowns = new HashMap<>();
    private final Map<UUID, Long> damageCooldowns = new HashMap<>();
    private final Set<UUID> dying = new HashSet<>();
    private final Map<UUID, BukkitTask> deathFinalizers = new HashMap<>();

    CrawlerManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.crawlerKey = new NamespacedKey(plugin, "special_infected_crawler_v1");
        this.limbLossKey = new NamespacedKey(plugin, "crawler_limb_loss_v1");
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    /**
     * Give the Crawler's death clip time to play before removing its native carrier.
     * If BetterModel is unavailable or refuses the clip, vanilla death proceeds immediately.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrawlerLethalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie) || !isCrawler(zombie)) return;
        UUID id = zombie.getUniqueId();
        if (dying.contains(id)) {
            event.setCancelled(true);
            return;
        }
        if (event.getFinalDamage() + 1.0e-6 < zombie.getHealth()) return;
        var models = plugin.models();
        if (models == null || !models.playOneShot(zombie, "death")) return;

        // Preserve one health point under an invulnerability lock while the visual finishes.
        event.setCancelled(true);
        dying.add(id);
        zombie.setHealth(1.0);
        zombie.setAI(false);
        zombie.setInvulnerable(true);
        zombie.setVelocity(new Vector(0, 0, 0));
        BukkitTask finalizer = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            deathFinalizers.remove(id);
            if (!zombie.isValid() || zombie.isDead()) {
                dying.remove(id);
                return;
            }
            zombie.setInvulnerable(false);
            zombie.setHealth(0.0);
        }, 40L);
        deathFinalizers.put(id, finalizer);
    }

    /** Play a full-body impact recoil when the Crawler takes real damage. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCrawlerDamaged(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie) || !isCrawler(zombie)
                || dying.contains(zombie.getUniqueId()) || event.getFinalDamage() <= 0.0) return;
        var models = plugin.models();
        if (models == null) return;
        long now = System.currentTimeMillis();
        Long previous = damageCooldowns.get(zombie.getUniqueId());
        if (previous != null && now - previous < 600L) return;
        damageCooldowns.put(zombie.getUniqueId(), now);
        models.playOneShot(zombie, "damage");
    }

    /** Play the Crawler's lunge/strike one-shot after a real melee hit. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCrawlerMeleeHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Zombie zombie) || !isCrawler(zombie)
                || dying.contains(zombie.getUniqueId()) || event.getFinalDamage() <= 0.0) return;
        var models = plugin.models();
        if (models == null) return;
        long now = System.currentTimeMillis();
        Long previous = attackCooldowns.get(zombie.getUniqueId());
        if (previous != null && now - previous < 600L) return;
        attackCooldowns.put(zombie.getUniqueId(), now);
        models.playOneShot(zombie, "attack");
    }

    @EventHandler
    public void onCrawlerDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof Zombie zombie) {
            UUID id = zombie.getUniqueId();
            attackCooldowns.remove(id);
            damageCooldowns.remove(id);
            dying.remove(id);
            BukkitTask finalizer = deathFinalizers.remove(id);
            if (finalizer != null) finalizer.cancel();
        }
    }

    boolean enabled() { return plugin.getConfig().getBoolean("special-infected.crawler.enabled", true); }
    boolean isCrawler(Zombie zombie) {
        return zombie.getPersistentDataContainer().has(crawlerKey, PersistentDataType.BYTE);
    }
    void prepareTest(Zombie zombie) {
        zombie.getPersistentDataContainer().set(crawlerKey, PersistentDataType.BYTE, (byte) 1);
        ensureLimbLossMask(zombie);
    }

    /** Deterministic variant hook used by CI to exercise every possible limb combination. */
    void prepareTest(Zombie zombie, int mask) {
        zombie.getPersistentDataContainer().set(crawlerKey, PersistentDataType.BYTE, (byte) 1);
        int clean = plugin.getConfig().getBoolean("special-infected.crawler.limb-loss.enabled", true)
                ? CrawlerLimbLoss.sanitize(mask) : 0;
        zombie.getPersistentDataContainer().set(limbLossKey, PersistentDataType.BYTE, (byte) clean);
    }

    int limbLossMask(Zombie zombie) {
        if (!plugin.getConfig().getBoolean("special-infected.crawler.limb-loss.enabled", true)) return 0;
        Byte stored = zombie.getPersistentDataContainer().get(limbLossKey, PersistentDataType.BYTE);
        return stored == null ? ensureLimbLossMask(zombie) : CrawlerLimbLoss.sanitize(stored);
    }

    private int ensureLimbLossMask(Zombie zombie) {
        var pdc = zombie.getPersistentDataContainer();
        if (!plugin.getConfig().getBoolean("special-infected.crawler.limb-loss.enabled", true)) {
            pdc.set(limbLossKey, PersistentDataType.BYTE, (byte) 0);
            return 0;
        }
        Byte stored = pdc.get(limbLossKey, PersistentDataType.BYTE);
        if (stored != null) return CrawlerLimbLoss.sanitize(stored);
        int selected = chooseLimbLossMask();
        pdc.set(limbLossKey, PersistentDataType.BYTE, (byte) selected);
        return selected;
    }

    /** Weighted loss count: single-limb variants are most common; combinations become rarer. */
    private int chooseLimbLossMask() {
        var config = plugin.getConfig();
        double[] weights = {
                Math.max(0.0, config.getDouble("special-infected.crawler.limb-loss.weights.intact", 0.08)),
                Math.max(0.0, config.getDouble("special-infected.crawler.limb-loss.weights.one-limb", 0.52)),
                Math.max(0.0, config.getDouble("special-infected.crawler.limb-loss.weights.two-limbs", 0.28)),
                Math.max(0.0, config.getDouble("special-infected.crawler.limb-loss.weights.three-limbs", 0.10)),
                Math.max(0.0, config.getDouble("special-infected.crawler.limb-loss.weights.four-limbs", 0.02))
        };
        double total = java.util.Arrays.stream(weights).sum();
        if (!(total > 0.0) || !Double.isFinite(total)) return 0;
        double roll = ThreadLocalRandom.current().nextDouble(total);
        int missingCount = 0;
        for (int count = 0; count < weights.length; count++) {
            roll -= weights[count];
            if (roll < 0.0) { missingCount = count; break; }
        }
        int[] bits = {CrawlerLimbLoss.ARM_LEFT, CrawlerLimbLoss.ARM_RIGHT,
                CrawlerLimbLoss.LEG_LEFT, CrawlerLimbLoss.LEG_RIGHT};
        for (int i = bits.length - 1; i > 0; i--) {
            int swap = ThreadLocalRandom.current().nextInt(i + 1);
            int temp = bits[i]; bits[i] = bits[swap]; bits[swap] = temp;
        }
        int mask = 0;
        for (int i = 0; i < missingCount; i++) mask |= bits[i];
        return mask;
    }

    String limbVariantDescription(Zombie zombie) {
        return CrawlerLimbLoss.description(limbLossMask(zombie));
    }
    void assign(Zombie zombie) {
        if (!enabled() || isCrawler(zombie)) return;
        double chance = clamp(plugin.getConfig().getDouble("special-infected.crawler.spawn-chance", 0.02), 0, 1);
        if (ThreadLocalRandom.current().nextDouble() < chance) prepareTest(zombie);
        if (isCrawler(zombie)) apply(zombie);
    }
    void refresh(Zombie zombie) {
        if (!isCrawler(zombie)) return;
        applyAttributes(zombie);
        applyCrawlPose(zombie);
    }
    private void apply(Zombie zombie) {
        applyAttributes(zombie);
        applyCrawlPose(zombie);
    }
    private void applyCrawlPose(Zombie zombie) {
        // One shared rig, with per-entity limb visibility and bone-spur swaps.
        var models = plugin.models();
        if (models == null) return;
        if (models.attach(zombie, "deadstreets_crawler", "crawl"))
            models.configureCrawlerLimbs(zombie, limbLossMask(zombie));
    }
    private void applyAttributes(Zombie zombie) {
        // The custom model UVs and items-atlas alias target the adult zombie skin. Baby zombies use
        // a separate zombie_baby texture, so every Crawler is normalized to the adult source form.
        zombie.setAdult();
        // Keep native zombie dimensions; the horizontal profile belongs to the custom model.
        set(zombie, Attribute.SCALE, 1.0);
        set(zombie, Attribute.MAX_HEALTH, clamp(plugin.getConfig().getDouble("special-infected.crawler.max-health", 24.0), 10.0, 60.0));
        int missingMask = limbLossMask(zombie);
        double baseSpeed = clamp(plugin.getConfig().getDouble("special-infected.crawler.movement-speed", 0.20), 0.08, 0.35);
        double baseDamage = clamp(plugin.getConfig().getDouble("special-infected.crawler.attack-damage", 5.0), 2.0, 16.0);
        double legSpeedMultiplier = clamp(plugin.getConfig().getDouble(
                "special-infected.crawler.limb-loss.speed-per-missing-leg", 0.72), 0.1, 1.0);
        double armDamageMultiplier = clamp(plugin.getConfig().getDouble(
                "special-infected.crawler.limb-loss.attack-per-missing-arm", 0.65), 0.1, 1.0);
        set(zombie, Attribute.MOVEMENT_SPEED,
                CrawlerLimbLoss.movementSpeed(baseSpeed, missingMask, legSpeedMultiplier));
        set(zombie, Attribute.ATTACK_DAMAGE,
                CrawlerLimbLoss.attackDamage(baseDamage, missingMask, armDamageMultiplier));
        AttributeInstance maxHealth = zombie.getAttribute(Attribute.MAX_HEALTH);
        if (maxHealth != null && zombie.getHealth() > maxHealth.getValue()) zombie.setHealth(maxHealth.getValue());
        zombie.setPersistent(true);
        zombie.setRemoveWhenFarAway(false);
        zombie.setShouldBurnInDay(false);
    }
    private static void set(Zombie zombie, Attribute attribute, double value) {
        AttributeInstance instance = zombie.getAttribute(attribute);
        if (instance != null) instance.setBaseValue(value);
    }

    String spawnTest(Player player, boolean force) {
        if (!enabled()) return "Crawler is disabled in config.";
        if (!plugin.budget().reserve(force)) return plugin.budget().denialReason() + " No test Crawler was spawned.";
        Location origin = player.getLocation();
        Location destination = null;
        // Prefer a clear spot directly in front of the player so the test result cannot
        // silently appear behind them or on the far side of a nearby obstruction.
        var forward = origin.getDirection().setY(0);
        if (forward.lengthSquared() < 0.001) forward.setZ(1);
        forward.normalize().multiply(3.0);
        int frontX = (int) Math.floor(origin.getX() + forward.getX());
        int frontZ = (int) Math.floor(origin.getZ() + forward.getZ());
        int frontY = origin.getBlockY();
        if (origin.getWorld().isChunkLoaded(frontX >> 4, frontZ >> 4)) {
            for (int dy : new int[]{0, 1, -1, 2, -2}) {
                int y = frontY + dy;
                var feet = origin.getWorld().getBlockAt(frontX, y, frontZ);
                var head = origin.getWorld().getBlockAt(frontX, y + 1, frontZ);
                var floor = origin.getWorld().getBlockAt(frontX, y - 1, frontZ);
                if (feet.isPassable() && head.isPassable() && !feet.isLiquid() && !head.isLiquid()
                        && floor.getType().isSolid()) {
                    destination = new Location(origin.getWorld(), frontX + 0.5, y, frontZ + 0.5);
                    break;
                }
            }
        }
        for (int radius = 2; radius <= 4 && destination == null; radius++) {
            for (int dx = -radius; dx <= radius && destination == null; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = origin.getBlockX() + dx, z = origin.getBlockZ() + dz, y = origin.getBlockY();
                    if (!origin.getWorld().isChunkLoaded(x >> 4, z >> 4)) continue;
                    var feet = origin.getWorld().getBlockAt(x, y, z);
                    var head = origin.getWorld().getBlockAt(x, y + 1, z);
                    var floor = origin.getWorld().getBlockAt(x, y - 1, z);
                    if (feet.isPassable() && head.isPassable() && !feet.isLiquid() && !head.isLiquid() && floor.getType().isSolid()) {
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
                prepareTest(created);
                refresh(created);
                if (!force) plugin.budget().tag(created);
            });
            boolean trackerCreated = plugin.models().attach(zombie, "deadstreets_crawler", "crawl");
            Location actual = zombie.getLocation();
            return (force ? "DEV FORCE: spawned uncounted test Crawler " : "Spawned test Crawler ")
                    + zombie.getUniqueId() + " at " + actual.getWorld().getName() + " "
                    + actual.getBlockX() + " " + actual.getBlockY() + " " + actual.getBlockZ()
                    + ". Limb variant: " + limbVariantDescription(zombie) + "."
                    + " BetterModel tracker: " + (trackerCreated ? "created; viewer packets requested (client render not yet verified)" : "unavailable; vanilla zombie fallback remains visible")
                    + ". It was placed in front of you when a safe spot was available.";
        } catch (RuntimeException failure) {
            if (!force) plugin.budget().rollback();
            return "Test Crawler spawn failed: " + failure.getMessage();
        }
    }

    void shutdown() {
        for (BukkitTask task : deathFinalizers.values()) task.cancel();
        deathFinalizers.clear();
        for (UUID id : new HashSet<>(dying)) {
            var entity = Bukkit.getEntity(id);
            if (entity instanceof Zombie zombie && zombie.isValid()) {
                zombie.setInvulnerable(false);
                zombie.setAI(true);
            }
        }
        dying.clear();
    }

    /** Creates 1–4 low-profile crawlers from a Popper, using only nearby already-loaded safe positions. */
    int spawnFromPopper(Location center, int count) {
        int spawned = 0;
        for (int i = 0; i < count; i++) {
            Location destination = null;
            for (int attempt = 0; attempt < 24 && destination == null; attempt++) {
                int x = center.getBlockX() + ThreadLocalRandom.current().nextInt(-3, 4);
                int z = center.getBlockZ() + ThreadLocalRandom.current().nextInt(-3, 4);
                if (!center.getWorld().isChunkLoaded(x >> 4, z >> 4)) continue;
                for (int delta : new int[]{0, 1, -1, 2, -2}) {
                    int y = center.getBlockY() + delta;
                    if (y <= center.getWorld().getMinHeight() + 1 || y >= center.getWorld().getMaxHeight() - 2) continue;
                    var feet = center.getWorld().getBlockAt(x, y, z);
                    var head = center.getWorld().getBlockAt(x, y + 1, z);
                    var floor = center.getWorld().getBlockAt(x, y - 1, z);
                    if (feet.isPassable() && head.isPassable() && !feet.isLiquid() && !head.isLiquid()
                            && floor.getType().isSolid()) {
                        destination = new Location(center.getWorld(), x + 0.5, y, z + 0.5);
                        break;
                    }
                }
            }
            if (destination == null || !plugin.budget().reserve()) break;
            try {
                destination.getWorld().spawn(destination, Zombie.class, created -> plugin.markPopperCrawler(created));
                spawned++;
            } catch (RuntimeException failure) {
                plugin.budget().rollback();
                plugin.getLogger().warning("Popper crawler spawn failed: " + failure.getMessage());
            }
        }
        return spawned;
    }

    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
}
