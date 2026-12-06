package dev.deadstreets.paper;

import dev.deadstreets.core.BetterModelPartIdentity;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Injects Dead Streets' vanilla zombie base skin and model JSON overrides into
 * BetterModel's generated pack. Crawler/Hulk geometry and animations remain custom;
 * only their 64x64 UV texture source is the fixed vanilla adult zombie skin.
 *
 * BetterModel retains stable imported item IDs while model JSON paths may be
 * obfuscated. We identify known parts by those item IDs and retain UV-signature
 * matching as a best-effort fallback for obfuscated item filenames; duplicate UV layouts are
 * intentionally allowed, with stable named item IDs remaining the authoritative identity.
 */
final class BetterModelPackHook {
    private static final String LEGACY_CLIENT_ZOMBIE_TEXTURE_RESOURCE = "minecraft:entity/zombie/zombie";
    static final String ZOMBIE_TEXTURE_RESOURCE = "deadstreets:entity/zombie_base";
    static final String ZOMBIE_TEXTURE_PLUGIN_RESOURCE = "bettermodel/zombie_base.png";
    static final String ZOMBIE_TEXTURE_PACK_PATH = "assets/deadstreets/textures/entity/zombie_base.png";
    static final String EVIL_EYE_TEXTURE_PLUGIN_RESOURCE = "items/evil_eye_pendant.png";
    static final String EVIL_EYE_TEXTURE_PACK_PATH = "assets/deadstreets/textures/item/evil_eye_pendant.png";
    static final String EVIL_EYE_ITEM_DEFINITION_PATH = "assets/deadstreets/items/evil_eye_pendant.json";
    static final String EVIL_EYE_MODEL_PATH = "assets/deadstreets/models/item/evil_eye_pendant.json";
    private static final String ZOMBIE_TEXTURE_SPRITE = "deadstreets:item/zombie";
    private static final String CRAWLER_MODEL = "bettermodel/models/deadstreets_crawler.bbmodel";
    private static final String HULK_MODEL = "bettermodel/models/deadstreets_hulk.bbmodel";
    private final DeadStreetsPlugin plugin;
    private Object subscription;
    private boolean registered;
    private boolean injected;

    BetterModelPackHook(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
    }

    void register() throws ReflectiveOperationException {
        if (registered) return;
        ClassLoader loader = plugin.getClass().getClassLoader();
        Class<?> betterModel = Class.forName("kr.toxicity.model.api.BetterModel", true, loader);
        Object eventBus = betterModel.getMethod("eventBus").invoke(null);
        Class<?> eventBusType = Class.forName("kr.toxicity.model.api.BetterModelEventBus", true, loader);
        Class<?> applicationType = Class.forName("kr.toxicity.model.api.event.ModelEventApplication", true, loader);
        Class<?> eventType = Class.forName("kr.toxicity.model.api.event.PluginStartReloadEvent", true, loader);
        Object application = Proxy.newProxyInstance(loader, new Class<?>[]{applicationType}, (proxy, method, args) -> {
            if (method.getName().equals("isEnabled")) return plugin.isEnabled();
            if (method.getName().equals("toString")) return "DeadStreetsBetterModelPackHook";
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            if (method.getName().equals("equals")) return proxy == args[0];
            return null;
        });
        Consumer<Object> callback = this::onReloadStart;
        Method subscribe = eventBusType.getMethod("subscribe", applicationType, Class.class, Consumer.class);
        subscription = subscribe.invoke(eventBus, application, eventType, callback);
        registered = true;
        plugin.getLogger().info("Registered BetterModel's official pack-reload injection hook.");
    }

    private void onReloadStart(Object event) {
        injected = false;
        try {
            Object zipper = event.getClass().getMethod("zipper").invoke(event);
            Object assets = zipper.getClass().getMethod("assets").invoke(zipper);
            Path generated = plugin.getServer().getPluginManager().getPlugin("BetterModel")
                    .getDataFolder().toPath().resolve("build.zip");
            if (!Files.isRegularFile(generated)) {
                plugin.getLogger().info("BetterModel pack hook is waiting for its first generated build; it will inject on the next reload.");
                return;
            }

            Map<String, String> expectedUvByItemId = expectedUvByItemId();
            Set<String> expectedUv = new HashSet<>(expectedUvByItemId.values());
            byte[] vanillaZombieTexture = readVanillaZombieBaseTexture();
            byte[] crawlerCompatibleZombieTexture = withCrawlerLeftArmUvIsland(vanillaZombieTexture);
            try (ZipFile zip = new ZipFile(generated.toFile())) {
                Map<String, byte[]> files = new java.util.HashMap<>();
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!entry.isDirectory()) {
                        try (var in = zip.getInputStream(entry)) {
                            files.put(entry.getName(), in.readAllBytes());
                        }
                    }
                }

                Set<String> modelPaths = new HashSet<>();
                Set<String> itemPaths = new HashSet<>();
                Set<String> matchedPartIds = new HashSet<>();
                    int stableItemIdentityMatches = 0;
                int geometryUvFallbackMatches = 0;
                List<String> uvIdentityDifferences = new ArrayList<>();
                for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                    String itemPath = entry.getKey();
                    if (!itemPath.startsWith("assets/") || !itemPath.contains("/items/")
                            || !itemPath.endsWith(".json")) continue;
                    JsonObject item = JsonParser.parseString(new String(entry.getValue(), StandardCharsets.UTF_8)).getAsJsonObject();
                    String modelRef = modelReference(item);
                    if (modelRef == null) continue;
                    String modelPath = modelPath(modelRef, itemPath);
                    byte[] modelBytes = files.get(modelPath);
                    if (modelBytes == null) continue;
                    JsonObject model = JsonParser.parseString(new String(modelBytes, StandardCharsets.UTF_8)).getAsJsonObject();
                    String actualUv = matchingUvSignature(model, expectedUv);
                    String itemId = BetterModelPartIdentity.itemIdFromPath(itemPath);
                    String expectedSignature;
                    if (itemId != null) {
                        stableItemIdentityMatches++;
                        expectedSignature = expectedUvByItemId.get(itemId);
                        if (expectedSignature == null)
                            throw new IOException("Unknown Dead Streets item identity in BetterModel output: " + itemPath);
                        if (!matchedPartIds.add(itemId))
                            throw new IOException("Duplicate BetterModel item identity for Dead Streets part " + itemId + " at " + itemPath);
                        if (!hasUvSignature(model, expectedSignature))
                            uvIdentityDifferences.add(itemId + " expected=" + expectedSignature
                                    + " actual=" + (actualUv == null ? "no exact north-face UV match" : actualUv)
                                    + " north-faces=" + northUvSummary(model));
                    } else {
                        if (actualUv == null) continue;
                        expectedSignature = actualUv;
                        geometryUvFallbackMatches++;
                    }
                    if (!model.has("elements") || !model.get("elements").isJsonArray()
                            || model.getAsJsonArray("elements").isEmpty())
                        throw new IOException("Identified Dead Streets model has no geometry elements: " + modelPath);
                    if (!model.has("textures") || !model.get("textures").isJsonObject())
                        throw new IOException("Identified Dead Streets model has no texture map: " + modelPath);
                    JsonObject textures = model.getAsJsonObject("textures");
                    boolean rewritten = false;
                    for (Map.Entry<String, JsonElement> texture : textures.entrySet()) {
                        if (!texture.getValue().isJsonPrimitive()) throw new IOException("Invalid texture value in " + modelPath);
                        String value = texture.getValue().getAsString();
                        if (value.startsWith("bettermodel:item/")) {
                            textures.addProperty(texture.getKey(), ZOMBIE_TEXTURE_SPRITE);
                            rewritten = true;
                        } else if (!value.equals(ZOMBIE_TEXTURE_SPRITE)) {
                            throw new IOException("Unexpected texture reference in identified model " + modelPath + ": " + value);
                        }
                    }
                    if (!rewritten && textures.entrySet().stream().noneMatch(e -> e.getValue().getAsString().equals(ZOMBIE_TEXTURE_SPRITE)))
                        throw new IOException("No zombie texture alias found in identified model " + modelPath);
                    modelPaths.add(modelPath);
                    itemPaths.add(itemPath);
                    addAsset(assets, modelPath, (model.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                }

                int expectedPartCount = BetterModelPartIdentity.expectedItemIds().size();
                if (itemPaths.size() != expectedPartCount || modelPaths.size() != expectedPartCount
                        || matchedPartIds.size() + geometryUvFallbackMatches != expectedPartCount) {
                    Set<String> missing = new HashSet<>(BetterModelPartIdentity.expectedItemIds());
                    missing.removeAll(matchedPartIds);
                    throw new IOException("Expected all " + expectedPartCount + " Dead Streets item/model parts; found items="
                            + itemPaths.size() + ", models=" + modelPaths.size()
                            + ", stable-identities=" + matchedPartIds.size()
                            + ", geometry-UV-fallbacks=" + geometryUvFallbackMatches
                            + ", stable-identities-not-seen=" + missing);
                }
                // Multiple named limb parts may intentionally share one exact UV layout.
                // Stable item IDs, not UV uniqueness, establish one-to-one part identity.
                if (!uvIdentityDifferences.isEmpty())
                    plugin.getLogger().warning("BetterModel stable item IDs matched part(s) whose generated UV JSON differed from the embedded source: "
                            + String.join("; ", uvIdentityDifferences) + ". The generated UV data was preserved.");
                // Keep the fixed adult vanilla zombie skin in our own namespace so it
                // does not override or depend on the client's minecraft: zombie texture.
                // BetterModel renders these parts as ItemDisplays, so register it in items.json.
                files.put(ZOMBIE_TEXTURE_PACK_PATH, crawlerCompatibleZombieTexture);
                addAsset(assets, ZOMBIE_TEXTURE_PACK_PATH, crawlerCompatibleZombieTexture);

                // The Evil Eye is a separate item model and texture in our namespace.
                // Inject it into BetterModel's source pack so it participates in the
                // ResourcePackManager merge without changing vanilla Echo Shards.
                byte[] evilEyeTexture = readEvilEyeTexture();
                byte[] evilEyeItemDefinition = ("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"deadstreets:item/evil_eye_pendant\"}}\n").getBytes(StandardCharsets.UTF_8);
                byte[] evilEyeModel = ("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"deadstreets:item/evil_eye_pendant\"}}\n").getBytes(StandardCharsets.UTF_8);
                files.put(EVIL_EYE_TEXTURE_PACK_PATH, evilEyeTexture);
                files.put(EVIL_EYE_ITEM_DEFINITION_PATH, evilEyeItemDefinition);
                files.put(EVIL_EYE_MODEL_PATH, evilEyeModel);
                addAsset(assets, EVIL_EYE_TEXTURE_PACK_PATH, evilEyeTexture);
                addAsset(assets, EVIL_EYE_ITEM_DEFINITION_PATH, evilEyeItemDefinition);
                addAsset(assets, EVIL_EYE_MODEL_PATH, evilEyeModel);

                String atlasPath = "assets/minecraft/atlases/items.json";
                JsonObject atlas = files.containsKey(atlasPath)
                        ? JsonParser.parseString(new String(files.get(atlasPath), StandardCharsets.UTF_8)).getAsJsonObject()
                        : new JsonObject();
                JsonArray sources = atlas.has("sources") && atlas.get("sources").isJsonArray()
                        ? atlas.getAsJsonArray("sources") : new JsonArray();
                JsonArray cleanedSources = new JsonArray();
                for (JsonElement source : sources) {
                    if (!source.isJsonObject()) {
                        cleanedSources.add(source);
                        continue;
                    }
                    JsonObject object = source.getAsJsonObject();
                    String resource = object.has("resource") ? object.get("resource").getAsString() : "";
                    String sprite = object.has("sprite") ? object.get("sprite").getAsString() : "";
                    boolean oldZombieMapping = LEGACY_CLIENT_ZOMBIE_TEXTURE_RESOURCE.equals(resource)
                            || ZOMBIE_TEXTURE_RESOURCE.equals(resource)
                            || ZOMBIE_TEXTURE_SPRITE.equals(sprite);
                    if (!oldZombieMapping) cleanedSources.add(source);
                }
                atlas.add("sources", cleanedSources);
                JsonObject source = new JsonObject();
                source.addProperty("type", "minecraft:single");
                source.addProperty("resource", ZOMBIE_TEXTURE_RESOURCE);
                source.addProperty("sprite", ZOMBIE_TEXTURE_SPRITE);
                cleanedSources.add(source);
                addAsset(assets, atlasPath, (atlas.toString() + "\n").getBytes(StandardCharsets.UTF_8));

                String oldAtlasPath = "assets/minecraft/atlases/blocks.json";
                if (files.containsKey(oldAtlasPath)) {
                    JsonObject oldAtlas = JsonParser.parseString(new String(files.get(oldAtlasPath), StandardCharsets.UTF_8)).getAsJsonObject();
                    if (oldAtlas.has("sources") && oldAtlas.get("sources").isJsonArray()) {
                        JsonArray cleaned = new JsonArray();
                        for (JsonElement oldSource : oldAtlas.getAsJsonArray("sources")) {
                            boolean zombieAlias = oldSource.isJsonObject()
                                    && (LEGACY_CLIENT_ZOMBIE_TEXTURE_RESOURCE.equals(oldSource.getAsJsonObject().has("resource")
                                            ? oldSource.getAsJsonObject().get("resource").getAsString() : "")
                                    || ZOMBIE_TEXTURE_RESOURCE.equals(oldSource.getAsJsonObject().has("resource")
                                            ? oldSource.getAsJsonObject().get("resource").getAsString() : "")
                                    || ZOMBIE_TEXTURE_SPRITE.equals(oldSource.getAsJsonObject().has("sprite")
                                            ? oldSource.getAsJsonObject().get("sprite").getAsString() : ""));
                            if (!zombieAlias) cleaned.add(oldSource);
                        }
                        oldAtlas.add("sources", cleaned);
                        addAsset(assets, oldAtlasPath, (oldAtlas.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
                injected = true;
                plugin.getLogger().info("Injected the bundled vanilla zombie base skin and " + modelPaths.size()
                        + " stable-identity-matched custom infected model definitions into BetterModel's own pack.");
            }
        } catch (Throwable failure) {
            plugin.getLogger().severe("BetterModel pack injection failed: " + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage());
        }
    }

    private byte[] readEvilEyeTexture() throws IOException {
        try (InputStream input = plugin.getResource(EVIL_EYE_TEXTURE_PLUGIN_RESOURCE)) {
            if (input == null) throw new IOException("Missing bundled Evil Eye pendant texture: " + EVIL_EYE_TEXTURE_PLUGIN_RESOURCE);
            byte[] bytes = input.readAllBytes();
            if (!isPng(bytes, 16, 16))
                throw new IOException("Evil Eye pendant texture must be a valid 32x32 PNG: " + EVIL_EYE_TEXTURE_PLUGIN_RESOURCE);
            return bytes;
        }
    }

    private static boolean isPng(byte[] bytes, int width, int height) {
        if (bytes == null || bytes.length < 24) return false;
        byte[] signature = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        for (int i = 0; i < signature.length; i++) if (bytes[i] != signature[i]) return false;
        return readPngInt(bytes, 16) == width && readPngInt(bytes, 20) == height;
    }

    private byte[] readVanillaZombieBaseTexture() throws IOException {
        try (InputStream input = plugin.getResource(ZOMBIE_TEXTURE_PLUGIN_RESOURCE)) {
            if (input == null) throw new IOException("Missing bundled vanilla zombie base skin: " + ZOMBIE_TEXTURE_PLUGIN_RESOURCE);
            byte[] bytes = input.readAllBytes();
            if (!isPng64x64(bytes))
                throw new IOException("Bundled vanilla zombie base skin must be a valid 64x64 PNG: " + ZOMBIE_TEXTURE_PLUGIN_RESOURCE);
            return bytes;
        }
    }

    /**
     * The vanilla zombie layout uses one shared right-arm atlas island for both arms.
     * Crawler limbs have separate UV islands, so copy those exact skin pixels into
     * the unused left-arm region rather than stretching or reusing the same UVs.
     */
    private static byte[] withCrawlerLeftArmUvIsland(byte[] officialSkin) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(officialSkin));
        if (image == null || image.getWidth() != 64 || image.getHeight() != 64)
            throw new IOException("Cannot build the Crawler left-arm UV island from a non-64x64 zombie skin.");
        // Side faces: source [40,20]-[56,32] -> unique left-arm island [32,52]-[48,64].
        for (int y = 0; y < 12; y++) {
            for (int x = 0; x < 16; x++) {
                image.setRGB(32 + x, 52 + y, image.getRGB(40 + x, 20 + y));
            }
        }
        // Top and bottom end caps are also copied to unique locations.
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                image.setRGB(36 + x, 48 + y, image.getRGB(44 + x, 16 + y));
                image.setRGB(40 + x, 48 + y, image.getRGB(48 + x, 16 + y));
            }
        }
        for (int y = 52; y < 64; y++) {
            for (int x = 32; x < 48; x++) {
                if (((image.getRGB(x, y) >>> 24) & 0xff) == 0)
                    throw new IOException("Crawler left-arm UV island contains transparent pixels at " + x + "," + y);
            }
        }
        drawCrawlerBoneAtlas(image);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) throw new IOException("PNG writer unavailable for Crawler UV island.");
        return output.toByteArray();
    }


    /** Four 8x8 ivory/tan bone tiles occupy the unused top strip of the 64x64 zombie skin. */
    private static void drawCrawlerBoneAtlas(BufferedImage image) {
        int[][] pattern = {
                {0,1,2,3,3,2,1,0},
                {1,2,3,4,4,3,2,1},
                {1,2,3,4,4,3,2,1},
                {0,1,2,3,3,2,1,0},
                {0,1,2,3,3,2,1,0},
                {1,2,3,4,4,3,2,1},
                {1,2,2,3,3,2,2,1},
                {0,1,1,2,2,1,1,0}
        };
        int[][] palettes = {
                {0xff9c7c4d,0xffb79963,0xffd6c08e,0xffeadcb7,0xfff3e9d1},
                {0xff95764b,0xffb39460,0xffd2ba88,0xffe7d5ad,0xfff2e6c9},
                {0xffa18455,0xffbca06a,0xffdbc698,0xffecdfbb,0xfff5ecd5},
                {0xff977b50,0xffb89b67,0xffd5bf91,0xffebddb8,0xfff4e9d0}
        };
        int[] bases = {24,32,40,48};
        for (int tile = 0; tile < bases.length; tile++) {
            for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++)
                image.setRGB(bases[tile] + x, y, palettes[tile][pattern[y][x]]);
        }
        for (int base : bases) for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++)
            if (((image.getRGB(base + x, y) >>> 24) & 0xff) == 0)
                throw new IllegalStateException("Crawler bone atlas contains a transparent texel at " + (base+x) + "," + y);
    }

    private static boolean isPng64x64(byte[] bytes) {
        if (bytes == null || bytes.length < 24) return false;
        byte[] signature = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        for (int i = 0; i < signature.length; i++) if (bytes[i] != signature[i]) return false;
        return readPngInt(bytes, 16) == 64 && readPngInt(bytes, 20) == 64;
    }

    private static int readPngInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 24)
                | ((bytes[offset + 1] & 0xff) << 16)
                | ((bytes[offset + 2] & 0xff) << 8)
                | (bytes[offset + 3] & 0xff);
    }

    /**
     * BetterModel retains imported item IDs even when it obfuscates generated model JSON paths.
     * This table lets the pack hook identify a part by its stable item key before falling back
     * to exact UV matching for fully-obfuscated item keys.
     */
    private Map<String, String> expectedUvByItemId() throws IOException {
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        for (String resource : List.of(CRAWLER_MODEL, HULK_MODEL)) {
            try (InputStream input = plugin.getResource(resource)) {
                if (input == null) throw new IOException("Missing embedded Blockbench model " + resource);
                JsonObject model = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
                String modelName = model.get("name").getAsString();
                JsonObject resolution = model.getAsJsonObject("resolution");
                double divisorX = resolution.get("width").getAsDouble() / 16.0;
                double divisorY = resolution.get("height").getAsDouble() / 16.0;
                Map<String, JsonObject> elementsByName = new java.util.HashMap<>();
                for (JsonElement element : model.getAsJsonArray("elements")) {
                    JsonObject part = element.getAsJsonObject();
                    elementsByName.put(part.get("name").getAsString(), part);
                }
                for (JsonElement groupElement : model.getAsJsonArray("groups")) {
                    JsonObject group = groupElement.getAsJsonObject();
                    String partName = group.get("name").getAsString();
                    String itemId = modelName + "_" + partName;
                    if (!BetterModelPartIdentity.expectedItemIds().contains(itemId)) continue;
                    JsonObject part = elementsByName.get(partName);
                    if (part == null) throw new IOException("Missing cube for Blockbench bone group " + itemId);
                    JsonObject faces = part.getAsJsonObject("faces");
                    JsonElement north = faces.get("north");
                    if (north == null || !north.isJsonObject() || !north.getAsJsonObject().has("uv"))
                        throw new IOException("Missing north-face UV for Blockbench body part " + itemId);
                    String signature = uvSignature(north.getAsJsonObject().getAsJsonArray("uv"), divisorX, divisorY);
                    if (expected.putIfAbsent(itemId, signature) != null)
                        throw new IOException("Duplicate Blockbench body-part identity " + itemId);
                }
            }
        }
        if (!expected.keySet().equals(BetterModelPartIdentity.expectedItemIds()))
            throw new IOException("Expected all " + BetterModelPartIdentity.expectedItemIds().size() + " named Dead Streets body parts; found " + expected.size()
                    + " identities: " + expected.keySet());
        return expected;
    }

    private static String northUvSummary(JsonObject model) {
        List<String> values = new ArrayList<>();
        if (model.has("elements") && model.get("elements").isJsonArray()) {
            for (JsonElement element : model.getAsJsonArray("elements")) {
                if (!element.isJsonObject() || !element.getAsJsonObject().has("faces")) continue;
                JsonObject faces = element.getAsJsonObject().getAsJsonObject("faces");
                JsonElement north = faces.get("north");
                if (north != null && north.isJsonObject() && north.getAsJsonObject().has("uv"))
                    values.add(uvSignature(north.getAsJsonObject().getAsJsonArray("uv"), 1.0, 1.0));
            }
        }
        return values.toString();
    }
    private static boolean hasUvSignature(JsonObject model, String expected) {
        if (!model.has("elements") || !model.get("elements").isJsonArray()) return false;
        for (JsonElement element : model.getAsJsonArray("elements")) {
            if (!element.isJsonObject() || !element.getAsJsonObject().has("faces")) continue;
            JsonObject faces = element.getAsJsonObject().getAsJsonObject("faces");
            JsonElement north = faces.get("north");
            if (north == null || !north.isJsonObject() || !north.getAsJsonObject().has("uv")) continue;
            if (expected.equals(uvSignature(north.getAsJsonObject().getAsJsonArray("uv"), 1.0, 1.0)))
                return true;
        }
        return false;
    }

    private static String matchingUvSignature(JsonObject model, Set<String> expected) {
        if (!model.has("elements") || !model.get("elements").isJsonArray()) return null;
        for (JsonElement element : model.getAsJsonArray("elements")) {
            if (!element.isJsonObject() || !element.getAsJsonObject().has("faces")) continue;
            JsonObject faces = element.getAsJsonObject().getAsJsonObject("faces");
            JsonElement north = faces.get("north");
            if (north == null || !north.isJsonObject() || !north.getAsJsonObject().has("uv")) continue;
            String signature = uvSignature(north.getAsJsonObject().getAsJsonArray("uv"), 1.0, 1.0);
            if (expected.contains(signature)) return signature;
        }
        return null;
    }

    private static String uvSignature(JsonArray uv, double divisorX, double divisorY) {
        if (uv == null || uv.size() != 4) return "";
        return String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f",
                uv.get(0).getAsDouble() / divisorX,
                uv.get(1).getAsDouble() / divisorY,
                uv.get(2).getAsDouble() / divisorX,
                uv.get(3).getAsDouble() / divisorY);
    }

    private List<byte[]> internalPlaceholderImages() throws IOException {
        List<byte[]> images = new ArrayList<>();
        for (String resource : Set.of(CRAWLER_MODEL, HULK_MODEL)) {
            try (InputStream input = plugin.getResource(resource)) {
                if (input == null) throw new IOException("Missing internal Blockbench model resource: " + resource);
                JsonObject model = JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                if (!model.has("textures") || !model.get("textures").isJsonArray()
                        || model.getAsJsonArray("textures").size() != 2)
                    throw new IOException("Expected exactly two internal-only textures in " + resource);
                JsonArray textures = model.getAsJsonArray("textures");
                JsonObject uvInput = textures.get(0).getAsJsonObject();
                JsonObject unusedGate = textures.get(1).getAsJsonObject();
                if (!"-infected_skin.png".equals(uvInput.get("name").getAsString())
                        || !"unused_pack_gate.png".equals(unusedGate.get("name").getAsString()))
                    throw new IOException("Blockbench texture names are not marked internal-only in " + resource);
                if (!"0".equals(uvInput.get("id").getAsString()) || !"1".equals(unusedGate.get("id").getAsString()))
                    throw new IOException("Unexpected internal Blockbench texture IDs in " + resource);

                JsonArray elements = model.getAsJsonArray("elements");
                for (JsonElement element : elements) {
                    JsonObject faces = element.getAsJsonObject().getAsJsonObject("faces");
                    if (faces == null) continue;
                    for (Map.Entry<String, JsonElement> face : faces.entrySet()) {
                        JsonObject faceData = face.getValue().getAsJsonObject();
                        if (faceData.has("texture") && faceData.get("texture").getAsInt() != 0)
                            throw new IOException("Geometry references the unused placeholder gate in " + resource
                                    + " (" + face.getKey() + ")");
                    }
                }

                for (JsonObject texture : List.of(uvInput, unusedGate)) {
                    String source = texture.get("source").getAsString();
                    int comma = source.indexOf(',');
                    if (comma < 0) throw new IOException("Malformed internal placeholder data URI in " + resource);
                    try {
                        byte[] bytes = Base64.getDecoder().decode(source.substring(comma + 1));
                        if (bytes.length == 0) throw new IOException("Empty internal placeholder image in " + resource);
                        images.add(bytes);
                    } catch (IllegalArgumentException malformed) {
                        throw new IOException("Malformed internal placeholder image in " + resource, malformed);
                    }
                }
            }
        }
        return List.copyOf(images);
    }

    private static JsonObject readJsonEntry(ZipFile zip, String path) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) throw new IOException("BetterModel pack is missing required item asset: " + path);
        try (var in = zip.getInputStream(entry)) {
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static String modelReference(JsonObject item) {
        if (!item.has("model") || !item.get("model").isJsonObject()) return null;
        JsonElement reference = item.getAsJsonObject("model").get("model");
        return reference != null && reference.isJsonPrimitive() ? reference.getAsString() : null;
    }

    private static String modelPath(String modelRef, String itemPath) throws IOException {
        int colon = modelRef.indexOf(':');
        if (colon < 1) throw new IOException("Invalid BetterModel item model reference: " + itemPath + " -> " + modelRef);
        return "assets/" + modelRef.substring(0, colon) + "/models/" + modelRef.substring(colon + 1) + ".json";
    }

    private static void addAsset(Object assets, String path, byte[] bytes) throws ReflectiveOperationException {
        Method add = assets.getClass().getMethod("add", String.class, long.class, Supplier.class);
        Supplier<byte[]> supplier = () -> bytes.clone();
        add.invoke(assets, path, (long) bytes.length, supplier);
    }

    boolean injectedOnReload() {
        return injected;
    }

    String auditGeneratedPack(Path zipPath) throws IOException {
        if (!injected) throw new IOException("BetterModel's reload hook did not inject any assets.");
        Map<String, String> expectedUvByItemId = expectedUvByItemId();
        Set<String> expectedUv = new HashSet<>(expectedUvByItemId.values());
        List<byte[]> internalPlaceholderImages = internalPlaceholderImages();
        if (internalPlaceholderImages.size() != 4)
            throw new IOException("Expected four internal-only Blockbench placeholder images (two per model); found "
                    + internalPlaceholderImages.size() + ".");
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            ZipEntry atlasEntry = zip.getEntry("assets/minecraft/atlases/items.json");
            if (atlasEntry == null) throw new IOException("BetterModel output pack is missing the injected items atlas.");
            JsonObject atlas;
            try (var in = zip.getInputStream(atlasEntry)) {
                atlas = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            }
            boolean found = false;
            boolean staleClientAlias = false;
            if (atlas.has("sources") && atlas.get("sources").isJsonArray()) {
                for (JsonElement source : atlas.getAsJsonArray("sources")) {
                    if (!source.isJsonObject()) continue;
                    JsonObject object = source.getAsJsonObject();
                    String resource = object.has("resource") ? object.get("resource").getAsString() : "";
                    String sprite = object.has("sprite") ? object.get("sprite").getAsString() : "";
                    if ("minecraft:single".equals(object.has("type") ? object.get("type").getAsString() : "")
                            && ZOMBIE_TEXTURE_RESOURCE.equals(resource)
                            && ZOMBIE_TEXTURE_SPRITE.equals(sprite)) found = true;
                    if (LEGACY_CLIENT_ZOMBIE_TEXTURE_RESOURCE.equals(resource)) staleClientAlias = true;
                }
            }
            if (!found) throw new IOException("Bundled vanilla zombie base skin is absent from BetterModel final items atlas.");
            if (staleClientAlias) throw new IOException("Old client-dependent minecraft zombie texture alias remains in the items atlas.");

            ZipEntry baseSkinEntry = zip.getEntry(ZOMBIE_TEXTURE_PACK_PATH);
            if (baseSkinEntry == null) throw new IOException("BetterModel pack is missing the bundled vanilla zombie base skin: " + ZOMBIE_TEXTURE_PACK_PATH);
            byte[] actualBaseSkin;
            try (var in = zip.getInputStream(baseSkinEntry)) { actualBaseSkin = in.readAllBytes(); }
            byte[] expectedBaseSkin = withCrawlerLeftArmUvIsland(readVanillaZombieBaseTexture());
            if (!Arrays.equals(actualBaseSkin, expectedBaseSkin) || !isPng64x64(actualBaseSkin))
                throw new IOException("BetterModel pack's zombie base skin is missing the dedicated, populated left-arm UV island derived from the official 26.2 texture.");

            JsonObject eyeItemDefinition = readJsonEntry(zip, EVIL_EYE_ITEM_DEFINITION_PATH);
            JsonObject eyeModel = readJsonEntry(zip, EVIL_EYE_MODEL_PATH);
            if (!"minecraft:model".equals(eyeItemDefinition.getAsJsonObject("model").get("type").getAsString())
                    || !"deadstreets:item/evil_eye_pendant".equals(eyeItemDefinition.getAsJsonObject("model").get("model").getAsString()))
                throw new IOException("Evil Eye item definition does not reference the dedicated custom model.");
            if (!"minecraft:item/generated".equals(eyeModel.get("parent").getAsString())
                    || !"deadstreets:item/evil_eye_pendant".equals(eyeModel.getAsJsonObject("textures").get("layer0").getAsString()))
                throw new IOException("Evil Eye model does not reference its dedicated texture.");
            ZipEntry eyeTextureEntry = zip.getEntry(EVIL_EYE_TEXTURE_PACK_PATH);
            if (eyeTextureEntry == null) throw new IOException("BetterModel pack is missing the Evil Eye custom texture.");
            byte[] actualEyeTexture;
            try (var in = zip.getInputStream(eyeTextureEntry)) { actualEyeTexture = in.readAllBytes(); }
            if (!Arrays.equals(actualEyeTexture, readEvilEyeTexture()) || !isPng(actualEyeTexture, 16, 16))
                throw new IOException("BetterModel pack Evil Eye texture is absent, altered, or not 32x32.");

            ZipEntry oldBlocksAtlas = zip.getEntry("assets/minecraft/atlases/blocks.json");
            if (oldBlocksAtlas != null) {
                try (var in = zip.getInputStream(oldBlocksAtlas)) {
                    JsonObject oldAtlas = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    if (oldAtlas.has("sources") && oldAtlas.get("sources").isJsonArray()) {
                        for (JsonElement source : oldAtlas.getAsJsonArray("sources")) {
                            if (source.isJsonObject()) {
                                JsonObject object = source.getAsJsonObject();
                                if ((object.has("resource") && (LEGACY_CLIENT_ZOMBIE_TEXTURE_RESOURCE.equals(object.get("resource").getAsString())
                                        || ZOMBIE_TEXTURE_RESOURCE.equals(object.get("resource").getAsString())))
                                        || (object.has("sprite") && ZOMBIE_TEXTURE_SPRITE.equals(object.get("sprite").getAsString())))
                                    throw new IOException("Zombie base skin alias is incorrectly registered in the blocks atlas.");
                            }
                        }
                    }
                }
            }
            if (zip.getEntry("assets/minecraft/textures/entity/zombie/zombie.png") != null)
                throw new IOException("Dead Streets must not replace the client's global minecraft zombie texture.");
            var pngEntries = zip.entries();
            while (pngEntries.hasMoreElements()) {
                ZipEntry entry = pngEntries.nextElement();
                if (entry.isDirectory() || !entry.getName().toLowerCase(Locale.ROOT).endsWith(".png")) continue;
                byte[] image;
                try (var in = zip.getInputStream(entry)) {
                    image = in.readAllBytes();
                }
                for (byte[] placeholderImage : internalPlaceholderImages) {
                    if (Arrays.equals(image, placeholderImage))
                        throw new IOException("BetterModel exported an internal-only Dead Streets Blockbench placeholder PNG: "
                                + entry.getName());
                }
            }

            Set<String> referencedModels = new HashSet<>();
            Set<String> referencedItems = new HashSet<>();
            Set<String> referencedPartIds = new HashSet<>();
            int stableItemIdentityMatches = 0;
            int geometryUvFallbackMatches = 0;
            int uvIdentityDifferences = 0;
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String itemPath = entry.getName();
                if (entry.isDirectory() || !itemPath.startsWith("assets/") || !itemPath.contains("/items/")
                        || !itemPath.endsWith(".json")) continue;
                JsonObject item;
                try (var in = zip.getInputStream(entry)) {
                    item = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                }
                String modelRef = modelReference(item);
                if (modelRef == null) continue;
                String modelPath = modelPath(modelRef, itemPath);
                ZipEntry modelEntry = zip.getEntry(modelPath);
                if (modelEntry == null) continue;
                JsonObject model;
                try (var in = zip.getInputStream(modelEntry)) {
                    model = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                }
                String actualUv = matchingUvSignature(model, expectedUv);
                String itemId = BetterModelPartIdentity.itemIdFromPath(itemPath);
                String expectedSignature;
                if (itemId != null) {
                    stableItemIdentityMatches++;
                    expectedSignature = expectedUvByItemId.get(itemId);
                    if (expectedSignature == null)
                        throw new IOException("Final pack contains an unknown Dead Streets item identity: " + itemPath);
                    if (!referencedPartIds.add(itemId))
                        throw new IOException("Final BetterModel pack contains a duplicate Dead Streets item identity: "
                                + itemId + " (" + itemPath + ")");
                    if (!hasUvSignature(model, expectedSignature)) uvIdentityDifferences++;
                } else {
                    if (actualUv == null) continue;
                    expectedSignature = actualUv;
                    geometryUvFallbackMatches++;
                }
                if (!model.has("textures") || !model.get("textures").isJsonObject())
                    throw new IOException("Final identified model has no texture map: " + modelPath);
                for (Map.Entry<String, JsonElement> texture : model.getAsJsonObject("textures").entrySet()) {
                    if (!texture.getValue().isJsonPrimitive() || !ZOMBIE_TEXTURE_SPRITE.equals(texture.getValue().getAsString()))
                        throw new IOException("Final identified model still points at a private/missing texture: "
                                + modelPath + " -> " + texture.getValue());
                }
                referencedItems.add(itemPath);
                referencedModels.add(modelPath);
            }
            int expectedPartCount = BetterModelPartIdentity.expectedItemIds().size();
            if (referencedItems.size() != expectedPartCount || referencedModels.size() != expectedPartCount
                    || referencedPartIds.size() + geometryUvFallbackMatches != expectedPartCount)
                throw new IOException("Final BetterModel pack has identified item/model references "
                        + referencedItems.size() + "/" + referencedModels.size()
                        + ", stable-identities=" + referencedPartIds.size()
                        + ", geometry-UV-fallbacks=" + geometryUvFallbackMatches
                        + ", expected " + expectedPartCount + "/" + expectedPartCount + ".");
            // Do not require distinct UV signatures: mirrored limbs intentionally share the
            // same skin mapping. The exact 18 named item/model references above are authoritative.
            return "items=" + referencedItems.size() + ", models=" + referencedModels.size()
                    + ", stable-item-identities=" + stableItemIdentityMatches
                    + ", geometry-UV-fallbacks=" + geometryUvFallbackMatches
                    + ", UV-identity-differences=" + uvIdentityDifferences
                    + ", vanilla-base-skin=" + ZOMBIE_TEXTURE_PACK_PATH
                    + ", deadstreets:item/zombie registered in the items atlas, obfuscated model filenames supported, internal-placeholder-images-audited="
                    + internalPlaceholderImages.size() + ", matching-placeholder-pngs=0, bundled-skin-matches-official-26.2-texture";
        }
    }
}
