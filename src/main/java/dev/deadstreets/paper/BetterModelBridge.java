package dev.deadstreets.paper;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Optional BetterModel 3.x bridge. Reflection keeps Paper-only CI and fallback servers loadable. */
final class BetterModelBridge {
    private final DeadStreetsPlugin plugin;
    private final Map<UUID, Object> trackers = new HashMap<>();
    private boolean warnedMissing;
    private boolean warnedApi;
    private boolean packReady;
    private final BetterModelPackHook packHook;
    private final java.util.Set<UUID> packLoadedPlayers = new java.util.HashSet<>();
    private final ResourcePackStackBridge resourcePackStack;

    BetterModelBridge(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.packHook = new BetterModelPackHook(plugin);
        this.resourcePackStack = new ResourcePackStackBridge(plugin);
    }

    void installAssetsAndReload() {
        if (!plugin.getConfig().getBoolean("models.bettermodel.enabled", true)) return;
        Plugin dependency = Bukkit.getPluginManager().getPlugin("BetterModel");
        if (dependency == null || !dependency.isEnabled()) {
            warnMissing("BetterModel is not installed/enabled; special infected will use their vanilla fallback appearance.");
            return;
        }
        try {
            packHook.register();
            Path models = dependency.getDataFolder().toPath().resolve("models");
            Files.createDirectories(models);
            copyIfDifferent("bettermodel/models/deadstreets_crawler.bbmodel", models.resolve("deadstreets_crawler.bbmodel"));
            copyIfDifferent("bettermodel/models/deadstreets_hulk.bbmodel", models.resolve("deadstreets_hulk.bbmodel"));
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!Bukkit.getPluginManager().isPluginEnabled("BetterModel")) return;
                boolean firstReload = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bettermodel reload");
                if (!firstReload) plugin.getLogger().warning("Could not dispatch initial BetterModel reload.");
                // The first reload imports our Blockbench files. The second reload hook
                // can then rewrite the generated item models before BetterModel zips them.
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (!assetsLoaded()) {
                        plugin.getLogger().severe("BetterModel did not register both Dead Streets model keys after initial reload.");
                        return;
                    }
                    boolean secondReload = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bettermodel reload");
                    if (!secondReload) plugin.getLogger().warning("Could not dispatch BetterModel pack-injection reload.");
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        try {
                            String report = packHook.auditGeneratedPack(dependency.getDataFolder().toPath().resolve("build.zip"));
                            packReady = true;
                            plugin.getLogger().info("BetterModel integrated texture-pack audit passed: " + report);
                            if (Boolean.getBoolean("deadstreets.bettermodel-smoke")) {
                                plugin.runHulkActionSmokeTest();
                                plugin.runCrawlerActionSmokeTest();
                                plugin.getLogger().info("BetterModel integrated pack smoke test passed: " + report);
                            }
                            plugin.getLogger().info("BetterModel model assets and the bundled vanilla adult-zombie base skin are integrated; Crawler/Hulk geometry and animations remain custom.");
                            for (Player online : Bukkit.getOnlinePlayers()) resourcePackStack.schedule(online);
                        } catch (IOException failure) {
                            plugin.getLogger().severe("BetterModel integrated pack audit failed: " + failure.getMessage());
                        }
                        plugin.refreshLoadedZombies();
                    }, 120L);
                }, 100L);
            }, 20L);
            plugin.getLogger().info("Installed Dead Streets Blockbench assets and registered BetterModel's native pack injection hook.");
        } catch (IOException | ReflectiveOperationException failure) {
            plugin.getLogger().severe("Could not initialize BetterModel integration: " + failure.getMessage());
        }
    }

    private void copyIfDifferent(String resource, Path destination) throws IOException {
        try (InputStream in = plugin.getResource(resource)) {
            if (in == null) throw new IOException("Missing embedded asset " + resource);
            byte[] incoming = in.readAllBytes();
            if (Files.exists(destination) && java.util.Arrays.equals(Files.readAllBytes(destination), incoming)) return;
            Files.createDirectories(destination.getParent());
            Files.copy(new java.io.ByteArrayInputStream(incoming), destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    boolean assetsLoaded() {
        try {
            Class<?> api = Class.forName("kr.toxicity.model.api.BetterModel");
            Object keys = api.getMethod("modelKeys").invoke(null);
            return keys instanceof java.util.Set<?> set
                    && set.contains("deadstreets_crawler") && set.contains("deadstreets_hulk");
        } catch (ReflectiveOperationException failure) {
            return false;
        }
    }

    boolean attach(Zombie zombie, String modelName, String animation) {
        if (!plugin.getConfig().getBoolean("models.bettermodel.enabled", true)) return false;
        Object existing = trackers.get(zombie.getUniqueId());
        if (existing != null) {
            try {
                if (Boolean.TRUE.equals(existing.getClass().getMethod("isClosed").invoke(existing))) {
                    trackers.remove(zombie.getUniqueId());
                    existing = null;
                }
            } catch (ReflectiveOperationException ignored) {}
            if (existing != null) {
                showToCurrentViewers(existing, zombie);
                return true;
            }
        }
        try {
            Class<?> api = Class.forName("kr.toxicity.model.api.BetterModel");
            Object result = api.getMethod("model", String.class).invoke(null, modelName);
            if (!(result instanceof Optional<?> optional) || optional.isEmpty()) return false;
            Object renderer = optional.get();
            Class<?> adapterClass = Class.forName("kr.toxicity.model.api.bukkit.platform.BukkitAdapter");
            Method adapt = null;
            for (Method candidate : adapterClass.getMethods()) {
                if (candidate.getName().equals("adapt") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0].isAssignableFrom(zombie.getClass())) {
                    adapt = candidate;
                    break;
                }
            }
            if (adapt == null) throw new NoSuchMethodException("BukkitAdapter.adapt(LivingEntity)");
            Object platformEntity = adapt.invoke(null, zombie);
            Method getOrCreate = null;
            for (Method candidate : renderer.getClass().getMethods()) {
                if (candidate.getName().equals("getOrCreate") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0].isInstance(platformEntity)) {
                    getOrCreate = candidate;
                    break;
                }
            }
            if (getOrCreate == null) throw new NoSuchMethodException("ModelRenderer.getOrCreate(PlatformEntity)");
            Object tracker = getOrCreate.invoke(renderer, platformEntity);
            try {
                Class<?> scalerClass = Class.forName("kr.toxicity.model.api.tracker.ModelScaler");
                Object entityScaler = scalerClass.getMethod("entity").invoke(null);
                tracker.getClass().getMethod("scaler", scalerClass).invoke(tracker, entityScaler);
            } catch (ReflectiveOperationException ignored) {
                // Older BetterModel API builds may not expose entity scaling.
            }
            if (animation != null && !animation.isBlank()) {
                try { tracker.getClass().getMethod("animate", String.class).invoke(tracker, animation); }
                catch (ReflectiveOperationException missingAnimation) {
                    plugin.getLogger().warning("BetterModel asset '" + modelName + "' loaded but animation '" + animation + "' could not be started.");
                }
            }
            trackers.put(zombie.getUniqueId(), tracker);
            // BetterModel's own EntityHideOption hides the vanilla body. Do not call
            // Bukkit hideEntity here: the model tracker depends on the source spawn lifecycle.
            showToCurrentViewers(tracker, zombie);
            // Also retry on the next server tick, after Bukkit has completed the
            // source entity's spawn lifecycle for this tick (important for Popper offspring).
            UUID entityId = zombie.getUniqueId();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (zombie.isValid() && trackers.get(entityId) == tracker) {
                    showToCurrentViewers(tracker, zombie);
                }
            });
            return true;
        } catch (ClassNotFoundException absent) {
            if (!warnedApi) {
                warnedApi = true;
                plugin.getLogger().warning("BetterModel is enabled but its 3.x Bukkit API is unavailable; vanilla fallback remains visible.");
            }
            return false;
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().warning("BetterModel attachment failed for " + zombie.getUniqueId() + ": " + failure.getMessage());
            return false;
        }
    }

    /**
     * Starts a short one-shot animation on an already attached entity model.
     * Priority 0 deliberately matches BetterModel's built-in idle/walk/damage/jump/death
     * animations; its PriorityMap gives the newest equal-priority action precedence.
     */
    boolean playOneShot(Zombie zombie, String animation) {
        Object tracker = trackers.get(zombie.getUniqueId());
        if (tracker == null) return false;
        try {
            Class<?> modifierClass = Class.forName("kr.toxicity.model.api.animation.AnimationModifier");
            Class<?> iteratorClass = Class.forName("kr.toxicity.model.api.animation.AnimationIterator$Type");
            @SuppressWarnings({"rawtypes", "unchecked"})
            Object playOnce = Enum.valueOf((Class<? extends Enum>) iteratorClass.asSubclass(Enum.class), "PLAY_ONCE");
            Object builder = modifierClass.getMethod("builder").invoke(null);
            builder.getClass().getMethod("type", iteratorClass).invoke(builder, playOnce);
            builder.getClass().getMethod("priority", int.class).invoke(builder, 0);
            builder.getClass().getMethod("start", int.class).invoke(builder, 2);
            builder.getClass().getMethod("end", int.class).invoke(builder, 2);
            Object modifier = builder.getClass().getMethod("build").invoke(builder);
            Method animate = tracker.getClass().getMethod("animate", String.class, modifierClass);
            return Boolean.TRUE.equals(animate.invoke(tracker, animation, modifier));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            plugin.getLogger().warning("Could not play infected animation '" + animation + "': " + failure.getMessage());
            return false;
        }
    }


    /**
     * Hide missing limb groups and reveal their matching bone spur on this entity's individual
     * tracker. The shared Blockbench model/resource pack remains the same for every Crawler.
     */
    boolean configureCrawlerLimbs(Zombie zombie, int missingMask) {
        Object tracker = trackers.get(zombie.getUniqueId());
        if (tracker == null) return false;
        int mask = dev.deadstreets.core.CrawlerLimbLoss.sanitize(missingMask);
        try {
            Method forceUpdate = tracker.getClass().getMethod("forceUpdate", boolean.class);
            Predicate<Object> allBones = ignored -> true;
            String[][] pairs = {
                    {"arm_left", "bone_arm_left"},
                    {"arm_right", "bone_arm_right"},
                    {"leg_left", "bone_leg_left"},
                    {"leg_right", "bone_leg_right"}
            };
            int[] bits = {
                    dev.deadstreets.core.CrawlerLimbLoss.ARM_LEFT,
                    dev.deadstreets.core.CrawlerLimbLoss.ARM_RIGHT,
                    dev.deadstreets.core.CrawlerLimbLoss.LEG_LEFT,
                    dev.deadstreets.core.CrawlerLimbLoss.LEG_RIGHT
            };
            for (int i = 0; i < pairs.length; i++) {
                boolean missing = (mask & bits[i]) != 0;
                if (!setCrawlerBoneVisible(tracker, allBones, pairs[i][0], !missing)
                        || !setCrawlerBoneVisible(tracker, allBones, pairs[i][1], missing)) {
                    throw new IllegalStateException("BetterModel did not expose the limb and spur groups for " + pairs[i][0]);
                }
            }
            forceUpdate.invoke(tracker, true);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            plugin.getLogger().warning("Could not apply Crawler limb-loss mask " + mask + " to "
                    + zombie.getUniqueId() + ": " + failure.getMessage());
            return false;
        }
    }

    private boolean setCrawlerBoneVisible(Object tracker, Predicate<Object> allBones,
                                           String boneName, boolean visible) throws ReflectiveOperationException {
        Object bone = tracker.getClass().getMethod("bone", String.class).invoke(tracker, boneName);
        if (bone == null) return false;
        ClassLoader loader = plugin.getClass().getClassLoader();
        Class<?> renderedBoneType = Class.forName("kr.toxicity.model.api.bone.RenderedBone", true, loader);
        Class<?> displayType = Class.forName("kr.toxicity.model.api.nms.ModelDisplay", true, loader);
        Method apply = renderedBoneType.getMethod("applyAtDisplay", Predicate.class, Consumer.class);
        Method invisible = displayType.getMethod("invisible", boolean.class);
        Consumer<Object> visibility = display -> {
            try {
                invisible.invoke(display, !visible);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("BetterModel ModelDisplay visibility call failed", failure);
            }
        };
        return Boolean.TRUE.equals(apply.invoke(bone, allBones, visibility));
    }

    void forgetEntity(Zombie zombie) {
        // BetterModel owns death/unload animation and closes its tracker; only discard our handle.
        trackers.remove(zombie.getUniqueId());
    }

    void forgetChunk(org.bukkit.Chunk chunk) {
        for (org.bukkit.entity.Entity entity : chunk.getEntities()) {
            if (entity instanceof Zombie zombie) forgetEntity(zombie);
        }
    }

    void refreshPlayer(Player player) {
        if (!player.isOnline()) return;
        for (Map.Entry<UUID, Object> entry : trackers.entrySet()) {
            var entity = Bukkit.getEntity(entry.getKey());
            if (entity instanceof Zombie zombie && zombie.isValid() && zombie.getWorld().equals(player.getWorld())) {
                showToPlayer(entry.getValue(), player);
            }
        }
    }

    void onPlayerJoin(Player player) {
        if (!packReady || !plugin.getConfig().getBoolean("models.bettermodel.resource-pack.enabled", true)) return;
        resourcePackStack.schedule(player);
    }

    void handleResourcePackStatus(PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        UUID packId = event.getID();
        String source = ResourcePackStackBridge.isMergedPack(packId) ? "RSPM_MERGED"
                : ResourcePackStackBridge.isDirectFallbackPack(packId) ? "DEAD_STREETS_FALLBACK"
                : ResourcePackStackBridge.isMoonPack(packId) ? "BLOOD_MOON" : "EXTERNAL_PLUGIN_OR_SERVER";
        plugin.getLogger().info("[ResourcePackTrace] player=" + player.getName()
                + " packId=" + packId + " status=" + event.getStatus() + " source=" + source);
        if (ResourcePackStackBridge.isMergedPack(packId) || ResourcePackStackBridge.isDirectFallbackPack(packId)) {
            switch (event.getStatus()) {
                case SUCCESSFULLY_LOADED -> {
                    packLoadedPlayers.add(player.getUniqueId());
                    plugin.getLogger().info("Player " + player.getName()
                            + " successfully loaded the resource pack containing Dead Streets models.");
                    refreshPlayer(player);
                }
                case DECLINED, FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD, DISCARDED -> {
                    if (packLoadedPlayers.remove(player.getUniqueId())) {
                        for (Object tracker : trackers.values()) hideFromPlayer(tracker, player);
                    }
                }
                default -> { }
            }
            return;
        }
        // The Blood Moon pack is additive and intentionally independent. Do not
        // put the merged base pack above it, or its temporary sky textures could be hidden.
        if (ResourcePackStackBridge.isMoonPack(packId)) return;

        // External pack status is diagnostic only. Never resend the merged pack
        // in response: that creates a pack-reload feedback loop. RSPM owns delivery.
    }

    // Pack status belongs to a connection, not a UUID; clear it on reconnect.
    void forgetPackPlayer(UUID playerId) {
        packLoadedPlayers.remove(playerId);
    }

    private void showToCurrentViewers(Object tracker, Zombie zombie) {
        for (Player player : zombie.getWorld().getPlayers()) showToPlayer(tracker, player);
    }

    private void showToPlayer(Object tracker, Player player) {
        if (!packLoadedPlayers.contains(player.getUniqueId())) return;
        try {
            Class<?> adapterClass = Class.forName("kr.toxicity.model.api.bukkit.platform.BukkitAdapter");
            Method adaptPlayer = null;
            for (Method candidate : adapterClass.getMethods()) {
                if (candidate.getName().equals("adapt") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0] == Player.class) {
                    adaptPlayer = candidate;
                    break;
                }
            }
            if (adaptPlayer == null) throw new NoSuchMethodException("BukkitAdapter.adapt(Player)");
            Object platformPlayer = adaptPlayer.invoke(null, player);
            Method show = null;
            for (Method candidate : tracker.getClass().getMethods()) {
                if (candidate.getName().equals("show") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0].isInstance(platformPlayer)) {
                    show = candidate;
                    break;
                }
            }
            if (show == null) throw new NoSuchMethodException("Tracker.show(PlatformPlayer)");
            Object result = show.invoke(tracker, platformPlayer);
            // Tracker.show() is an unhide operation. false means this viewer was
            // not hidden; it is not a failed initial spawn or a resource-pack error.
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().warning("Could not send BetterModel tracker to " + player.getName() + ": " + failure.getMessage());
        }
    }

    private void hideFromPlayer(Object tracker, Player player) {
        try {
            Class<?> adapterClass = Class.forName("kr.toxicity.model.api.bukkit.platform.BukkitAdapter");
            Method adaptPlayer = null;
            for (Method candidate : adapterClass.getMethods()) {
                if (candidate.getName().equals("adapt") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0] == Player.class) {
                    adaptPlayer = candidate;
                    break;
                }
            }
            if (adaptPlayer == null) throw new NoSuchMethodException("BukkitAdapter.adapt(Player)");
            Object platformPlayer = adaptPlayer.invoke(null, player);
            Method hide = null;
            for (Method candidate : tracker.getClass().getMethods()) {
                if (candidate.getName().equals("hide") && candidate.getParameterCount() == 1
                        && candidate.getParameterTypes()[0].isInstance(platformPlayer)) {
                    hide = candidate;
                    break;
                }
            }
            if (hide == null) throw new NoSuchMethodException("Tracker.hide(PlatformPlayer)");
            hide.invoke(tracker, platformPlayer);
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().warning("Could not restore vanilla infected rendering for " + player.getName()
                    + ": " + failure.getMessage());
        }
    }

    void detachAll() {
        for (Map.Entry<UUID, Object> entry : trackers.entrySet()) {
            Object tracker = entry.getValue();
            try { tracker.getClass().getMethod("close").invoke(tracker); }
            catch (ReflectiveOperationException ignored) {}
            var entity = Bukkit.getEntity(entry.getKey());
            if (entity instanceof Zombie zombie) for (Player player : Bukkit.getOnlinePlayers()) player.showEntity(plugin, zombie);
        }
        trackers.clear();
    }

    private void warnMissing(String message) {
        if (warnedMissing) return;
        warnedMissing = true;
        plugin.getLogger().warning(message);
    }
}
