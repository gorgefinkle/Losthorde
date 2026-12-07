package dev.deadstreets.paper;

import kr.toxicity.model.api.BetterModel;
import kr.toxicity.model.api.animation.AnimationIterator;
import kr.toxicity.model.api.animation.AnimationModifier;
import kr.toxicity.model.api.bukkit.platform.BukkitAdapter;
import kr.toxicity.model.api.data.renderer.ModelRenderer;
import kr.toxicity.model.api.tracker.DummyTracker;
import kr.toxicity.model.api.tracker.EntityHideOption;
import kr.toxicity.model.api.tracker.EntityTracker;
import kr.toxicity.model.api.tracker.TrackerModifier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.entity.Zombie;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Optional BetterModel integration for the editable Blockbench Popper.
 * The vanilla zombie remains the authoritative mob for AI, hit detection, health,
 * infection, explosion, and offspring. BetterModel only owns its rendered model.
 */
final class PoppersModelBridge implements Listener {
    static final String MODEL_ID = "deadstreets_popper";
    private static final double WALK_SPEED_SQUARED = 0.00065;
    private static final double VIEW_DISTANCE_SQUARED = 64.0 * 64.0;

    private static final class ActiveModel {
        final Zombie zombie;
        final EntityTracker tracker;
        BukkitTask motionTask;
        boolean walking;
        boolean attacking;
        long lastAttackTick = Long.MIN_VALUE;

        ActiveModel(Zombie zombie, EntityTracker tracker) {
            this.zombie = zombie;
            this.tracker = tracker;
        }
    }

    private final DeadStreetsPlugin plugin;
    private final ModelRenderer renderer;
    private final NamespacedKey popperKey;
    private final Map<UUID, ActiveModel> active = new HashMap<>();
    private boolean warnedMissingModel;

    PoppersModelBridge(DeadStreetsPlugin plugin) {
        this.plugin = plugin;
        this.popperKey = new NamespacedKey(plugin, "popper_v1");
        if (!Bukkit.getPluginManager().isPluginEnabled("BetterModel")) {
            renderer = null;
            plugin.getLogger().warning("BetterModel is not installed; Poppers will use their vanilla fallback appearance.");
            return;
        }
        renderer = BetterModel.modelOrNull(MODEL_ID);
        if (renderer == null) {
            plugin.getLogger().warning("BetterModel is enabled, but model '" + MODEL_ID
                    + "' is not loaded. Install deadstreets_popper.bbmodel in plugins/BetterModel/models/ "
                    + "and run /bettermodel reload. Poppers will use their vanilla fallback appearance until loaded.");
            return;
        }
        if (renderer.animation("idle").isEmpty() || renderer.animation("walk").isEmpty()
                || renderer.animation("death").isEmpty() || renderer.animation("attack").isEmpty()) {
            plugin.getLogger().warning("Popper model '" + MODEL_ID
                    + "' is missing idle, walk, or death animation; custom appearance is disabled.");
        } else {
            Bukkit.getPluginManager().registerEvents(this, plugin);
            plugin.getLogger().info("BetterModel Popper model loaded: " + MODEL_ID + " (idle, walk, attack, death)");
        }
    }

    boolean available() {
        return renderer != null
                && renderer.animation("idle").isPresent()
                && renderer.animation("walk").isPresent()
                && renderer.animation("death").isPresent()
                && renderer.animation("attack").isPresent();
    }

    void attach(Zombie zombie) {
        if (!available() || zombie == null || !zombie.isValid()) return;
        UUID id = zombie.getUniqueId();
        ActiveModel previous = active.get(id);
        if (previous != null && !previous.tracker.isClosed()) return;
        if (previous != null) dispose(previous);

        try {
            EntityTracker tracker = renderer.getOrCreate(BukkitAdapter.adapt(zombie), TrackerModifier.DEFAULT);
            // Hide the stock zombie mesh/equipment; its native entity still owns all gameplay.
            tracker.hideOption(EntityHideOption.DEFAULT);
            if (!tracker.animate("idle")) {
                tracker.close();
                warnModelPlayback("Could not start the Popper idle animation.");
                return;
            }
            ActiveModel state = new ActiveModel(zombie, tracker);
            state.motionTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> updateMotion(id, state), 4L, 4L);
            active.put(id, state);
        } catch (RuntimeException | LinkageError error) {
            warnModelPlayback("Could not attach BetterModel to a Popper: " + error.getMessage());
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
        if (state.attacking || moving == state.walking) return;

        boolean changed = moving
                ? state.tracker.replace("idle", "walk", AnimationModifier.DEFAULT)
                : state.tracker.replace("walk", "idle", AnimationModifier.DEFAULT);
        if (!changed) {
            state.tracker.stopAnimation(moving ? "idle" : "walk");
            state.tracker.animate(moving ? "walk" : "idle");
        }
        state.walking = moving;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPopperAttack(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Zombie zombie) || event.getFinalDamage() <= 0.0) return;
        Byte marked = zombie.getPersistentDataContainer().get(popperKey, PersistentDataType.BYTE);
        if (marked == null || marked != (byte) 1) return;
        ActiveModel state = active.get(zombie.getUniqueId());
        if (state == null || state.tracker.isClosed() || state.attacking) return;
        long tick = Bukkit.getCurrentTick();
        if (state.lastAttackTick != Long.MIN_VALUE && tick - state.lastAttackTick < 8) return;
        state.lastAttackTick = tick;
        state.attacking = true;
        state.tracker.stopAnimation("idle");
        state.tracker.stopAnimation("walk");
        boolean started = state.tracker.animate(
                "attack",
                new AnimationModifier(0, 0, AnimationIterator.Type.PLAY_ONCE),
                () -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (state.tracker.isClosed()) return;
                    state.attacking = false;
                    state.tracker.animate(state.walking ? "walk" : "idle");
                }));
        if (!started) {
            state.attacking = false;
            state.tracker.animate(state.walking ? "walk" : "idle");
        }
    }
    void detach(Zombie zombie) {
        if (zombie == null) return;
        ActiveModel state = active.remove(zombie.getUniqueId());
        if (state != null) dispose(state);
    }

    /**
     * Shows the one-shot death clip to nearby viewers. The completion callback is
     * returned to the Paper main thread before the explosion/offspring are created.
     */
    boolean playDeathAnimation(Location origin, Runnable completed) {
        if (!available() || origin == null || origin.getWorld() == null) return false;
        DummyTracker tracker = null;
        try {
            tracker = renderer.create(BukkitAdapter.adapt(origin.clone()), TrackerModifier.DEFAULT);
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
            boolean started = deathTracker.animate(
                    "death",
                    new AnimationModifier(0, 0, AnimationIterator.Type.PLAY_ONCE),
                    () -> {
                        if (!finished.compareAndSet(false, true)) return;
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            try {
                                completed.run();
                            } finally {
                                if (!deathTracker.isClosed()) deathTracker.close();
                            }
                        });
                    });
            if (!started) {
                deathTracker.close();
                return false;
            }
            // Do not lose the death-triggered blast if viewers leave before the callback fires.
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (finished.compareAndSet(false, true)) {
                    try {
                        completed.run();
                    } finally {
                        if (!deathTracker.isClosed()) deathTracker.close();
                    }
                }
            }, 40L);
            return true;
        } catch (RuntimeException | LinkageError error) {
            if (tracker != null && !tracker.isClosed()) tracker.close();
            warnModelPlayback("Could not play the Popper death animation: " + error.getMessage());
            return false;
        }
    }

    void shutdown() {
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

    private void warnModelPlayback(String message) {
        if (warnedMissingModel) return;
        warnedMissingModel = true;
        plugin.getLogger().warning(message);
    }
}
