 · JAVA
package com.custom.customjail;
 
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
 
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
 
public final class CustomJail extends JavaPlugin implements Listener {
 
    private static final Pattern TIME = Pattern.compile("(\\d{1,9})([smhd])");
 
    private static final class Sentence {
        private String name;
        private String reason;
        private long end;
        private Location previous;
        private String previousWorld;
        private boolean inCell;
    }
 
    private final Map<UUID, Sentence> sentences = new HashMap<>();
    private final Map<UUID, BukkitTask> animations = new HashMap<>();
    private final Set<UUID> teleporting = new HashSet<>();
    private File dataFile;
    private Location jail;
    private String jailWorld;
 
    @Override
    public void onEnable() {
        dataFile = new File(getDataFolder(), "data.yml");
        try {
            loadData();
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException e) {
            getLogger().log(Level.SEVERE, "Could not read data.yml, disabling to protect it", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
    }
 
    @Override
    public void onDisable() {
        animations.values().forEach(BukkitTask::cancel);
        animations.clear();
    }
 
    // ---------- Commands ----------
 
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "setjail" -> setJail(sender);
            case "jail" -> {
                if (args.length < 2) {
                    return false;
                }
                jailCommand(sender, args);
            }
            case "unjail" -> {
                if (args.length != 1) {
                    return false;
                }
                unjailCommand(sender, args[0]);
            }
            case "jailtime" -> jailTime(sender);
            default -> {
                return false;
            }
        }
        return true;
    }
 
    private void setJail(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            error(sender, "Only players can use this command.");
            return;
        }
        jail = player.getLocation();
        jailWorld = jail.getWorld().getKey().toString();
        saveData();
        sender.sendMessage(Component.text("Jail location saved.", NamedTextColor.GREEN));
    }
 
    private void jailCommand(CommandSender sender, String[] args) {
        if (jailLocation() == null) {
            error(sender, "Set a jail first with /setjail (or its world is not loaded).");
            return;
        }
        long duration = parseTime(args[1]);
        if (duration <= 0) {
            error(sender, "Invalid time. Use 30s, 10m, 1h or 1d.");
            return;
        }
        Player online = Bukkit.getPlayerExact(args[0]);
        OfflinePlayer target = online != null ? online : Bukkit.getOfflinePlayerIfCached(args[0]);
        if (target == null) {
            error(sender, "That player has not been seen on this server.");
            return;
        }
        UUID id = target.getUniqueId();
        Sentence sentence = sentences.computeIfAbsent(id, key -> new Sentence());
        sentence.name = target.getName() != null ? target.getName() : args[0];
        sentence.reason = args.length > 2
                ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length))
                : "No reason given";
        sentence.end = System.currentTimeMillis() + duration;
        if (online != null && !animations.containsKey(id)) {
            apply(online, sentence);
        }
        saveData();
        sender.sendMessage(Component.text("Jailed " + sentence.name + " for " + format(duration) + ".",
                NamedTextColor.GREEN));
    }
 
    private void unjailCommand(CommandSender sender, String name) {
        UUID id = null;
        for (Map.Entry<UUID, Sentence> entry : sentences.entrySet()) {
            if (entry.getValue().name.equalsIgnoreCase(name) && isJailed(entry.getKey())) {
                id = entry.getKey();
                break;
            }
        }
        if (id == null) {
            error(sender, "That player is not jailed.");
            return;
        }
        Sentence sentence = sentences.get(id);
        sentence.end = 0L;
        Player player = Bukkit.getPlayer(id);
        if (player != null) {
            release(player, sentence);
        } else if (sentence.previousWorld == null) {
            sentences.remove(id);
        }
        saveData();
        sender.sendMessage(Component.text("Released " + sentence.name + ".", NamedTextColor.GREEN));
    }
 
    private void jailTime(CommandSender sender) {
        if (sender instanceof Player player && isJailed(player.getUniqueId())) {
            Sentence sentence = sentences.get(player.getUniqueId());
            player.sendMessage(Component.text("Time remaining: "
                    + format(sentence.end - System.currentTimeMillis()), NamedTextColor.GOLD));
        } else {
            sender.sendMessage(Component.text("You are not jailed.", NamedTextColor.GREEN));
        }
    }
 
    // ---------- Jail logic ----------
 
    private boolean isJailed(UUID id) {
        Sentence sentence = sentences.get(id);
        return sentence != null && sentence.end > System.currentTimeMillis();
    }
 
    private void apply(Player player, Sentence sentence) {
        if (sentence.previousWorld == null) {
            sentence.previous = player.getLocation();
            sentence.previousWorld = player.getWorld().getKey().toString();
        }
        if (sentence.inCell) {
            Location cell = jailLocation();
            if (cell != null) {
                move(player, cell);
            }
        } else {
            animate(player, sentence);
        }
    }
 
    private void animate(Player player, Sentence sentence) {
        UUID id = player.getUniqueId();
        player.closeInventory();
        player.leaveVehicle();
        player.showTitle(Title.title(
                Component.text("JAILED!", NamedTextColor.DARK_RED, TextDecoration.BOLD),
                Component.text(sentence.reason, NamedTextColor.RED),
                Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))));
 
        BukkitTask task = new BukkitRunnable() {
            private int ticks;
 
            @Override
            public void run() {
                if (ticks >= 60) {
                    cancel();
                    animations.remove(id);
                    finishJailing(player, sentence);
                    return;
                }
                Location base = player.getLocation();
                World world = player.getWorld();
                for (int strand = 0; strand < 2; strand++) {
                    for (int step = 0; step < 8; step++) {
                        double angle = ticks * 0.25 + step * 0.6 + strand * Math.PI;
                        Location point = base.clone().add(
                                Math.cos(angle) * 1.2, step * 0.3, Math.sin(angle) * 1.2);
                        world.spawnParticle(Particle.SOUL_FIRE_FLAME, point, 1, 0, 0, 0, 0);
                        if (step % 3 == 0) {
                            world.spawnParticle(Particle.LARGE_SMOKE, point, 1, 0, 0, 0, 0);
                        }
                    }
                }
                if (ticks % 20 == 0) {
                    world.playSound(base, Sound.ENTITY_WARDEN_HEARTBEAT, 1.5f, 1.0f);
                }
                ticks += 2;
            }
        }.runTaskTimer(this, 0L, 2L);
        animations.put(id, task);
    }
 
    private void finishJailing(Player player, Sentence sentence) {
        Location cell = jailLocation();
        if (!player.isOnline() || cell == null || !isJailed(player.getUniqueId())) {
            return;
        }
        // If the player is dead, the respawn handler places them in the cell.
        if (!player.isDead() && move(player, cell)) {
            cell.getWorld().strikeLightningEffect(cell);
        }
        sentence.inCell = true;
        saveData();
    }
 
    /** Releases an online player. Returns false if it has to be retried later. */
    private boolean release(Player player, Sentence sentence) {
        UUID id = player.getUniqueId();
        BukkitTask task = animations.remove(id);
        if (task != null) {
            task.cancel();
        }
        sentence.end = 0L;
        if (sentence.inCell) {
            if (player.isDead()) {
                return false;
            }
            Location back = resolve(sentence.previous, sentence.previousWorld);
            if (back == null) {
                back = Bukkit.getWorlds().getFirst().getSpawnLocation();
            }
            if (!move(player, back)) {
                return false;
            }
        }
        sentences.remove(id);
        player.sendActionBar(Component.empty());
        player.sendMessage(Component.text("You have been released from jail.", NamedTextColor.GREEN));
        return true;
    }
 
    private boolean move(Player player, Location target) {
        UUID id = player.getUniqueId();
        teleporting.add(id);
        try {
            player.leaveVehicle();
            player.eject();
            player.setFallDistance(0f);
            return player.teleport(target);
        } finally {
            teleporting.remove(id);
        }
    }
 
    private void tick() {
        boolean changed = false;
        for (UUID id : new ArrayList<>(sentences.keySet())) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) {
                continue;
            }
            Sentence sentence = sentences.get(id);
            long left = sentence.end - System.currentTimeMillis();
            if (left <= 0) {
                changed |= release(player, sentence);
            } else {
                player.sendActionBar(Component.text("Jailed: " + format(left) + " remaining",
                        NamedTextColor.RED, TextDecoration.BOLD));
            }
        }
        if (changed) {
            saveData();
        }
    }
 
    // ---------- Protections ----------
 
    private void block(Player player, Cancellable event) {
        if (player != null && isJailed(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        if (event.getRemover() instanceof Player player) {
            block(player, event);
        }
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommandUse(PlayerCommandPreprocessEvent event) {
        String root = event.getMessage().split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (!root.equals("/jailtime") && !root.equals("/customjail:jailtime")
                && isJailed(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            error(event.getPlayer(), "You can only use /jailtime while jailed.");
        }
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (animations.containsKey(event.getPlayer().getUniqueId()) && event.hasChangedPosition()) {
            Location stay = event.getFrom().clone();
            stay.setYaw(event.getTo().getYaw());
            stay.setPitch(event.getTo().getPitch());
            event.setTo(stay);
        }
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!teleporting.contains(event.getPlayer().getUniqueId())) {
            block(event.getPlayer(), event);
        }
    }
 
    @EventHandler(ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        block(event.getPlayer(), event);
    }
 
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        Location cell = jailLocation();
        Sentence sentence = sentences.get(event.getPlayer().getUniqueId());
        if (cell != null && sentence != null && sentence.inCell
                && isJailed(event.getPlayer().getUniqueId())) {
            event.setRespawnLocation(cell);
        }
    }
 
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        getServer().getScheduler().runTaskLater(this, () -> {
            UUID id = player.getUniqueId();
            Sentence sentence = sentences.get(id);
            if (!player.isOnline() || sentence == null || animations.containsKey(id)) {
                return;
            }
            if (isJailed(id)) {
                apply(player, sentence);
                saveData();
            } else if (release(player, sentence)) {
                saveData();
            }
        }, 1L);
    }
 
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        BukkitTask task = animations.remove(event.getPlayer().getUniqueId());
        if (task != null) {
            task.cancel();
        }
    }
 
    // ---------- Data ----------
 
    private void loadData() throws IOException, InvalidConfigurationException {
        if (!dataFile.exists()) {
            return;
        }
        YamlConfiguration data = new YamlConfiguration();
        data.load(dataFile);
        ConfigurationSection jailSection = data.getConfigurationSection("jail");
        if (jailSection != null) {
            jail = readPosition(jailSection);
            jailWorld = jailSection.getString("world");
        }
        ConfigurationSection players = data.getConfigurationSection("players");
        if (players == null) {
            return;
        }
        for (String key : players.getKeys(false)) {
            ConfigurationSection section = players.getConfigurationSection(key);
            if (section == null) {
                continue;
            }
            Sentence sentence = new Sentence();
            sentence.name = section.getString("name", "unknown");
            sentence.reason = section.getString("reason", "No reason given");
            sentence.end = section.getLong("end");
            sentence.inCell = section.getBoolean("in-cell");
            ConfigurationSection previous = section.getConfigurationSection("previous");
            if (previous != null) {
                sentence.previous = readPosition(previous);
                sentence.previousWorld = previous.getString("world");
            }
            sentences.put(UUID.fromString(key), sentence);
        }
    }
 
    private void saveData() {
        YamlConfiguration data = new YamlConfiguration();
        if (jail != null) {
            writePosition(data.createSection("jail"), jail, jailWorld);
        }
        sentences.forEach((id, sentence) -> {
            ConfigurationSection section = data.createSection("players." + id);
            section.set("name", sentence.name);
            section.set("reason", sentence.reason);
            section.set("end", sentence.end);
            section.set("in-cell", sentence.inCell);
            if (sentence.previousWorld != null) {
                writePosition(section.createSection("previous"), sentence.previous, sentence.previousWorld);
            }
        });
        try {
            data.save(dataFile);
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "Could not save data.yml", e);
        }
    }
 
    private static Location readPosition(ConfigurationSection s) {
        return new Location(null, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
    }
 
    private static void writePosition(ConfigurationSection s, Location location, String world) {
        s.set("world", world);
        s.set("x", location.getX());
        s.set("y", location.getY());
        s.set("z", location.getZ());
        s.set("yaw", location.getYaw());
        s.set("pitch", location.getPitch());
    }
 
    private static Location resolve(Location position, String worldKey) {
        if (position == null || worldKey == null) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(worldKey);
        World world = key == null ? null : Bukkit.getWorld(key);
        if (world == null) {
            return null;
        }
        Location location = position.clone();
        location.setWorld(world);
        return location;
    }
 
    private Location jailLocation() {
        return resolve(jail, jailWorld);
    }
 
    // ---------- Utilities ----------
 
   
