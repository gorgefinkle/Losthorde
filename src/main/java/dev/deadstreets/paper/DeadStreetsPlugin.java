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
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.block.Action;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.Entity;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.Chunk;
import java.util.Objects;

/** Dead Streets: Paper zombie gameplay, persistent populations, opt-in experimental hordes. */
public final class DeadStreetsPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private NamespacedKey walkerTag;
    private NamespacedKey crawlerLootTag;
    private SpawnerManager spawners;
    private PopulationManager population;
    private HordeManager hordes;
    private WalkerBudget walkerBudget;
    private InfectionManager infection;
    private CrawlerLootManager crawlerLoot;
    private PoppersManager poppers;
    private PlayerZombieManager playerZombies;
    private final ObservationGuard observation = new ObservationGuard();
    private final Map<UUID,Integer> observerTickByWorld = new HashMap<>();
    ObservationGuard observation() { return observation; }
    WalkerBudget budget() { return walkerBudget; }
    PlayerZombieManager playerZombies() { return playerZombies; }
    PoppersManager poppers() { return poppers; }
    boolean isManagedWalker(Zombie z) {return z.getPersistentDataContainer().has(walkerTag, PersistentDataType.BYTE);}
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
        crawlerLootTag = new NamespacedKey(this, "crawler_loot_v1");
        walkerBudget = new WalkerBudget(this);
        walkerBudget.load();
        spawners = new SpawnerManager(this);
        population = new PopulationManager(this);
        hordes = new HordeManager(this);
        infection = new InfectionManager(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        infection.start();
        crawlerLoot = new CrawlerLootManager(this);
        poppers = new PoppersManager(this);
        playerZombies = new PlayerZombieManager(this);
        playerZombies.start();
        Objects.requireNonNull(getCommand("deadstreets"), "deadstreets command").setExecutor(this);
        spawners.start();
        refreshLoadedZombies();
        population.start();
        hordes.start();
        getLogger().info("R13: player-skin reanimation, bite infection, crawler death loot, Poppers, and persistent hordes enabled.");
    }
    @Override public void onDisable() {
        if (spawners != null) spawners.stop();
        if (population != null) population.stop();
        if (hordes != null) hordes.stop();
        if (infection != null) infection.stop();
        if (playerZombies != null) playerZombies.shutdown();
        if (crawlerLoot != null) crawlerLoot.stop();
        if (walkerBudget != null) walkerBudget.stop();
        if (poppers != null) poppers.shutdown();
    }
    /** Mark a zombie as a crawler for death loot only; player infection is independent. */
    public void markCrawlerForLoot(Zombie zombie) {
        if (zombie == null) throw new IllegalArgumentException("zombie is required");
        zombie.getPersistentDataContainer().set(crawlerLootTag, PersistentDataType.BYTE, (byte) 1);
    }
    public void markWalker(Zombie zombie) {
        markWalker(zombie, true);
    }
    void markWalker(Zombie zombie, boolean allowPopperRoll) {
        zombie.getPersistentDataContainer().set(walkerTag, PersistentDataType.BYTE, (byte) 1);
        zombie.setPersistent(true);
        zombie.setRemoveWhenFarAway(false);
        if (getConfig().getBoolean("zombies.never-burn-in-daylight",true)) zombie.setShouldBurnInDay(false);
        if (allowPopperRoll && poppers != null) poppers.maybeMark(zombie);
    }
    private boolean isOurs(Zombie zombie) {return isManagedWalker(zombie);}
    @EventHandler public void onSpawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie)) return;
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.SPAWNER && getConfig().getBoolean("zombies.stop-vanilla-zombie-spawners",true)) {
            event.setCancelled(true);
            return;
        }
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL && getConfig().getBoolean("zombies.stop-natural-zombie-spawns",false)) {
            event.setCancelled(true); return;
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
    }
    private void refreshExistingZombies(org.bukkit.Chunk chunk) {
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof Zombie z)) continue;
            if (getConfig().getBoolean("zombies.never-burn-in-daylight",true)) z.setShouldBurnInDay(false);
            if (getConfig().getBoolean("zombies.make-all-zombies-persistent",true)) {
                z.setPersistent(true); z.setRemoveWhenFarAway(false);
            }
        }
        if (poppers != null) poppers.onChunkLoad(chunk);
        if (playerZombies != null) playerZombies.onChunkLoad(chunk);
    }
    void refreshLoadedZombies() {
        for (var world : Bukkit.getWorlds()) for (var chunk : world.getLoadedChunks()) refreshExistingZombies(chunk);
    }
    @EventHandler public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (poppers != null) poppers.onChunkLoad(event.getChunk());
        if (playerZombies != null) playerZombies.onChunkLoad(event.getChunk());
        population.onEntitiesLoad(event.getChunk());
        hordes.onEntitiesLoad(event.getChunk());
        // Entity chunks can finish loading after the block-chunk event. Still require
        // zero viewers and the same conservative position checks.
        hordes.onChunkLoad(event.getChunk());
    }
    @EventHandler public void onEntitiesUnload(EntitiesUnloadEvent event) { hordes.onEntitiesUnload(event.getChunk()); }
    @EventHandler public void onZombieDeath(EntityDeathEvent event) {
        if(event.getEntity() instanceof Zombie zombie) {
            hordes.onZombieDeath(zombie);
            // Release the dead walker's quota before a Popper attempts to replace it
            // with its guaranteed single crawler offspring.
            walkerBudget.onDeath(zombie);
            if (poppers != null) poppers.onDeath(zombie);
            if (playerZombies != null) playerZombies.onZombieDeath(zombie);
        }
    }
    @EventHandler public void onQuit(PlayerQuitEvent event) { hordes.forgetPlayer(event.getPlayer().getUniqueId());observation.forget(event.getPlayer().getUniqueId()); }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onTeleport(PlayerTeleportEvent event) {
        observeTeleport(event.getPlayer(),event.getTo());
    }
    @EventHandler public void onJoin(PlayerJoinEvent event) {
        observeTeleport(event.getPlayer(),event.getPlayer().getLocation());
    }
    @EventHandler public void onChunkUnload(ChunkUnloadEvent event) { spawners.onChunkUnload(event.getChunk()); population.onChunkUnload(event.getChunk()); }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onBreak(BlockBreakEvent event) {
        spawners.onBreak(event.getBlock());
        var at=event.getBlock().getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),0.75);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onExplosion(EntityExplodeEvent event) {
        var at=event.getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),2.5);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onBlockExplosion(BlockExplodeEvent event) {
        var at=event.getBlock().getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),2.5);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onInteract(PlayerInteractEvent event) {
        if(event.getAction()!=Action.RIGHT_CLICK_BLOCK || event.getClickedBlock()==null)return;
        if(event.getClickedBlock().getBlockData() instanceof Openable) {
            var at=event.getClickedBlock().getLocation();hordes.sound(at.getWorld(),at.getX(),at.getZ(),0.65);
        }
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onMovement(PlayerMoveEvent event) {
        if(!event.hasChangedBlock() || !event.getPlayer().isSprinting())return;
        long now=System.currentTimeMillis();
        if(hordes.sprintSoundDue(event.getPlayer().getUniqueId(),now)) {
            var at=event.getTo();if(at!=null)hordes.sound(at.getWorld(),at.getX(),at.getZ(),0.50);
        }
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() == org.bukkit.Material.SPAWNER) {
            Bukkit.getScheduler().runTask(this, () -> spawners.onBlockPlaced(event.getBlockPlaced()));
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(ChatColor.GRAY + "Dead Streets R12 | infection=" + (getConfig().getBoolean("infection.enabled",true) ? "enabled" : "disabled") + " | managed spawners: " + spawners.size()
                + " | quota="+walkerBudget.reserved()+"/"+walkerBudget.maximum()+" denied="+walkerBudget.denied()+" | " + hordes.status() + " | player-zombies=" + (getConfig().getBoolean("player-zombies.enabled",true) ? "enabled" : "disabled") + " | Metropolis: " + (population.enabled()?population.status():"activation disabled"));
            return true;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("horde")) {
            if (args[1].equalsIgnoreCase("status")) {sender.sendMessage(ChatColor.GRAY+hordes.status());return true;}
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
        sender.sendMessage(ChatColor.RED+"Usage: /deadstreets [status|flags|horde status|horde spawn <population> <temperament>|testwarning <population> <temperament>]");
        return true;
    }
    public void showWarning(Player player, DangerRating rating) {
        ChatColor color = switch(rating.level()) {
            case LOW -> ChatColor.GREEN;
            case MODERATE -> ChatColor.YELLOW;
            case HIGH -> ChatColor.GOLD;
            case EXTREME -> ChatColor.RED;
        };
        String title = color + "HORDE APPROACHING";
        String subtitle = ChatColor.WHITE + "Est. Population: " + rating.approximatePopulation()
            + ChatColor.GRAY + " | Temperament: " + ChatColor.WHITE + rating.temperament().label()
            + ChatColor.GRAY + " | " + color + rating.level().name();
        player.sendTitle(title, subtitle,
            getConfig().getInt("warnings.fade-in-ticks",10),
            getConfig().getInt("warnings.stay-ticks",70),
            getConfig().getInt("warnings.fade-out-ticks",15));
        if (getConfig().getBoolean("warnings.play-sound",true))
            player.playSound(player.getLocation(), Sound.ENTITY_ZOMBIE_AMBIENT,
                SoundCategory.HOSTILE, 0.75f, 0.60f);
    }
}
