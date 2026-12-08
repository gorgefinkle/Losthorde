package dev.deadstreets.paper;

import dev.deadstreets.core.PlayerZombieRules;
import kr.toxicity.model.api.BetterModel;
import kr.toxicity.model.api.animation.AnimationIterator;
import kr.toxicity.model.api.animation.AnimationModifier;
import kr.toxicity.model.api.bukkit.platform.BukkitAdapter;
import kr.toxicity.model.api.data.renderer.ModelRenderer;
import kr.toxicity.model.api.profile.ModelProfile;
import kr.toxicity.model.api.profile.ModelProfileInfo;
import kr.toxicity.model.api.profile.ModelProfileSkin;
import kr.toxicity.model.api.tracker.DummyTracker;
import kr.toxicity.model.api.tracker.EntityHideOption;
import kr.toxicity.model.api.tracker.EntityTracker;
import kr.toxicity.model.api.tracker.TrackerModifier;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Replaces players killed by zombies with persistent zombie mobs carrying a snapshot
 * of the victim's BetterModel profile. The native Zombie remains authoritative for
 * navigation, targeting, damage, health, and collision.
 */
final class PlayerZombieManager implements Listener {
    private static final String[] MODEL_FILES = {
            "deadstreets_player_zombie.bbmodel",
            "deadstreets_player_crawler.bbmodel",
            "deadstreets_player_hulk.bbmodel",
            "deadstreets_player_popper.bbmodel"
    };
    private static final double WALK_SPEED_SQUARED = 0.00065;
    private static final double VIEW_DISTANCE_SQUARED = 64.0 * 64.0;

    private final DeadStreetsPlugin plugin;
    private final NamespacedKey markerKey;
    private final NamespacedKey variantKey;
    private final NamespacedKey profileIdKey;
    private final NamespacedKey profileNameKey;
    private final NamespacedKey skinUrlKey;
    private final NamespacedKey capeUrlKey;
    private final NamespacedKey slimKey;
    private final NamespacedKey rawTexturesKey;
    private final Map<UUID, ActiveModel> active = new HashMap<>();
    private final Map<PlayerZombieRules.Variant, ModelRenderer> renderers =
            new EnumMap<>(PlayerZombieRules.Variant.class);
    private final Set<String> missingModelWarnings = new HashSet<>();
    private boolean warnedBetterModel;
    private boolean stopping;

    private static final class ActiveModel {
        final Zombie zombie;
        final PlayerZombieRules.Variant variant;
        final EntityTracker tracker;
        BukkitTask motionTask;
        String currentAnimation;
        boolean attacking;
        long lastAttackTick = Long.MIN_VALUE;

        ActiveModel(Zombie zombie, PlayerZombieRules.Variant variant, EntityTracker tracker) {
            this.zombie = zombie;
            this.variant = variant;
            this.tracker = tracker;
        }
    }

    private record ProfileSnapshot(UUID id, String name, String skinUrl, String capeUrl,
                                   boolean slim, String rawTextures) {}

    PlayerZombieManager(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        markerKey = new NamespacedKey(plugin, "player_zombie_v1");
        variantKey = new NamespacedKey(plugin, "player_zombie_variant_v1");
        profileIdKey = new NamespacedKey(plugin, "player_zombie_profile_id_v1");
        profileNameKey = new NamespacedKey(plugin, "player_zombie_profile_name_v1");
        skinUrlKey = new NamespacedKey(plugin, "player_zombie_skin_url_v1");
        capeUrlKey = new NamespacedKey(plugin, "player_zombie_cape_url_v1");
        slimKey = new NamespacedKey(plugin, "player_zombie_slim_v1");
        rawTexturesKey = new NamespacedKey(plugin, "player_zombie_raw_textures_v1");
    }

    void start() {
        migrateLegacyVariantDefaults();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            installModelAssets();
            // BetterModel reload may finish its model scan after the command returns.
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                loadRenderers();
                refreshLoadedEntities();
            }, 20L);
        }, 20L);
    }

    boolean isPlayerZombie(Zombie zombie) {
        if (zombie == null) return false;
        Byte marked = zombie.getPersistentDataContainer().get(markerKey, PersistentDataType.BYTE);
        return marked != null && marked == (byte) 1;
    }

    PlayerZombieRules.Variant variantOf(Zombie zombie) {
        if (!isPlayerZombie(zombie)) return null;
        String value = zombie.getPersistentDataContainer().get(variantKey, PersistentDataType.STRING);
        return PlayerZombieRules.Variant.parse(value);
    }

    /** Handles a death only when the actual causing entity is a Zombie. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (!plugin.getConfig().getBoolean("player-zombies.enabled", true)) return;
        Entity killer = event.getDamageSource().getCausingEntity();
        if (!(killer instanceof Zombie)) return;

        Player victim = event.getEntity();
        if (victim.getGameMode() == org.bukkit.GameMode.CREATIVE
                || victim.getGameMode() == org.bukkit.GameMode.SPECTATOR) return;

        Location deathLocation = victim.getLocation().clone();
        ProfileSnapshot profile = captureProfile(victim);
        PlayerZombieRules.Variant variant = chooseVariant();
        Bukkit.getScheduler().runTask(plugin,
                () -> spawnPlayerZombie(deathLocation, profile, variant));
    }

    private ProfileSnapshot captureProfile(Player player) {
        UUID id = player.getUniqueId();
        String name = player.getName();
        try {
            if (!Bukkit.getPluginManager().isPluginEnabled("BetterModel"))
                return new ProfileSnapshot(id, name, null, null, false, "");
            ModelProfile profile = ModelProfile.of(BukkitAdapter.adapt(player));
            ModelProfileSkin skin = profile.skin();
            String profileName = profile.info().name();
            if (profileName == null || profileName.isBlank()) profileName = name;
            return new ProfileSnapshot(
                    profile.info().id(),
                    profileName,
                    skin.skin() == null ? null : skin.skin().toString(),
                    skin.cape() == null ? null : skin.cape().toString(),
                    skin.slim(),
                    skin.raw() == null ? "" : skin.raw());
        } catch (RuntimeException | LinkageError error) {
            plugin.getLogger().warning("Could not snapshot " + name + "'s player skin at death; "
                    + "the spawned zombie will try to resolve the skin from its UUID: " + error.getMessage());
            return new ProfileSnapshot(id, name, null, null, false, "");
        }
    }

    /**
     * Migrate only untouched shipped R13 (8/6/6) or R14 (15/5/5) defaults.
     * Any customized trio is preserved exactly as configured.
     */
    private void migrateLegacyVariantDefaults() {
        var config = plugin.getConfig();
        double crawler = config.getDouble("player-zombies.crawler-chance-percent", 8.0);
        double hulk = config.getDouble("player-zombies.hulk-chance-percent", 6.0);
        double popper = config.getDouble("player-zombies.popper-chance-percent", 6.0);
        boolean untouchedR13 = closeChance(crawler, 8.0) && closeChance(hulk, 6.0)
                && closeChance(popper, 6.0);
        boolean untouchedR14 = closeChance(crawler, 15.0) && closeChance(hulk, 5.0)
                && closeChance(popper, 5.0);
        if (untouchedR13 || untouchedR14) {
            config.set("player-zombies.crawler-chance-percent", 45.0);
            config.set("player-zombies.hulk-chance-percent", 5.0);
            config.set("player-zombies.popper-chance-percent", 15.0);
            plugin.saveConfig();
            plugin.getLogger().info("Migrated untouched player-zombie defaults to Crawler 45%, Hulk 5%, Popper 15%, vanilla 35%.");
        }
    }

    private static boolean closeChance(double actual, double expected) {
        return Double.isFinite(actual) && Math.abs(actual - expected) < 0.000001;
    }

    private PlayerZombieRules.Variant chooseVariant() {
        double crawler = readChance("player-zombies.crawler-chance-percent", 45.0);
        double hulk = readChance("player-zombies.hulk-chance-percent", 5.0);
        double popper = readChance("player-zombies.popper-chance-percent", 15.0);
        try {
            return PlayerZombieRules.choose(new PlayerZombieRules.Chances(crawler, hulk, popper),
                    ThreadLocalRandom.current().nextDouble(100.0));
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("Player-zombie variant chances exceed valid bounds; using 45/5/15 percent: "
                    + invalid.getMessage());
            return PlayerZombieRules.choose(PlayerZombieRules.Chances.DEFAULT,
                    ThreadLocalRandom.current().nextDouble(100.0));
        }
    }

    private double readChance(String path, double fallback) {
        double value = plugin.getConfig().getDouble(path, fallback);
        if (!Double.isFinite(value) || value < 0.0 || value > 100.0) {
            plugin.getLogger().warning("Invalid " + path + "; using " + fallback + " percent.");
            return fallback;
        }
        return value;
    }

    private void spawnPlayerZombie(Location at, ProfileSnapshot profile, PlayerZombieRules.Variant variant) {
        if (stopping || at.getWorld() == null || !at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4))
            return;
        if (!plugin.budget().reserve()) {
            plugin.getLogger().warning("A zombie-killed player could not reanimate because the managed-walker cap is full.");
            return;
        }

        boolean[] admitted = {false};
        try {
            at.getWorld().spawn(at, Zombie.class, zombie -> {
                plugin.markWalker(zombie, false);
                plugin.budget().tag(zombie);
                admitted[0] = true;
                persistIdentity(zombie, profile, variant);
                zombie.setCanPickupItems(false);
                zombie.setCustomName(ChatColor.DARK_RED + profile.name() + ChatColor.GRAY + " (Infected)");
                zombie.setCustomNameVisible(true);
                zombie.addScoreboardTag("deadstreets:player_zombie");
                zombie.addScoreboardTag("player_zombie:" + variant.key());

                if (variant == PlayerZombieRules.Variant.CRAWLER) {
                    zombie.addScoreboardTag("crawler");
                    zombie.addScoreboardTag("deadstreets:crawler");
                    plugin.markCrawlerForLoot(zombie);
                }

                if (variant == PlayerZombieRules.Variant.POPPER) {
                    if (plugin.poppers() != null) plugin.poppers().markPlayerPopper(zombie);
                    else configureAttributes(zombie, variant, true);
                } else {
                    configureAttributes(zombie, variant, true);
                    attach(zombie);
                }
            });
            if (!admitted[0]) plugin.budget().rollback();
        } catch (RuntimeException | LinkageError error) {
            if (!admitted[0]) plugin.budget().rollback();
            plugin.getLogger().warning("Could not spawn a player zombie for " + profile.name() + ": " + error.getMessage());
        }
    }

    private void persistIdentity(Zombie zombie, ProfileSnapshot profile, PlayerZombieRules.Variant variant) {
        PersistentDataContainer pdc = zombie.getPersistentDataContainer();
        pdc.set(markerKey, PersistentDataType.BYTE, (byte) 1);
        pdc.set(variantKey, PersistentDataType.STRING, variant.key());
        pdc.set(profileIdKey, PersistentDataType.STRING, profile.id().toString());
        pdc.set(profileNameKey, PersistentDataType.STRING, profile.name());
        if (profile.skinUrl() != null) pdc.set(skinUrlKey, PersistentDataType.STRING, profile.skinUrl());
        if (profile.capeUrl() != null) pdc.set(capeUrlKey, PersistentDataType.STRING, profile.capeUrl());
        pdc.set(slimKey, PersistentDataType.BYTE, profile.slim() ? (byte) 1 : (byte) 0);
        if (profile.rawTextures() != null && !profile.rawTextures().isBlank())
            pdc.set(rawTexturesKey, PersistentDataType.STRING, profile.rawTextures());
    }

    private void configureAttributes(Zombie zombie, PlayerZombieRules.Variant variant, boolean fillHealth) {
        double scale;
        double health;
        double speed;
        double damage;
        double knockback;
        switch (variant) {
            case CRAWLER -> { scale = 0.92; health = 24.0; speed = 0.20; damage = 4.0; knockback = 0.05; }
            case HULK -> { scale = 1.45; health = 55.0; speed = 0.17; damage = 9.0; knockback = 0.65; }
            case POPPER -> { scale = 1.08; health = 40.0; speed = 0.155; damage = 5.0; knockback = 0.45; }
            default -> { scale = 1.0; health = 26.0; speed = 0.23; damage = 4.0; knockback = 0.05; }
        }
        setAttribute(zombie, Attribute.SCALE, scale);
        setAttribute(zombie, Attribute.MAX_HEALTH, health);
        setAttribute(zombie, Attribute.MOVEMENT_SPEED, speed);
        setAttribute(zombie, Attribute.ATTACK_DAMAGE, damage);
        setAttribute(zombie, Attribute.KNOCKBACK_RESISTANCE, knockback);
        var max = zombie.getAttribute(Attribute.MAX_HEALTH);
        if (max != null) {
            if (fillHealth) zombie.setHealth(max.getValue());
            else if (zombie.getHealth() > max.getValue()) zombie.setHealth(max.getValue());
        }
    }

    private static void setAttribute(Zombie zombie, Attribute attribute, double value) {
        var instance = zombie.getAttribute(attribute);
        if (instance != null) instance.setBaseValue(value);
    }

    void onChunkLoad(Chunk chunk) {
        if (chunk == null || !chunk.isEntitiesLoaded()) return;
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof Zombie zombie) || !isPlayerZombie(zombie)) continue;
            PlayerZombieRules.Variant variant = variantOf(zombie);
            if (variant == null) continue;
            if (variant == PlayerZombieRules.Variant.POPPER) {
                // PoppersManager owns its health/scale and model bridge for this variant.
                if (plugin.poppers() != null) plugin.poppers().restorePlayerPopper(zombie);
            } else {
                configureAttributes(zombie, variant, false);
                attach(zombie);
            }
        }
    }

    private void refreshLoadedEntities() {
        if (stopping) return;
        for (var world : Bukkit.getWorlds())
            for (Chunk chunk : world.getLoadedChunks()) onChunkLoad(chunk);
    }

    private void installModelAssets() {
        Plugin betterModel = Bukkit.getPluginManager().getPlugin("BetterModel");
        if (betterModel == null || !betterModel.isEnabled()) {
            warnBetterModel("BetterModel is not installed; player zombies will use the native zombie appearance.");
            return;
        }
        Path directory = betterModel.getDataFolder().toPath().resolve("models");
        int copied = 0;
        try {
            Files.createDirectories(directory);
            for (String file : MODEL_FILES) {
                Path target = directory.resolve(file);
                if (Files.exists(target)) continue; // Never overwrite an administrator's model edits.
                try (InputStream input = plugin.getResource("bettermodel/models/" + file)) {
                    if (input == null) {
                        plugin.getLogger().warning("Missing embedded player-zombie model asset: " + file);
                        continue;
                    }
                    Files.copy(input, target);
                    copied++;
                }
            }
        } catch (IOException error) {
            plugin.getLogger().warning("Could not install player-zombie BetterModel assets: " + error.getMessage());
        }
        if (copied > 0) {
            boolean reloaded = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bettermodel reload");
            plugin.getLogger().info("Installed " + copied + " player-zombie model asset(s); BetterModel reload command "
                    + (reloaded ? "was dispatched." : "was not accepted. Run /bettermodel reload manually."));
        }
    }

    private void loadRenderers() {
        if (!Bukkit.getPluginManager().isPluginEnabled("BetterModel")) return;
        try {
            renderers.put(PlayerZombieRules.Variant.NORMAL, BetterModel.modelOrNull("deadstreets_player_zombie"));
            renderers.put(PlayerZombieRules.Variant.CRAWLER, BetterModel.modelOrNull("deadstreets_player_crawler"));
            renderers.put(PlayerZombieRules.Variant.HULK, BetterModel.modelOrNull("deadstreets_player_hulk"));
            renderers.put(PlayerZombieRules.Variant.POPPER, BetterModel.modelOrNull("deadstreets_player_popper"));
            for (PlayerZombieRules.Variant variant : PlayerZombieRules.Variant.values()) {
                if (renderers.get(variant) == null)
                    warnMissingModel(variant.modelId());
            }
        } catch (RuntimeException | LinkageError error) {
            warnBetterModel("BetterModel API could not load player-zombie renderers: " + error.getMessage());
        }
    }

    void attach(Zombie zombie) {
        if (stopping || !isPlayerZombie(zombie) || zombie.isDead() || !zombie.isValid()) return;
        PlayerZombieRules.Variant variant = variantOf(zombie);
        if (variant == null) return;
        ModelRenderer renderer = renderers.get(variant);
        if (renderer == null) return;

        ActiveModel previous = active.get(zombie.getUniqueId());
        if (previous != null && !previous.tracker.isClosed()) return;
        if (previous != null) dispose(previous);

        try {
            EntityTracker tracker = renderer.getOrCreate(BukkitAdapter.adapt(zombie),
                    profileFor(zombie), TrackerModifier.DEFAULT);
            tracker.hideOption(EntityHideOption.DEFAULT);
            ActiveModel state = new ActiveModel(zombie, variant, tracker);
            active.put(zombie.getUniqueId(), state);
            updateMotion(zombie.getUniqueId(), state);
            state.motionTask = Bukkit.getScheduler().runTaskTimer(plugin,
                    () -> updateMotion(zombie.getUniqueId(), state), 4L, 4L);
        } catch (RuntimeException | LinkageError error) {
            warnMissingModel(variant.modelId() + " skin attachment failed: " + error.getMessage());
        }
    }

    private ModelProfile.Uncompleted profileFor(Zombie zombie) {
        PersistentDataContainer pdc = zombie.getPersistentDataContainer();
        String idText = pdc.get(profileIdKey, PersistentDataType.STRING);
        UUID id = null;
        try { if (idText != null) id = UUID.fromString(idText); } catch (IllegalArgumentException ignored) {}
        if (id == null) id = UUID.nameUUIDFromBytes(zombie.getUniqueId().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String name = pdc.get(profileNameKey, PersistentDataType.STRING);
        if (name == null || name.isBlank()) name = "Player";
        String skinUrl = pdc.get(skinUrlKey, PersistentDataType.STRING);
        String capeUrl = pdc.get(capeUrlKey, PersistentDataType.STRING);
        String raw = pdc.get(rawTexturesKey, PersistentDataType.STRING);
        Byte slimByte = pdc.get(slimKey, PersistentDataType.BYTE);
        boolean slim = slimByte != null && slimByte == (byte) 1;
        if (skinUrl == null && (raw == null || raw.isBlank())) return ModelProfile.of(id);
        try {
            URI skin = skinUrl == null ? null : URI.create(skinUrl);
            URI cape = capeUrl == null ? null : URI.create(capeUrl);
            ModelProfile completed = ModelProfile.of(new ModelProfileInfo(id, name),
                    new ModelProfileSkin(skin, cape, slim, raw == null ? "" : raw));
            return completed.asUncompleted();
        } catch (IllegalArgumentException invalidUri) {
            plugin.getLogger().warning("Stored skin profile for " + name + " is invalid; resolving from UUID instead.");
            return ModelProfile.of(id);
        }
    }

    private void updateMotion(UUID id, ActiveModel state) {
        if (!state.zombie.isValid() || state.zombie.isDead() || state.tracker.isClosed()) {
            active.remove(id);
            dispose(state);
            return;
        }
        var velocity = state.zombie.getVelocity();
        boolean moving = state.zombie.isOnGround()
                && velocity.getX() * velocity.getX() + velocity.getZ() * velocity.getZ() > WALK_SPEED_SQUARED;
        if (state.attacking) return;

        String desired = switch (state.variant) {
            case CRAWLER -> moving ? "crawl" : null;
            case HULK -> moving ? "heavy_walk" : null;
            case POPPER -> moving ? "walk" : "idle";
            case NORMAL -> moving ? "walk" : null;
        };
        if (java.util.Objects.equals(desired, state.currentAnimation)) return;
        if (state.currentAnimation != null) state.tracker.stopAnimation(state.currentAnimation);
        state.currentAnimation = null;
        if (desired != null && state.tracker.animate(desired)) state.currentAnimation = desired;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerZombieAttack(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Zombie zombie) || event.getFinalDamage() <= 0.0
                || !isPlayerZombie(zombie) || variantOf(zombie) != PlayerZombieRules.Variant.POPPER) return;
        ActiveModel state = active.get(zombie.getUniqueId());
        if (state == null || state.tracker.isClosed() || state.attacking) return;
        long tick = Bukkit.getCurrentTick();
        if (state.lastAttackTick != Long.MIN_VALUE && tick - state.lastAttackTick < 8) return;
        state.lastAttackTick = tick;
        state.attacking = true;
        if (state.currentAnimation != null) state.tracker.stopAnimation(state.currentAnimation);
        state.currentAnimation = null;
        boolean started = state.tracker.animate("attack",
                new AnimationModifier(0, 0, AnimationIterator.Type.PLAY_ONCE),
                () -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (state.tracker.isClosed()) return;
                    state.attacking = false;
                    updateMotion(zombie.getUniqueId(), state);
                }));
        if (!started) {
            state.attacking = false;
            updateMotion(zombie.getUniqueId(), state);
        }
    }

    boolean playPopperDeathAnimation(Zombie zombie, Location origin, Runnable completed) {
        if (variantOf(zombie) != PlayerZombieRules.Variant.POPPER || origin == null || origin.getWorld() == null)
            return false;
        detach(zombie);
        ModelRenderer renderer = renderers.get(PlayerZombieRules.Variant.POPPER);
        if (renderer == null) return false;
        DummyTracker tracker = null;
        try {
            tracker = renderer.create(BukkitAdapter.adapt(origin.clone()), profileFor(zombie), TrackerModifier.DEFAULT);
            int viewers = 0;
            for (Player player : origin.getWorld().getPlayers()) {
                if (player.getLocation().distanceSquared(origin) > VIEW_DISTANCE_SQUARED) continue;
                tracker.spawn(BukkitAdapter.adapt(player));
                viewers++;
            }
            if (viewers == 0 || tracker.playerCount() == 0) {
                tracker.close();
                return false;
            }
            DummyTracker deathTracker = tracker;
            AtomicBoolean finished = new AtomicBoolean();
            boolean started = deathTracker.animate("death",
                    new AnimationModifier(0, 0, AnimationIterator.Type.PLAY_ONCE),
                    () -> finishDeath(deathTracker, finished, completed));
            if (!started) {
                deathTracker.close();
                return false;
            }
            Bukkit.getScheduler().runTaskLater(plugin,
                    () -> finishDeath(deathTracker, finished, completed), 40L);
            return true;
        } catch (RuntimeException | LinkageError error) {
            if (tracker != null && !tracker.isClosed()) tracker.close();
            plugin.getLogger().warning("Could not play player-Popper death animation: " + error.getMessage());
            return false;
        }
    }

    private void finishDeath(DummyTracker tracker, AtomicBoolean finished, Runnable completed) {
        if (!finished.compareAndSet(false, true)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                completed.run();
            } finally {
                if (!tracker.isClosed()) tracker.close();
            }
        });
    }

    void detach(Zombie zombie) {
        if (zombie == null) return;
        ActiveModel state = active.remove(zombie.getUniqueId());
        if (state != null) dispose(state);
    }

    void onZombieDeath(Zombie zombie) {
        if (isPlayerZombie(zombie)) detach(zombie);
    }

    void shutdown() {
        stopping = true;
        for (ActiveModel state : active.values()) dispose(state);
        active.clear();
        HandlerList.unregisterAll(this);
    }

    private static void dispose(ActiveModel state) {
        if (state.motionTask != null) {
            state.motionTask.cancel();
            state.motionTask = null;
        }
        if (!state.tracker.isClosed()) state.tracker.close();
    }

    private void warnBetterModel(String message) {
        if (warnedBetterModel) return;
        warnedBetterModel = true;
        plugin.getLogger().warning(message);
    }

    private void warnMissingModel(String key) {
        if (missingModelWarnings.add(key))
            plugin.getLogger().warning("Player-zombie model unavailable (" + key + "). The corresponding mob will retain its native zombie appearance.");
    }
}
