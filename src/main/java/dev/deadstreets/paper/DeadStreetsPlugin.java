package dev.deadstreets.paper;

import dev.deadstreets.core.DangerRating;
import dev.deadstreets.core.Temperament;
import dev.deadstreets.core.ObservationGuard;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.block.Action;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Enemy;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.Chunk;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/** Dead Streets: Paper zombie gameplay, persistent populations, opt-in experimental hordes. */
public final class DeadStreetsPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private NamespacedKey walkerTag;
    private NamespacedKey scragglerTag;
    private NamespacedKey hordeMemberTag;
    private ScragglerManager scragglers;
    private SpawnerManager spawners;
    private PopulationManager population;
    private HordeManager hordes;
    private final java.util.Map<java.util.UUID, Long> hulkAttackCooldowns = new java.util.HashMap<>();
    private BloodMoonManager bloodMoon;
    private WalkerBudget walkerBudget;
    private HulkManager hulks;
    private EvilEyeManager evilEye;
    private CrawlerManager crawlers;
    private RunnerManager runners;
    private PopperManager poppers;
    private ZombieIdentityManager identities;
    private BetterModelBridge models;
    private final ObservationGuard observation = new ObservationGuard();
    private final Map<UUID,Integer> observerTickByWorld = new HashMap<>();
    ObservationGuard observation() { return observation; }
    WalkerBudget budget() { return walkerBudget; }
    CrawlerManager crawlers() { return crawlers; }
    BetterModelBridge models() { return models; }
    EvilEyeManager evilEye() { return evilEye; }
    BloodMoonManager bloodMoon() { return bloodMoon; }
    boolean isManagedWalker(Zombie z) {return z.getPersistentDataContainer().has(walkerTag, PersistentDataType.BYTE);}
    boolean isCrawler(Zombie z) { return crawlers != null && crawlers.isCrawler(z); }
    void recordObservers(World w,long now) {
        int tick = Bukkit.getCurrentTick();
        if(observerTickByWorld.getOrDefault(w.getUID(),-1)==tick)return;
        observerTickByWorld.put(w.getUID(),tick);
        for(Player p:w.getPlayers()) {
            var v=p.getVelocity();
            observation.observe(p.getUniqueId(),w.getUID(),p.getLocation().getX(),p.getLocation().getZ(),
                    v.getX(),v.getZ(),w.getViewDistance(),now);
        }
    }
    boolean isUnobserved(Chunk chunk) {
        if(!chunk.getPlayersSeeingChunk().isEmpty())return false;
        long now=System.currentTimeMillis();recordObservers(chunk.getWorld(),now);
        return !observation.protectedChunk(chunk.getWorld().getUID(),chunk.getX(),chunk.getZ(),now);
    }
    void observeTeleport(Player p,org.bukkit.Location dest) {
        if(dest!=null && dest.getWorld()!=null)observation.observeTeleport(p.getUniqueId(),dest.getWorld().getUID(),
            dest.getX(),dest.getZ(),dest.getWorld().getViewDistance(),System.currentTimeMillis());
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        walkerTag = new NamespacedKey(this, "dead_streets_walker");
        scragglerTag = new NamespacedKey(this, "scraggler_v1");
        hordeMemberTag = new NamespacedKey(this, "horde_id");
        walkerBudget = new WalkerBudget(this);
        evilEye = new EvilEyeManager(this);
        hulks = new HulkManager(this);
        crawlers = new CrawlerManager(this);
        runners = new RunnerManager(this);
        poppers = new PopperManager(this);
        identities = new ZombieIdentityManager(this);
        identities.start();
        models = new BetterModelBridge(this);
        walkerBudget.load();
        spawners = new SpawnerManager(this);
        population = new PopulationManager(this);
        hordes = new HordeManager(this);
        bloodMoon = new BloodMoonManager(this, hordes);
        scragglers = new ScragglerManager(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("deadstreets"), "deadstreets command").setExecutor(this);
        spawners.start();
        refreshLoadedZombies();
        models.installAssetsAndReload();
        if (Boolean.getBoolean("deadstreets.native-smoke")) Bukkit.getScheduler().runTaskLater(this, this::runNativeInfectedSmokeTest, 2L);
        population.start();
        hordes.start();
        bloodMoon.start();
        scragglers.start();
        getLogger().info("Dead Streets R41: BetterModel custom infected geometry is enabled; Crawlers and Hulks use the bundled vanilla adult-zombie base skin.");
    }
    @Override public void onDisable() {
        if (spawners != null) spawners.stop();
        if (population != null) population.stop();
        if (bloodMoon != null) bloodMoon.stop();
        if (hordes != null) hordes.stop();
        if (scragglers != null) scragglers.stop();
        if (walkerBudget != null) walkerBudget.stop();
        if (identities != null) identities.stop();
        if (crawlers != null) crawlers.shutdown();
        if (models != null) models.detachAll();
    }
    void runHulkActionSmokeTest() {
        if (Bukkit.getWorlds().isEmpty() || hulks == null || models == null) {
            throw new IllegalStateException("Cannot smoke-test Hulk animations without a loaded world and managers");
        }
        var world = Bukkit.getWorlds().getFirst();
        var at = world.getSpawnLocation().clone().add(16, 1, 16);
        Zombie testHulk = world.spawn(at, Zombie.class, zombie -> {
            zombie.setAI(false);
            zombie.setSilent(true);
            zombie.setPersistent(true);
            zombie.setRemoveWhenFarAway(false);
        });
        try {
            hulks.prepareTest(testHulk);
            if (!models.assetsLoaded()) {
                throw new IllegalStateException("BetterModel did not register the Hulk model before the animation smoke test");
            }
            if (!models.playOneShot(testHulk, "attack")) {
                throw new IllegalStateException("BetterModel rejected the Hulk attack one-shot animation");
            }
            getLogger().info("BetterModel Hulk attack animation API smoke test passed.");
        } finally {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (testHulk.isValid()) testHulk.remove();
            }, 30L);
        }
    }

    void runCrawlerActionSmokeTest() {
        if (Bukkit.getWorlds().isEmpty() || crawlers == null || models == null) {
            throw new IllegalStateException("Cannot smoke-test Crawler animations without a loaded world and managers");
        }
        var world = Bukkit.getWorlds().getFirst();
        var at = world.getSpawnLocation().clone().add(20, 1, 20);
        Zombie testCrawler = world.spawn(at, Zombie.class, zombie -> {
            zombie.setAI(false);
            zombie.setSilent(true);
            zombie.setPersistent(false);
            zombie.setRemoveWhenFarAway(true);
        });
        try {
            crawlers.prepareTest(testCrawler);
            if (!models.assetsLoaded()) {
                throw new IllegalStateException("BetterModel did not register the Crawler model before the animation smoke test");
            }
            if (!models.attach(testCrawler, "deadstreets_crawler", "crawl")) {
                throw new IllegalStateException("BetterModel could not attach the Crawler model for its attack animation smoke test");
            }
            for (int mask = 0; mask < 16; mask++) {
                crawlers.prepareTest(testCrawler, mask);
                crawlers.refresh(testCrawler);
                if (!models.configureCrawlerLimbs(testCrawler, mask)) {
                    throw new IllegalStateException("BetterModel could not apply Crawler limb-loss variant mask " + mask);
                }
            }
            crawlers.prepareTest(testCrawler, 5);
            crawlers.refresh(testCrawler);
            getLogger().info("BetterModel Crawler limb-loss variant API smoke test passed: all 16 masks toggled.");
            if (!models.playOneShot(testCrawler, "attack")) {
                throw new IllegalStateException("BetterModel rejected the Crawler attack one-shot animation");
            }
            getLogger().info("BetterModel Crawler attack animation API smoke test passed.");
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!testCrawler.isValid() || !models.playOneShot(testCrawler, "damage")) {
                    throw new IllegalStateException("BetterModel rejected the Crawler damage one-shot animation");
                }
                getLogger().info("BetterModel Crawler damage animation API smoke test passed.");
            }, 45L);
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!testCrawler.isValid()) {
                    throw new IllegalStateException("Crawler disappeared before its death animation smoke test");
                }
                testCrawler.setHealth(1.0);
                testCrawler.damage(2.0);
                if (!testCrawler.isValid() || testCrawler.isDead()) {
                    throw new IllegalStateException("Crawler was removed before its death animation could play");
                }
                getLogger().info("BetterModel Crawler death animation API smoke test passed.");
            }, 68L);
        } finally {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (testCrawler.isValid()) testCrawler.remove();
            }, 125L);
        }
    }

    private void runNativeInfectedSmokeTest() {
        if (Bukkit.getWorlds().isEmpty()) throw new IllegalStateException("No loaded world for native infected smoke test");
        var world = Bukkit.getWorlds().getFirst();
        var base = world.getSpawnLocation().clone().add(8, 1, 8);
        Zombie crawler = null;
        Zombie hulk = null;
        try {
            crawler = world.spawn(base, Zombie.class, zombie -> {
                zombie.setAI(false);
                zombie.setSilent(true);
            });
            hulk = world.spawn(base.clone().add(4, 0, 0), Zombie.class, zombie -> {
                zombie.setAI(false);
                zombie.setSilent(true);
            });

            crawlers.prepareTest(crawler);
            crawlers.refresh(crawler);
            if (!crawler.isAdult()) throw new IllegalStateException("Crawler must be an adult zombie so its model uses the aliased adult zombie texture");
            if (models.assetsLoaded() && !models.playOneShot(crawler, "attack")) {
                throw new IllegalStateException("BetterModel rejected the Crawler attack one-shot animation");
            }
            if (models.assetsLoaded()) {
                getLogger().info("BetterModel Crawler attack animation API smoke test passed.");
            }
            if (!HordeWaypointPackets.selfTest()) {
                throw new IllegalStateException("Paper 26.2 native virtual position waypoint TRACK/UPDATE/UNTRACK packet factories are not available");
            }
            hulks.prepareTest(hulk);
            if (!hulk.isAdult()) throw new IllegalStateException("Hulk must be an adult zombie before applying its three-block scale");

            double expectedAttack = Math.max(4.0, Math.min(40.0,
                    getConfig().getDouble("special-infected.hulk.attack-damage", 16.0)));
            var attack = hulk.getAttribute(org.bukkit.attribute.Attribute.ATTACK_DAMAGE);
            if (attack == null || Math.abs(attack.getBaseValue() - expectedAttack) > 0.001) {
                throw new IllegalStateException("Hulk attack damage is not the configured high-damage value: "
                        + (attack == null ? "missing" : attack.getBaseValue()) + " (expected " + expectedAttack + ")");
            }
            if (hulk.getCanPickupItems()) {
                throw new IllegalStateException("Hulk pickup flag remained enabled after no-equipment enforcement");
            }
            if (hulks.hasEquipment(hulk)) {
                throw new IllegalStateException("Hulk retained non-empty equipment after no-equipment enforcement");
            }
            // Simulate another plugin or an admin assigning gear after spawn; the Hulk rule
            // must immediately strip every occupied slot rather than merely hiding its model.
            var hulkEquipment = hulk.getEquipment();
            hulkEquipment.setHelmet(new org.bukkit.inventory.ItemStack(org.bukkit.Material.IRON_HELMET));
            hulkEquipment.setItemInMainHand(new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_SWORD));
            hulks.enforceNoEquipment(hulk);
            if (hulks.hasEquipment(hulk)) {
                throw new IllegalStateException("Hulk gear-enforcement smoke test left equipment on the entity");
            }

            // Deterministically exercise every approved Hulk drop without killing the smoke-test entity.
            var minimumLoot = hulks.createLoot(() -> 0.0, (min, max) -> min);
            int flesh = 0, bones = 0, leather = 0, slimeballs = 0;
            int splashPotions = 0, drinkablePotions = 0, rustedKeys = 0, evilEyes = 0;
            var potionTypes = new java.util.HashSet<org.bukkit.potion.PotionType>();
            for (var item : minimumLoot) {
                switch (item.getType()) {
                    case ROTTEN_FLESH -> flesh += item.getAmount();
                    case BONE -> bones += item.getAmount();
                    case LEATHER -> leather += item.getAmount();
                    case SLIME_BALL -> slimeballs += item.getAmount();
                    case SPLASH_POTION -> {
                        splashPotions += item.getAmount();
                        if (!(item.getItemMeta() instanceof org.bukkit.inventory.meta.PotionMeta meta)
                                || meta.getBasePotionType() == null) {
                            throw new IllegalStateException("Hulk splash potion is missing its base potion effect");
                        }
                        potionTypes.add(meta.getBasePotionType());
                    }
                    case POTION -> {
                        drinkablePotions += item.getAmount();
                        if (!(item.getItemMeta() instanceof org.bukkit.inventory.meta.PotionMeta meta)
                                || meta.getBasePotionType() == null) {
                            throw new IllegalStateException("Hulk drinkable potion is missing its base potion effect");
                        }
                        potionTypes.add(meta.getBasePotionType());
                    }
                    case TRIPWIRE_HOOK -> {
                        if (hulks.isRustedKey(item)) rustedKeys += item.getAmount();
                        else throw new IllegalStateException("Unmarked tripwire hook appeared in Hulk loot");
                    }
                    case ECHO_SHARD -> {
                        if (evilEye != null && evilEye.isPendant(item)) evilEyes += item.getAmount();
                        else throw new IllegalStateException("Unmarked echo shard appeared in Hulk loot");
                    }
                    default -> throw new IllegalStateException("Unapproved Hulk loot material: " + item.getType());
                }
            }
            var expectedPotionTypes = java.util.EnumSet.of(
                    org.bukkit.potion.PotionType.HEALING,
                    org.bukkit.potion.PotionType.STRONG_HEALING,
                    org.bukkit.potion.PotionType.STRENGTH,
                    org.bukkit.potion.PotionType.LONG_STRENGTH,
                    org.bukkit.potion.PotionType.STRONG_STRENGTH);
            if (flesh != 8 || bones != 1 || leather != 1 || slimeballs != 1
                    || splashPotions != 2 || drinkablePotions != 3
                    || rustedKeys != 1 || evilEyes != 1 || !potionTypes.equals(expectedPotionTypes)) {
                throw new IllegalStateException("Deterministic Hulk minimum loot did not match the approved table: "
                        + "flesh=" + flesh + ", bones=" + bones + ", leather=" + leather
                        + ", slimeballs=" + slimeballs + ", splash=" + splashPotions
                        + ", drinkable=" + drinkablePotions + ", keys=" + rustedKeys
                        + ", evil-eyes=" + evilEyes + ", potion-types=" + potionTypes);
            }
            int minimumExperience = hulks.experienceDrop((min, max) -> min);
            int maximumExperience = hulks.experienceDrop((min, max) -> max);
            if (minimumExperience != 20 || maximumExperience != 30) {
                throw new IllegalStateException("Hulk experience range must be 20–30, got "
                        + minimumExperience + "–" + maximumExperience);
            }

            // Exercise the single-use global Evil Eye ward, its exact two-day world-clock
            // duration, its persisted next-Blood-Moon skip, and its horde-formation gate.
            if (!evilEye.activate() || !evilEye.active() || evilEye.remainingTicks() != 48_000L) {
                throw new IllegalStateException("Evil Eye must activate for exactly two Minecraft days");
            }
            if (!bloodMoon.hasPendingSkip(world)) {
                throw new IllegalStateException("Evil Eye did not record the next Blood Moon for skipping");
            }
            boolean newHordesBlocked = false;
            try {
                hordes.spawnManual(world, base.getX(), base.getZ(), 1, Temperament.values()[0]);
            } catch (IllegalStateException expected) {
                newHordesBlocked = expected.getMessage().contains("Evil Eye");
            }
            if (!newHordesBlocked) {
                throw new IllegalStateException("Evil Eye must prevent every new horde from forming");
            }
            if (evilEye.activate()) {
                throw new IllegalStateException("A second Evil Eye must not activate while the first ward is active");
            }

            var scale = hulk.getAttribute(org.bukkit.attribute.Attribute.SCALE);
            if (scale == null || Math.abs(scale.getBaseValue() - 1.53846) > 0.001) {
                throw new IllegalStateException("Hulk native scale is not the three-block target: "
                        + (scale == null ? "missing" : scale.getBaseValue()));
            }
            double measuredHeight = hulk.getBoundingBox().getHeight();
            if (Math.abs(measuredHeight - 3.0) > 0.08) {
                throw new IllegalStateException("Hulk bounding box is not three blocks tall: " + measuredHeight);
            }
            getLogger().info("Native infected smoke test passed: adult Crawler uses its horizontal animated BetterModel geometry (native pose is not the crawl animation); Hulk native scale "
                    + String.format(Locale.ROOT, "%.5f", scale.getBaseValue()) + " and "
                    + String.format(Locale.ROOT, "%.3f", measuredHeight) + "-block bounding box; BetterModel integration is optional; Paper 26.2 native virtual horde position waypoint packet factories passed TRACK/UPDATE/UNTRACK smoke tests.");
        } finally {
            if (crawler != null && crawler.isValid()) crawler.remove();
            if (hulk != null && hulk.isValid()) hulk.remove();
        }
    }

    NamespacedKey scragglerTag() { return scragglerTag; }
    boolean tryJoinHorde(Zombie zombie) { return hordes!=null && hordes.absorbScraggler(zombie); }
    NamespacedKey hordeMemberTag() { return hordeMemberTag; }
    public void markWalker(Zombie zombie) { markWalker(zombie, false); }

    /** Horde materialization is a distinct eligible source for rare special infected. */
    void markHordeWalker(Zombie zombie) { markWalker(zombie, true); }

    private void markWalker(Zombie zombie, boolean hordeSpawn) {
        markWalkerBase(zombie);
        double chance=Math.max(0.0,Math.min(1.0,getConfig().getDouble("scragglers.assignment-chance",0.12)));
        if(chance>0 && ThreadLocalRandom.current().nextDouble()<chance)
            zombie.getPersistentDataContainer().set(scragglerTag,PersistentDataType.BYTE,(byte)1);
        // One special type per eligible walker. Special assignments remain restricted to
        // scragglers and physical horde members; ambient/building/spawner walkers stay ordinary.
        boolean eligibleSpecial = hordeSpawn
                || zombie.getPersistentDataContainer().has(scragglerTag, PersistentDataType.BYTE);
        if (eligibleSpecial) {
            boolean assigned = (runners != null && runners.isRunner(zombie))
                    || (poppers != null && poppers.isPopper(zombie))
                    || (crawlers != null && crawlers.isCrawler(zombie))
                    || (hulks != null && hulks.isHulk(zombie));
            if (!assigned && runners != null) { runners.assign(zombie); assigned = runners.isRunner(zombie); }
            if (!assigned && poppers != null) { poppers.assign(zombie); assigned = poppers.isPopper(zombie); }
            if (!assigned && crawlers != null) { crawlers.assign(zombie); assigned = crawlers.isCrawler(zombie); }
            if (!assigned && hulks != null) hulks.assign(zombie);
        }
    }

    private void markWalkerBase(Zombie zombie) {
        zombie.getPersistentDataContainer().set(walkerTag, PersistentDataType.BYTE, (byte) 1);
        zombie.setPersistent(true);
        zombie.setRemoveWhenFarAway(false);
        if (identities != null) identities.ensureIdentity(zombie);
        if (getConfig().getBoolean("zombies.never-burn-in-daylight",true)) zombie.setShouldBurnInDay(false);
    }

    /** Used by explicit /ds spawn tests so the requested subtype is not randomized into another one. */
    void markTestWalker(Zombie zombie) { markWalkerBase(zombie); }

    /** Popper offspring are guaranteed Crawlers and do not receive another random special subtype. */
    void markPopperCrawler(Zombie zombie) {
        markWalkerBase(zombie);
        crawlers.prepareTest(zombie);
        crawlers.refresh(zombie);
        walkerBudget.tag(zombie);
    }

    private boolean isOurs(Zombie zombie) {return isManagedWalker(zombie);}
    @EventHandler public void onSpawn(CreatureSpawnEvent event) {
        if (!allowNaturalMob(event) || blockNonZombieHostile(event)) { event.setCancelled(true); return; }
        if (!(event.getEntity() instanceof Zombie zombie)) return;
        // Vanilla spawner behavior is governed by vanilla-spawners.mode. In CONVERT_TO_ZOMBIES,
        // the spawner block itself is changed to ZOMBIE. When the proximity controller is enabled,
        // it owns the wave timing and cancels the vanilla SPAWNER event to prevent double waves.
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL || event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.CHUNK_GEN) {
            if(getConfig().getBoolean("zombies.stop-natural-zombie-spawns",false)) {
                event.setCancelled(true);return;
            }
            if(!walkerBudget.reserve()) {event.setCancelled(true);return;}
            markWalker(zombie);
            walkerBudget.tag(zombie);
        }
        if(event.getSpawnReason()==CreatureSpawnEvent.SpawnReason.SPAWNER
                && getConfig().getBoolean("spawners.enabled",true)
                && "CONVERT_TO_ZOMBIES".equalsIgnoreCase(getConfig().getString("vanilla-spawners.mode","ALLOW_ALL"))) {
            event.setCancelled(true);
            return;
        }
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.REINFORCEMENTS && getConfig().getBoolean("zombies.stop-zombie-reinforcements",false)) {
            event.setCancelled(true); return;
        }
        // All walkers on this server are daylight immune, not only plugin-created walkers.
        if (getConfig().getBoolean("zombies.never-burn-in-daylight",true)) zombie.setShouldBurnInDay(false);
        if (getConfig().getBoolean("zombies.make-all-zombies-persistent",true)) {
            zombie.setPersistent(true);
            zombie.setRemoveWhenFarAway(false);
        }
    }
    private boolean blockNonZombieHostile(CreatureSpawnEvent event) {
        if (!getConfig().getBoolean("vanilla-mobs.block-non-zombie-hostiles", true)) return false;
        if (!(event.getEntity() instanceof Enemy) || event.getEntity() instanceof Zombie) return false;
        // Keep deliberate admin summons and player spawn eggs available; suppress all ambient,
        // spawner, raid, patrol, trial-spawner and plugin-driven hostile alternatives.
        var reason = event.getSpawnReason();
        return reason != CreatureSpawnEvent.SpawnReason.COMMAND
                && reason != CreatureSpawnEvent.SpawnReason.SPAWNER_EGG;
    }

    private boolean allowNaturalMob(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL
                && event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.CHUNK_GEN) return true;
        EntityType type=event.getEntityType();
        String key=null;
        if (type==EntityType.SKELETON || type==EntityType.STRAY || type==EntityType.BOGGED) key="skeletons";
        else if (type==EntityType.CREEPER) key="creepers";
        else if (type==EntityType.WITCH) key="witches";
        else if (type==EntityType.SPIDER || type==EntityType.CAVE_SPIDER) key="spiders";
        else if (type==EntityType.VILLAGER || type==EntityType.WANDERING_TRADER) key="villagers";
        else if (type==EntityType.BAT || type==EntityType.GLOW_SQUID) key="ambient";
        else if (event.getEntity() instanceof org.bukkit.entity.Animals) key="animals";
        else if (event.getEntity() instanceof org.bukkit.entity.Enemy && !(event.getEntity() instanceof Zombie)) key="other_hostiles";
        else if (event.getEntity() instanceof org.bukkit.entity.Mob) key="other_creatures";
        if (key==null) return true;
        double chance=Math.max(0.0,Math.min(1.0,getConfig().getDouble("vanilla-mobs.natural-spawn-chance."+key,0.15)));
        return chance>=1.0 || (chance>0.0 && ThreadLocalRandom.current().nextDouble()<chance);
    }
    /** A dispenser must never equip armor onto a Hulk. */
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onHulkArmorDispense(BlockDispenseArmorEvent event) {
        if (hulks != null && event.getTargetEntity() instanceof Zombie zombie && hulks.isHulk(zombie)) {
            event.setCancelled(true);
        }
    }

    /** Hulks cannot pick up dropped weapons or armor, even if another plugin toggles pickup. */
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onHulkItemPickup(EntityPickupItemEvent event) {
        if (hulks != null && event.getEntity() instanceof Zombie zombie && hulks.isHulk(zombie)) {
            event.setCancelled(true);
        }
    }

    /** Paper reports equipment changes after they have been applied; strip any late gear assignment. */
    @EventHandler(priority=EventPriority.HIGHEST)
    public void onHulkEquipmentChanged(EntityEquipmentChangedEvent event) {
        if (hulks != null && event.getEntity() instanceof Zombie zombie && hulks.isHulk(zombie)) {
            hulks.enforceNoEquipment(zombie);
        }
    }

    @EventHandler public void onCombust(EntityCombustEvent event) {
        // Only stop ignition from ambient/daylight causes; lava and entity-ignition remain valid.
        if (event instanceof EntityCombustByBlockEvent || event instanceof EntityCombustByEntityEvent) return;
        if (getConfig().getBoolean("zombies.never-burn-in-daylight",true)
            && event.getEntity() instanceof Zombie) event.setCancelled(true);
    }
    @EventHandler public void onChunkLoad(ChunkLoadEvent event) {
        spawners.onChunkLoad(event.getChunk());
        refreshExistingZombies(event.getChunk());
        population.onChunkLoad(event.getChunk());
        hordes.onChunkLoad(event.getChunk());
        scragglers.onChunkLoad(event.getChunk());
    }
    private void refreshExistingZombies(org.bukkit.Chunk chunk) {
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof Zombie z)) continue;
            if (crawlers != null) crawlers.refresh(z);
            if (hulks != null) hulks.refresh(z);
            if (runners != null) runners.refresh(z);
            if (poppers != null) poppers.refresh(z);
            if (isManagedWalker(z) && identities != null) identities.ensureIdentity(z);
            if (getConfig().getBoolean("zombies.never-burn-in-daylight",true)) z.setShouldBurnInDay(false);
            if (getConfig().getBoolean("zombies.make-all-zombies-persistent",true)) {
                z.setPersistent(true); z.setRemoveWhenFarAway(false);
            }
        }
    }
    void refreshLoadedZombies() {
        for (var world : Bukkit.getWorlds()) for (var chunk : world.getLoadedChunks()) refreshExistingZombies(chunk);
    }
    @EventHandler public void onEntitiesLoad(EntitiesLoadEvent event) {
        refreshExistingZombies(event.getChunk());
        population.onEntitiesLoad(event.getChunk());
        hordes.onEntitiesLoad(event.getChunk());
        scragglers.onEntitiesLoad(event.getChunk());
        // Entity chunks can finish loading after the block-chunk event. Still require
        // zero viewers and the same conservative position checks.
        hordes.onChunkLoad(event.getChunk());
    }
    @EventHandler public void onEntitiesUnload(EntitiesUnloadEvent event) {
        if (models != null) models.forgetChunk(event.getChunk());
        hordes.onEntitiesUnload(event.getChunk());
    }
    @EventHandler public void onZombieDeath(EntityDeathEvent event) {
        if(event.getEntity() instanceof Zombie zombie) {
            if (hulks != null) hulks.applyDrops(event);
            hulkAttackCooldowns.remove(zombie.getUniqueId());
            if (models != null) models.forgetEntity(zombie);
            scragglers.onZombieDeath(zombie);
            hordes.onZombieDeath(zombie);
            walkerBudget.onDeath(zombie);
            if (poppers != null) poppers.onDeath(zombie);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onHulkMeleeHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Zombie zombie) || hulks == null || !hulks.isHulk(zombie)) return;
        if (event.getFinalDamage() <= 0.0 || models == null) return;
        long now = System.currentTimeMillis();
        Long previous = hulkAttackCooldowns.get(zombie.getUniqueId());
        if (previous != null && now - previous < 600L) return;
        hulkAttackCooldowns.put(zombie.getUniqueId(), now);
        models.playOneShot(zombie, "attack");
    }

    @EventHandler public void onResourcePackStatus(PlayerResourcePackStatusEvent event) {
        if (models != null) models.handleResourcePackStatus(event);
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        hordes.forgetPlayer(event.getPlayer().getUniqueId());
        observation.forget(event.getPlayer().getUniqueId());
        if (bloodMoon != null) bloodMoon.onPlayerQuit(event.getPlayer());
        if (identities != null) identities.onQuit(event.getPlayer());
        if (models != null) models.forgetPackPlayer(event.getPlayer().getUniqueId());
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onTeleport(PlayerTeleportEvent event) {
        observeTeleport(event.getPlayer(),event.getTo());
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void onBloodMoonBedEnter(PlayerBedEnterEvent event) {
        if (bloodMoon != null && bloodMoon.shouldBlockSleep(event.getPlayer().getWorld())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.DARK_RED + "[Dead Streets] " + ChatColor.RED
                    + "You cannot sleep through the Blood Moon tonight. Hold the shelter.");
        }
    }
    @EventHandler public void onJoin(PlayerJoinEvent event) {
        observeTeleport(event.getPlayer(),event.getPlayer().getLocation());
        if (models != null) {
            Bukkit.getScheduler().runTask(this, () -> models.refreshPlayer(event.getPlayer()));
            models.onPlayerJoin(event.getPlayer());
        }
    }
    @EventHandler public void onChunkUnload(ChunkUnloadEvent event) {
        spawners.onChunkUnload(event.getChunk());
        population.onChunkUnload(event.getChunk());
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onBreak(BlockBreakEvent event) {
        spawners.onBreak(event.getBlock());
        var at=event.getBlock().getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),0.75);scragglers.sound(at.getWorld(),at.getX(),at.getZ(),0.75);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onExplosion(EntityExplodeEvent event) {
        var at=event.getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),2.5);scragglers.sound(at.getWorld(),at.getX(),at.getZ(),2.5);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onBlockExplosion(BlockExplodeEvent event) {
        var at=event.getBlock().getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),2.5);scragglers.sound(at.getWorld(),at.getX(),at.getZ(),2.5);
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onEvilEyePendantUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack held = event.getHand() == EquipmentSlot.OFF_HAND
                ? event.getPlayer().getInventory().getItemInOffHand()
                : event.getPlayer().getInventory().getItemInMainHand();
        if (evilEye == null || !evilEye.isPendant(held)) return;

        event.setCancelled(true);
        if (evilEye.active()) {
            event.getPlayer().sendMessage(ChatColor.DARK_PURPLE
                    + "The Evil Eye's ward is already active. Your pendant was not consumed.");
            return;
        }
        if (!evilEye.activate()) {
            event.getPlayer().sendMessage(ChatColor.RED
                    + "The Evil Eye could not awaken here. Your pendant was not consumed.");
            return;
        }
        if (held.getAmount() <= 1) {
            if (event.getHand() == EquipmentSlot.OFF_HAND) event.getPlayer().getInventory().setItemInOffHand(null);
            else event.getPlayer().getInventory().setItemInMainHand(null);
        } else {
            held.setAmount(held.getAmount() - 1);
        }
        event.getPlayer().sendMessage(ChatColor.DARK_PURPLE
                + "The Evil Eye awakens. Blood Moons are turned aside and no new hordes will form for 2 Minecraft days.");
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onInteract(PlayerInteractEvent event) {
        if(event.getAction()!=Action.RIGHT_CLICK_BLOCK || event.getClickedBlock()==null)return;
        if(event.getClickedBlock().getBlockData() instanceof Openable) {
            var at=event.getClickedBlock().getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),0.65);scragglers.sound(at.getWorld(),at.getX(),at.getZ(),0.65);
        }
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onMovement(PlayerMoveEvent event) {
        if(!event.hasChangedBlock() || !event.getPlayer().isSprinting())return;
        long now=System.currentTimeMillis();
        if(hordes.sprintSoundDue(event.getPlayer().getUniqueId(),now)) {
            var at=event.getTo();if(at!=null){hordes.sound(at.getWorld(),at.getX(),at.getZ(),0.50);scragglers.sound(at.getWorld(),at.getX(),at.getZ(),0.50);}
        }
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() == org.bukkit.Material.SPAWNER) {
            Bukkit.getScheduler().runTask(this, () -> spawners.onBlockPlaced(event.getBlockPlaced()));
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(ChatColor.GRAY +  "Dead Streets R38 | managed spawners: " + spawners.size()
                + " | quota="+walkerBudget.reserved()+"/"+walkerBudget.maximum()+" denied="+walkerBudget.denied()+" horde-priority-admitted="+walkerBudget.hordePriorityAdmissions()+" | " + hordes.status() + " | " + scragglers.status() + " | " + bloodMoon.status() + " | Metropolis: " + (population.enabled()?population.status():"activation disabled"));
            return true;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("bloodmoon")) {
            if (args[1].equalsIgnoreCase("display")) {
                if (args.length == 2) {
                    sender.sendMessage(ChatColor.RED + "Blood Moon display: " + bloodMoon.displayModeName()
                            + " | Use /deadstreets bloodmoon display <bossbar|scoreboard>");
                } else if (args.length == 3 && bloodMoon.setDisplayMode(args[2])) {
                    sender.sendMessage(ChatColor.RED + "Blood Moon display switched to "
                            + bloodMoon.displayModeName() + ".");
                } else {
                    sender.sendMessage(ChatColor.RED + "Use /deadstreets bloodmoon display <bossbar|scoreboard>");
                }
                return true;
            }
            if (args[1].equalsIgnoreCase("status")) {
                sender.sendMessage(ChatColor.GRAY + bloodMoon.status());
                return true;
            }
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("horde")) {
            if (args[1].equalsIgnoreCase("status")) {sender.sendMessage(ChatColor.GRAY+hordes.status());return true;}
            if(args[1].equalsIgnoreCase("tp") && sender instanceof Player player) {
                String result=hordes.teleportToHorde(player,args.length>=3?args[2]:null);
                if(result!=null) sender.sendMessage(ChatColor.YELLOW+result);
                return true;
            }
            if(args.length==4 && args[1].equalsIgnoreCase("spawn")) {
                if(!(sender instanceof Player player)) {sender.sendMessage("Spawn commands require an in-world player.");return true;}
                try {
                    int count=Integer.parseInt(args[2]);
                    var temperament=Temperament.parse(args[3]);
                    var horde=hordes.spawnManual(player.getWorld(),player.getLocation().getX(),player.getLocation().getZ(),count,temperament);
                    sender.sendMessage(ChatColor.YELLOW+"Virtual horde created: "+horde.id()+" ("+count+" "+temperament.label()+"). It will only materialize in unobserved, loaded chunks.");
                } catch(IllegalArgumentException | IllegalStateException ex) {sender.sendMessage(ChatColor.RED+ex.getMessage());}
                return true;
            }
        }
        if ((args.length == 2 || args.length == 3) && args[0].equalsIgnoreCase("spawn")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Run this command in game."); return true; }
            boolean force = args.length == 3 && (args[2].equalsIgnoreCase("-f") || args[2].equalsIgnoreCase("--force"));
            if (args.length == 3 && !force) {
                sender.sendMessage(ChatColor.RED + "Use /ds spawn <hulk|crawler|runner|popper> [-f]");
                return true;
            }
            String result;
            if (args[1].equalsIgnoreCase("crawler")) result = crawlers.spawnTest(player, force);
            else if (args[1].equalsIgnoreCase("hulk")) result = hulks.spawnTest(player, force);
            else if (args[1].equalsIgnoreCase("runner")) result = runners.spawnTest(player, force);
            else if (args[1].equalsIgnoreCase("popper")) result = poppers.spawnTest(player, force);
            else {
                sender.sendMessage(ChatColor.RED + "Use /ds spawn <hulk|crawler|runner|popper> [-f]");
                return true;
            }
            sender.sendMessage((result.startsWith("Spawned") || result.startsWith("DEV FORCE")) ? ChatColor.GREEN + result : ChatColor.RED + result);
            if (Boolean.getBoolean("deadstreets.client-texture-smoke")) getLogger().info("Client texture smoke command: " + result);
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("flags")) {
            if (sender instanceof Player player) MetropolisFlagProbe.show(player, this);
            else sender.sendMessage("Run /deadstreets flags as a player standing in the region to inspect.");
            return true;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("testwarning")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Use in game."); return true; }
            try {
                int size = Integer.parseInt(args[1]);
                if (size < 1 || size > 1_000_000) throw new IllegalArgumentException("Population must be between 1 and 1000000");
                var temperament = Temperament.parse(args[2]);
                showWarning(player, DangerRating.calculate(size,temperament));
            } catch (IllegalArgumentException ex) { sender.sendMessage(ChatColor.RED+"Use /deadstreets testwarning <1..1000000> <docile|restless|agitated|frenzied>"); }
            return true;
        }
        sender.sendMessage(ChatColor.RED+"Usage: /ds [status|spawn <hulk|crawler|runner|popper>|flags|bloodmoon display <bossbar|scoreboard>|bloodmoon status|horde status|horde spawn <population> <temperament>|horde tp [uuid]|testwarning <population> <temperament>]");
        return true;
    }
    public void showTitleNotice(Player player, String title, String subtitle) {
        player.sendTitle(title, subtitle,
                getConfig().getInt("warnings.fade-in-ticks", 10),
                getConfig().getInt("warnings.stay-ticks", 70),
                getConfig().getInt("warnings.fade-out-ticks", 15));
    }

    public void showWarning(Player player, DangerRating rating) {
        if (!getConfig().getBoolean("warnings.play-sound", true)) return;
        float pitch = switch (rating.level()) {
            case LOW -> 0.85f;
            case MODERATE -> 0.72f;
            case HIGH -> 0.60f;
            case EXTREME -> 0.50f;
        };
        // Horde direction is displayed by the vanilla Player Locator Bar waypoint.
        // Use sound only; never stack a title or custom HUD over the XP locator.
        player.playSound(player.getLocation(), Sound.ENTITY_ZOMBIE_AMBIENT,
                SoundCategory.HOSTILE, 0.75f, pitch);
    }

}
