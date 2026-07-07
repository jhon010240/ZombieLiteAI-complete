package com.universocraft.zombieliteai;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

public final class ZombieLiteAIPlugin extends JavaPlugin implements Listener {
    private final Random random = new Random();
    private BukkitTask task;
    private long startedAt;
    private NamespacedKey variantKey;
    private Set<Material> breakableBlocks = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        startedAt = System.currentTimeMillis();
        variantKey = new NamespacedKey(this, "variant");
        loadBreakableBlocks();
        Bukkit.getPluginManager().registerEvents(this, this);
        startTask();
        getLogger().info("ZombieLiteAI enabled.");
    }

    @Override
    public void onDisable() {
        if (task != null) task.cancel();
    }

    private void startTask() {
        if (task != null) task.cancel();
        long interval = Math.max(5, getConfig().getLong("settings.tick-interval", 20));
        task = Bukkit.getScheduler().runTaskTimer(this, this::tickZombies, interval, interval);
    }

    private boolean enabled() {
        return getConfig().getBoolean("settings.enabled", true);
    }

    private int stage() {
        long minutes = Math.max(1, getConfig().getLong("scaling.stage-length-minutes", 4320));
        int max = Math.max(0, getConfig().getInt("scaling.max-stage", 8));
        long uptimeMinutes = Math.max(0, (System.currentTimeMillis() - startedAt) / 60000L);
        return Math.min(max, (int) (uptimeMinutes / minutes));
    }

    @EventHandler
    public void onZombieSpawn(CreatureSpawnEvent event) {
        if (!enabled()) return;
        if (event.getEntityType() != EntityType.ZOMBIE) return;
        if (getConfig().getBoolean("settings.only-natural-zombies", false)
                && event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL) return;
        Zombie zombie = (Zombie) event.getEntity();
        setupZombie(zombie);
    }

    @EventHandler
    public void onZombieHit(EntityDamageByEntityEvent event) {
        if (!enabled()) return;
        if (!(event.getDamager() instanceof Zombie zombie)) return;
        if (!(event.getEntity() instanceof Player player)) return;
        if (getConfig().getBoolean("horde.enabled", true) && random.nextDouble() < getConfig().getDouble("horde.call-chance", 0.18)) {
            callHorde(zombie, player);
        }
    }

    private void tickZombies() {
        if (!enabled()) return;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (!(entity instanceof Zombie zombie)) continue;
                if (zombie.isDead() || !zombie.isValid()) continue;

                if (!zombie.getPersistentDataContainer().has(variantKey, PersistentDataType.STRING)) {
                    setupZombie(zombie);
                }

                Player target = nearestPlayer(zombie, getConfig().getDouble("zombies.target-check-range", 42.0));
                if (target == null) continue;
                zombie.setTarget(target);

                if (getConfig().getBoolean("zombies.avoid-burning-in-day", true)) protectFromSun(zombie);
                if (getConfig().getBoolean("leap.enabled", true)) tryLeap(zombie, target);
                if (getConfig().getBoolean("breaking.enabled", true)) tryBreakBlock(zombie, target);
            }
        }
    }

    private void setupZombie(Zombie zombie) {
        int s = stage();
        String variant = chooseVariant();
        zombie.getPersistentDataContainer().set(variantKey, PersistentDataType.STRING, variant);
        zombie.setRemoveWhenFarAway(true);
        zombie.setCanPickupItems(false);
        zombie.setBaby(false);

        double health = getConfig().getDouble("zombies.base-health", 20.0) + s * getConfig().getDouble("zombies.stage-health-bonus", 3.0);
        double damage = getConfig().getDouble("zombies.base-damage", 3.0) + s * getConfig().getDouble("zombies.stage-damage-bonus", 0.35);
        double speed = getConfig().getDouble("zombies.base-speed", 0.25) + s * getConfig().getDouble("zombies.stage-speed-bonus", 0.012);
        double range = getConfig().getDouble("zombies.base-follow-range", 32.0) + s * getConfig().getDouble("zombies.stage-follow-range-bonus", 2.0);

        if (variant.equals("SPRINTER")) speed += 0.07;
        if (variant.equals("BRUISER")) { health += 18.0; damage += 1.5; speed -= 0.02; }
        if (variant.equals("SCOUT")) range += 16.0;

        setAttribute(zombie, Attribute.GENERIC_MAX_HEALTH, health);
        setAttribute(zombie, Attribute.GENERIC_ATTACK_DAMAGE, damage);
        setAttribute(zombie, Attribute.GENERIC_MOVEMENT_SPEED, Math.min(speed, 0.43));
        setAttribute(zombie, Attribute.GENERIC_FOLLOW_RANGE, range);
        zombie.setHealth(Math.min(health, getMaxHealth(zombie)));
    }

    private void setAttribute(LivingEntity entity, Attribute attr, double value) {
        AttributeInstance instance = entity.getAttribute(attr);
        if (instance != null) instance.setBaseValue(value);
    }

    private double getMaxHealth(LivingEntity entity) {
        AttributeInstance instance = entity.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        return instance == null ? 20.0 : instance.getValue();
    }

    private String chooseVariant() {
        if (!getConfig().getBoolean("variants.enabled", true)) return "NORMAL";
        double r = random.nextDouble();
        double sprinter = getConfig().getDouble("variants.sprinter-chance", 0.10);
        double bruiser = getConfig().getDouble("variants.bruiser-chance", 0.08);
        double scout = getConfig().getDouble("variants.scout-chance", 0.08);
        if (r < sprinter) return "SPRINTER";
        if (r < sprinter + bruiser) return "BRUISER";
        if (r < sprinter + bruiser + scout) return "SCOUT";
        return "NORMAL";
    }

    private Player nearestPlayer(Zombie zombie, double range) {
        Player best = null;
        double bestDistance = range * range;
        for (Player player : zombie.getWorld().getPlayers()) {
            if (player.isDead() || player.getGameMode().name().equals("SPECTATOR") || player.getGameMode().name().equals("CREATIVE")) continue;
            double dist = player.getLocation().distanceSquared(zombie.getLocation());
            if (dist < bestDistance) {
                bestDistance = dist;
                best = player;
            }
        }
        return best;
    }

    private void callHorde(Zombie caller, Player target) {
        double radius = getConfig().getDouble("horde.call-radius", 18.0);
        for (Entity nearby : caller.getNearbyEntities(radius, radius, radius)) {
            if (nearby instanceof Zombie zombie && zombie != caller) {
                zombie.setTarget(target);
            }
        }
    }

    private void tryLeap(Zombie zombie, Player target) {
        double chance = getConfig().getDouble("leap.chance", 0.10);
        if (random.nextDouble() > chance) return;
        double dist = zombie.getLocation().distance(target.getLocation());
        if (dist < getConfig().getDouble("leap.min-distance", 4.0) || dist > getConfig().getDouble("leap.max-distance", 12.0)) return;
        if (!zombie.isOnGround()) return;
        Vector direction = target.getLocation().toVector().subtract(zombie.getLocation().toVector()).normalize();
        direction.multiply(getConfig().getDouble("leap.horizontal-power", 0.45));
        direction.setY(getConfig().getDouble("leap.vertical-power", 0.28));
        zombie.setVelocity(direction);
    }

    private void tryBreakBlock(Zombie zombie, Player target) {
        if (random.nextDouble() > getConfig().getDouble("breaking.chance", 0.18)) return;
        if (zombie.getLocation().distance(target.getLocation()) >  getConfig().getDouble("breaking.max-distance", 2.3) + 4.0) return;
        Block block = zombie.getEyeLocation().add(zombie.getLocation().getDirection().normalize().multiply(1.2)).getBlock();
        if (!breakableBlocks.contains(block.getType())) return;
        block.breakNaturally(false);
        if (getConfig().getBoolean("settings.debug", false)) {
            getLogger().info("Zombie broke " + block.getType() + " near " + block.getLocation());
        }
    }

    private void protectFromSun(Zombie zombie) {
        if (zombie.getWorld().getTime() < 12300 || zombie.getWorld().getTime() > 23850) {
            if (zombie.getEquipment() != null && zombie.getEquipment().getHelmet() == null) {
                zombie.getEquipment().setHelmet(new ItemStack(Material.LEATHER_HELMET));
                zombie.getEquipment().setHelmetDropChance(0.0f);
            }
        }
    }

    private void loadBreakableBlocks() {
        breakableBlocks.clear();
        List<String> names = getConfig().getStringList("breaking.blocks");
        for (String name : names) {
            try {
                Material mat = Material.valueOf(name.toUpperCase(Locale.ROOT));
                breakableBlocks.add(mat);
            } catch (IllegalArgumentException ignored) {
                getLogger().warning("Invalid breakable block in config: " + name);
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(ChatColor.GREEN + "ZombieLiteAI: /zombielite reload | status | stage");
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            loadBreakableBlocks();
            startTask();
            sender.sendMessage(ChatColor.GREEN + "ZombieLiteAI config reloaded.");
            return true;
        }
        if (args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(ChatColor.GREEN + "ZombieLiteAI enabled: " + enabled());
            sender.sendMessage(ChatColor.GREEN + "Current stage: " + stage());
            sender.sendMessage(ChatColor.GREEN + "Breakable blocks loaded: " + breakableBlocks.size());
            return true;
        }
        if (args[0].equalsIgnoreCase("stage")) {
            sender.sendMessage(ChatColor.GREEN + "Current zombie difficulty stage: " + stage());
            return true;
        }
        return false;
    }
}
