package dev.deadstreets.paper;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers BetterModel, QualityArmory, and MTVehicles as sources in one
 * ResourcePackManager merge. RSPM is the sole owner of player delivery:
 * this bridge never sends or re-sends the merged pack itself.
 */
final class ResourcePackStackBridge {
    private static final UUID RSPM_PACK_ID =
            UUID.fromString("a1b2c3d4-e5f6-4a5b-8c9d-0e1f2a3b4c5d");
    private static final UUID BLOOD_MOON_PACK_ID =
            UUID.fromString("7c95a6b4-1f2d-4c3b-9a10-6d5e2f8b4c71");
    private static final UUID DIRECT_FALLBACK_PACK_ID =
            UUID.fromString("c2aa413d-7777-4eaf-9ca0-bfe84b7d0029");

    private final DeadStreetsPlugin plugin;
    private final Set<UUID> scheduledPlayers = ConcurrentHashMap.newKeySet();
    private volatile String registeredSignature;

    ResourcePackStackBridge(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        disableQualityArmoryStandaloneDelivery();
        disableLostLootzStandaloneMtvDelivery();
    }

    void schedule(Player player) {
        if (player == null || !player.isOnline() || !scheduledPlayers.add(player.getUniqueId())) return;
        // Register the merged inputs once. RSPM's own join delivery is the
        // only permitted player-facing send; no status-event reassertion is used.
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            scheduledPlayers.remove(player.getUniqueId());
            if (player.isOnline()) registerMergedInputs(player);
        }, 20L);
    }

    private void registerMergedInputs(Player player) {
        if (!plugin.getConfig().getBoolean("models.bettermodel.resource-pack.enabled", true)) return;
        String modelUrl = plugin.getConfig().getString("models.bettermodel.resource-pack.url", "").trim();
        if (!isHttps(modelUrl)) {
            plugin.getLogger().severe("BetterModel merged-pack registration aborted: configured model-pack URL is not HTTPS.");
            return;
        }

        Plugin rspm = Bukkit.getPluginManager().getPlugin("ResourcePackManager");
        boolean qaEnabled = Bukkit.getPluginManager().isPluginEnabled("QualityArmory");
        boolean mtvEnabled = Bukkit.getPluginManager().isPluginEnabled("MTVehicles");
        if (rspm == null || !rspm.isEnabled()) {
            if (qaEnabled || mtvEnabled) {
                plugin.getLogger().severe("QualityArmory and/or MTVehicles is enabled, but ResourcePackManager is unavailable; refusing a partial standalone pack because the three-way merge cannot be guaranteed.");
                return;
            }
            sendStandaloneFallback(player, modelUrl);
            return;
        }

        String mtvUrl = null;
        if (mtvEnabled) {
            mtvUrl = resolveMtvPackUrl();
            if (!isHttps(mtvUrl)) {
                plugin.getLogger().severe("MTVehicles is enabled, but its active pack URL could not be read from plugins/LOSTLootz/config.yml at resourcePacks.mtvehicles.url; refusing to publish an incomplete merge.");
                return;
            }
        }

        String qualityArmoryUrl = null;
        if (qaEnabled) {
            qualityArmoryUrl = resolveQualityArmoryPack(player);
            if (!isHttps(qualityArmoryUrl)) {
                plugin.getLogger().severe("Could not resolve QualityArmory's active resource-pack URL; the Dead Streets pack was not sent separately because that would replace QualityArmory's item atlas.");
                return;
            }
        }

        String signature = modelUrl + "\n" + (qualityArmoryUrl == null ? "" : qualityArmoryUrl)
                + "\n" + (mtvUrl == null ? "" : mtvUrl);
        synchronized (this) {
            if (signature.equals(registeredSignature)) {
                plugin.getLogger().fine("Resource-pack sources already registered; leaving delivery to ResourcePackManager.");
                return;
            }
            try {
                Plugin betterModel = Bukkit.getPluginManager().getPlugin("BetterModel");
                if (betterModel == null || !betterModel.isEnabled()) {
                    plugin.getLogger().severe("ResourcePackManager registration aborted: BetterModel is not enabled.");
                    return;
                }
                java.nio.file.Path liveBetterModelPack = betterModel.getDataFolder().toPath().resolve("build.zip");
                if (!java.nio.file.Files.isRegularFile(liveBetterModelPack)) {
                    plugin.getLogger().severe("ResourcePackManager registration aborted: live BetterModel build.zip is missing.");
                    return;
                }
                Class<?> api = Class.forName("com.magmaguy.resourcepackmanager.api.ResourcePackManagerAPI");
                Method registerLocal = api.getMethod("registerLocalResourcePack",
                        String.class, String.class, boolean.class, boolean.class, boolean.class, String.class);
                Method registerRemote = api.getMethod("registerRemoteResourcePack",
                        String.class, String.class, boolean.class, boolean.class, boolean.class, String.class);
                // Register the live generated archive, not a CI copy. RSPM merges
                // atlas source arrays and modern item definitions without losing QA's entries.
                registerLocal.invoke(null, "DeadStreets", "BetterModel/build.zip", false, false, true, "");
                if (qualityArmoryUrl != null) {
                    registerRemote.invoke(null, "QualityArmory", qualityArmoryUrl, false, false, true, "");
                }
                if (mtvUrl != null) {
                    registerRemote.invoke(null, "MTVehicles", mtvUrl, false, false, true, "");
                }
                // Do not call RSPM's reload API here: its reload clears the live
                // source set. The documented registration API already adds each new
                // source to the running mixer's watcher, which performs the merge.
                registeredSignature = signature;
                plugin.getLogger().info("Registered live BetterModel build.zip"
                        + (qualityArmoryUrl == null ? "" : ", QualityArmory")
                        + (mtvUrl == null ? "" : ", MTVehicles")
                        + " with ResourcePackManager. RSPM is the sole configured delivery owner; Dead Streets will not send or re-send a pack.");
            } catch (ReflectiveOperationException failure) {
                plugin.getLogger().severe("Could not register the infected model assets with ResourcePackManager: "
                        + rootMessage(failure));
            }
        }
    }

    /**
     * QualityArmory's own sender replaces the server pack stack. Disable that
     * sender while preserving its URL provider and custom items for the RSPM merge.
     * Persist the documented settings and also update the live static flags so
     * the change takes effect immediately without requiring a QA reload.
     */
    private void disableQualityArmoryStandaloneDelivery() {
        Plugin qualityArmory = Bukkit.getPluginManager().getPlugin("QualityArmory");
        if (qualityArmory == null || !qualityArmory.isEnabled()) return;
        File configFile = new File(qualityArmory.getDataFolder(), "config.yml");
        if (configFile.isFile()) {
            try {
                YamlConfiguration config = YamlConfiguration.loadConfiguration(configFile);
                boolean changed = config.getBoolean("useDefaultResourcepack", true)
                        || config.getBoolean("sendOnJoin", true);
                config.set("useDefaultResourcepack", false);
                config.set("sendOnJoin", false);
                if (changed) config.save(configFile);
            } catch (Exception failure) {
                plugin.getLogger().warning("Could not persist QualityArmory standalone-pack disable settings: "
                        + failure.getMessage());
            }
        }
        try {
            Class<?> qaMain = Class.forName("me.zombie_striker.qg.QAMain");
            qaMain.getField("shouldSend").setBoolean(null, false);
            qaMain.getField("sendOnJoin").setBoolean(null, false);
            plugin.getLogger().info("Disabled QualityArmory's independent resource-pack sender; its pack URL remains registered as an RSPM merge source.");
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().warning("Could not disable QualityArmory's live standalone sender; verify useDefaultResourcepack=false and sendOnJoin=false in its config.yml. RSPM registration will continue, but a single client pack is not guaranteed.");
        }
    }

    /**
     * LOSTLootz's resourcePacks.mtvehicles.enabled flag controls its separate
     * additive MTVehicles pack delivery. Turn only that sender off; preserve the
     * URL so the same ZIP remains registered as an RSPM merge source.
     */
    private void disableLostLootzStandaloneMtvDelivery() {
        Plugin lostLootz = Bukkit.getPluginManager().getPlugin("LOSTLootz");
        if (lostLootz == null || !lostLootz.isEnabled()) return;
        File configFile = new File(lostLootz.getDataFolder(), "config.yml");
        if (!configFile.isFile()) {
            plugin.getLogger().warning("LOSTLootz config.yml is missing; cannot disable its standalone MTVehicles pack sender.");
            return;
        }
        try {
            YamlConfiguration config = YamlConfiguration.loadConfiguration(configFile);
            boolean wasEnabled = config.getBoolean("resourcePacks.mtvehicles.enabled", false);
            config.set("resourcePacks.mtvehicles.enabled", false);
            if (wasEnabled) {
                config.save(configFile);
                lostLootz.reloadConfig();
            }
            plugin.getLogger().info("Disabled LOSTLootz standalone MTVehicles pack delivery while preserving resourcePacks.mtvehicles.url for the RSPM merge.");
        } catch (Exception failure) {
            plugin.getLogger().warning("Could not disable LOSTLootz standalone MTVehicles pack delivery: "
                    + failure.getMessage());
        }
    }

    /**
     * LOSTLootz owns the configured MTVehicles vendor URL and validates that ZIP
     * before its own delivery. Read that same active URL so RSPM merges precisely
     * the vehicle pack configured on this server instead of guessing a CDN path.
     */
    private String resolveMtvPackUrl() {
        Plugin lostLootz = Bukkit.getPluginManager().getPlugin("LOSTLootz");
        if (lostLootz == null || !lostLootz.isEnabled()) {
            plugin.getLogger().severe("MTVehicles is enabled but LOSTLootz is unavailable; cannot resolve the active MTVehicles resource-pack URL.");
            return null;
        }
        File configFile = new File(lostLootz.getDataFolder(), "config.yml");
        if (!configFile.isFile()) {
            plugin.getLogger().severe("LOSTLootz config.yml is missing; cannot resolve resourcePacks.mtvehicles.url.");
            return null;
        }
        try {
            String url = YamlConfiguration.loadConfiguration(configFile)
                    .getString("resourcePacks.mtvehicles.url", "");
            return url == null ? null : url.trim();
        } catch (RuntimeException failure) {
            plugin.getLogger().severe("Could not read the MTVehicles resource-pack URL from LOSTLootz config.yml: "
                    + failure.getMessage());
            return null;
        }
    }

    private String resolveQualityArmoryPack(Player player) {
        try {
            Class<?> items = Class.forName("me.zombie_striker.customitemmanager.CustomItemManager");
            Object value = items.getMethod("getResourcepack", Player.class).invoke(null, player);
            return value instanceof String url ? url.trim() : null;
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().severe("QualityArmory is enabled, but its active player-version pack URL could not be read: "
                    + rootMessage(failure));
            return null;
        }
    }

    private void sendStandaloneFallback(Player player, String url) {
        try {
            player.addResourcePack(DIRECT_FALLBACK_PACK_ID, url, null,
                    "Dead Streets infected models", false);
            plugin.getLogger().warning("ResourcePackManager is absent; sent the standalone Dead Streets pack. "
                    + "This fallback is only safe when no other plugin replaces the item atlas.");
        } catch (RuntimeException failure) {
            plugin.getLogger().severe("Could not request the standalone Dead Streets pack: " + failure.getMessage());
        }
    }

    static boolean isMergedPack(UUID id) {
        return RSPM_PACK_ID.equals(id);
    }

    static boolean isDirectFallbackPack(UUID id) {
        return DIRECT_FALLBACK_PACK_ID.equals(id);
    }

    static boolean isMoonPack(UUID id) {
        return BLOOD_MOON_PACK_ID.equals(id);
    }

    private static boolean isHttps(String value) {
        return value != null && value.startsWith("https://");
    }

    private static String rootMessage(ReflectiveOperationException failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
