package dev.arcsmp.polaritysteal;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PolaritySteal extends JavaPlugin implements Listener, TabExecutor {

    private static final int MAX = 10;

    private NamespacedKey levelKey;
    private final List<PotionEffectType> positive = new ArrayList<>();
    private final List<PotionEffectType> negative = new ArrayList<>();
    private final Set<PotionEffectType> managed = new HashSet<>();
    private boolean loseOnAnyDeath;
    private int amplifier;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        levelKey = new NamespacedKey(this, "polarity");
        loadSettings();

        getServer().getPluginManager().registerEvents(this, this);
        var cmd = getCommand("polarity");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        // Safety net: re-applies effects if someone drinks milk, etc.
        getServer().getScheduler().runTaskTimer(this, () -> {
            for (Player p : getServer().getOnlinePlayers()) applyEffects(p);
        }, 100L, 100L);
    }

    @Override
    public void onDisable() {
        // Clear our infinite effects so nothing lingers if the plugin is removed.
        for (Player p : getServer().getOnlinePlayers()) clearManaged(p);
    }

    private void loadSettings() {
        reloadConfig();
        loseOnAnyDeath = getConfig().getBoolean("lose-point-on-any-death", true);
        amplifier = Math.max(0, getConfig().getInt("effect-amplifier", 0));
        positive.clear();
        negative.clear();
        managed.clear();
        readEffects("positive", positive);
        readEffects("negative", negative);
        managed.addAll(positive);
        managed.addAll(negative);
        if (positive.size() < MAX || negative.size() < MAX) {
            getLogger().warning("Config needs " + MAX + " valid effects in both lists; "
                    + "high levels will give fewer effects than their number.");
        }
    }

    private void readEffects(String path, List<PotionEffectType> out) {
        for (String raw : getConfig().getStringList(path)) {
            NamespacedKey k = NamespacedKey.fromString(raw.toLowerCase());
            PotionEffectType type = k == null ? null : Registry.EFFECT.get(k);
            if (type == null) {
                getLogger().warning("Unknown effect '" + raw + "' in " + path + " - skipped.");
            } else if (!out.contains(type)) {
                out.add(type);
            }
        }
    }

    // ---------- Polarity data ----------

    public int getLevel(Player p) {
        return p.getPersistentDataContainer().getOrDefault(levelKey, PersistentDataType.INTEGER, 0);
    }

    public void setLevel(Player p, int level) {
        level = Math.max(-MAX, Math.min(MAX, level));
        p.getPersistentDataContainer().set(levelKey, PersistentDataType.INTEGER, level);
        applyEffects(p);
    }

    // ---------- Effects ----------

    private List<PotionEffectType> desiredEffects(int level) {
        if (level > 0) return positive.subList(0, Math.min(level, positive.size()));
        if (level < 0) return negative.subList(0, Math.min(-level, negative.size()));
        return List.of();
    }

    private boolean isOurs(PotionEffect e) {
        return e != null && e.getDuration() == PotionEffect.INFINITE_DURATION;
    }

    private void clearManaged(Player p) {
        for (PotionEffectType t : managed) {
            if (isOurs(p.getPotionEffect(t))) p.removePotionEffect(t);
        }
    }

    public void applyEffects(Player p) {
        List<PotionEffectType> desired = desiredEffects(getLevel(p));

        // Remove our infinite effects that no longer belong to this level.
        for (PotionEffectType t : managed) {
            if (!desired.contains(t) && isOurs(p.getPotionEffect(t))) p.removePotionEffect(t);
        }
        // Add / restore the ones that do.
        for (PotionEffectType t : desired) {
            PotionEffect cur = p.getPotionEffect(t);
            if (!isOurs(cur) || cur.getAmplifier() != amplifier) {
                p.addPotionEffect(new PotionEffect(t, PotionEffect.INFINITE_DURATION, amplifier, true, false, true));
            }
        }
    }

    // ---------- Events ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        applyEffects(e.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        getServer().getScheduler().runTask(this, () -> applyEffects(p));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        boolean pvp = killer != null && !killer.equals(victim);

        if (pvp) {
            change(killer, +1, "You killed " + victim.getName() + ".");
        }
        if (pvp || loseOnAnyDeath) {
            change(victim, -1, "You died.");
        }
    }

    private void change(Player p, int delta, String reason) {
        int before = getLevel(p);
        int after = Math.max(-MAX, Math.min(MAX, before + delta));
        if (after == before) {
            p.sendMessage(Component.text(reason + " Polarity stays at " + format(after) + " (limit).", NamedTextColor.GRAY));
            return;
        }
        setLevel(p, after);
        p.sendMessage(Component.text(reason + " Polarity: " + format(before) + " -> " + format(after),
                after > before ? NamedTextColor.GREEN : NamedTextColor.RED));
    }

    private static String format(int level) {
        return level > 0 ? "+" + level : String.valueOf(level);
    }

    // ---------- Command ----------

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0) {
            if (s instanceof Player p) {
                show(s, p);
            } else {
                s.sendMessage("Usage: /polarity <player>");
            }
            return true;
        }

        String sub = a[0].toLowerCase();
        if (sub.equals("reload") || sub.equals("set") || sub.equals("reset")) {
            if (!s.hasPermission("polaritysteal.admin")) {
                s.sendMessage(Component.text("No permission.", NamedTextColor.RED));
                return true;
            }
        }

        switch (sub) {
            case "reload" -> {
                loadSettings();
                getServer().getOnlinePlayers().forEach(this::applyEffects);
                s.sendMessage(Component.text("PolaritySteal reloaded.", NamedTextColor.GREEN));
            }
            case "set" -> {
                if (a.length < 3) return usage(s, "/polarity set <player> <-10..10>");
                Player t = getServer().getPlayerExact(a[1]);
                if (t == null) return notFound(s);
                try {
                    int v = Integer.parseInt(a[2].replace("+", ""));
                    if (v < -MAX || v > MAX) throw new NumberFormatException();
                    setLevel(t, v);
                    s.sendMessage(Component.text(t.getName() + " is now " + format(v) + ".", NamedTextColor.GREEN));
                } catch (NumberFormatException ex) {
                    s.sendMessage(Component.text("Level must be a whole number from -10 to 10.", NamedTextColor.RED));
                }
            }
            case "reset" -> {
                if (a.length < 2) return usage(s, "/polarity reset <player>");
                Player t = getServer().getPlayerExact(a[1]);
                if (t == null) return notFound(s);
                setLevel(t, 0);
                s.sendMessage(Component.text(t.getName() + " reset to 0.", NamedTextColor.GREEN));
            }
            default -> {
                Player t = getServer().getPlayerExact(a[0]);
                if (t == null) return notFound(s);
                if (!t.equals(s) && !s.hasPermission("polaritysteal.view.others")) {
                    s.sendMessage(Component.text("No permission.", NamedTextColor.RED));
                    return true;
                }
                show(s, t);
            }
        }
        return true;
    }

    private void show(CommandSender to, Player p) {
        int lvl = getLevel(p);
        to.sendMessage(Component.text(p.getName() + "'s polarity: " + format(lvl)
                        + " (" + desiredEffects(lvl).size() + " effects)",
                lvl > 0 ? NamedTextColor.GREEN : lvl < 0 ? NamedTextColor.RED : NamedTextColor.YELLOW));
    }

    private boolean usage(CommandSender s, String u) {
        s.sendMessage(Component.text("Usage: " + u, NamedTextColor.RED));
        return true;
    }

    private boolean notFound(CommandSender s) {
        s.sendMessage(Component.text("Player not found (must be online).", NamedTextColor.RED));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        boolean admin = s.hasPermission("polaritysteal.admin");
        if (a.length == 1) {
            if (admin) out.addAll(List.of("set", "reset", "reload"));
            getServer().getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (a.length == 2 && admin && (a[0].equalsIgnoreCase("set") || a[0].equalsIgnoreCase("reset"))) {
            getServer().getOnlinePlayers().forEach(p -> out.add(p.getName()));
        }
        String prefix = a[a.length - 1].toLowerCase();
        out.removeIf(x -> !x.toLowerCase().startsWith(prefix));
        return out;
    }
}
