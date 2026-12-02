package pl.npcpush;

import de.oliver.fancynpcs.api.FancyNpcsPlugin;
import de.oliver.fancynpcs.api.Npc;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.time.Duration;
import java.util.*;

public class NpcPush extends JavaPlugin implements TabExecutor {

    private static final List<String> KEYS = List.of("radius", "horizontal", "vertical");
    private static final List<String> GLOBAL_KEYS =
            List.of("radius", "horizontal", "vertical", "interval-ticks", "max-y-diff", "cooldown-ms");

    private BukkitTask task;
    private final Map<UUID, Long> lastPush = new HashMap<>();
    private final Map<UUID, Long> lastTitle = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getCommand("npcpush").setExecutor(this);
        getCommand("npcpush").setTabCompleter(this);
        start();
    }

    @Override
    public void onDisable() {
        if (task != null) task.cancel();
    }

    private void start() {
        if (task != null) task.cancel();
        int interval = Math.max(1, getConfig().getInt("interval-ticks", 1));
        task = Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, interval);
    }

    private double val(String npcName, String key) {
        String path = "npcs." + npcName.toLowerCase() + "." + key;
        if (getConfig().isSet(path)) return getConfig().getDouble(path);
        return getConfig().getDouble(key);
    }

    private void tick() {
        Collection<Npc> npcs = FancyNpcsPlugin.get().getNpcManager().getAllNpcs();
        if (npcs.isEmpty()) return;

        double maxY = getConfig().getDouble("max-y-diff", 2.0);
        long cooldown = getConfig().getLong("cooldown-ms", 0);
        boolean creative = getConfig().getBoolean("affect-creative", true);
        long now = System.currentTimeMillis();

        for (Npc npc : npcs) {
            Location nl = npc.getData().getLocation();
            if (nl == null || nl.getWorld() == null) continue;
            String name = npc.getData().getName();
            double radius = val(name, "radius");
            double radiusSq = radius * radius;

            for (Player p : nl.getWorld().getPlayers()) {
                if (p.hasPermission("npcpush.bypass")) continue;
                if (!creative && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) continue;

                Location pl = p.getLocation();
                double dx = pl.getX() - nl.getX();
                double dz = pl.getZ() - nl.getZ();
                if (dx * dx + dz * dz > radiusSq) continue;
                if (Math.abs(pl.getY() - nl.getY()) > maxY) continue;

                if (cooldown > 0) {
                    Long last = lastPush.get(p.getUniqueId());
                    if (last != null && now - last < cooldown) continue;
                    lastPush.put(p.getUniqueId(), now);
                }

                Vector dir = new Vector(dx, 0, dz);
                if (dir.lengthSquared() < 1.0E-6) {
                    dir = pl.getDirection().setY(0).multiply(-1); // stoi dokładnie w NPC
                    if (dir.lengthSquared() < 1.0E-6) dir = new Vector(1, 0, 0);
                }
                dir.normalize().multiply(val(name, "horizontal")).setY(val(name, "vertical"));
                p.setVelocity(dir);
                sendTitle(p, now);

                String sound = getConfig().getString("sound", "");
                if (sound != null && !sound.isEmpty()) {
                    try {
                        p.playSound(pl, Sound.valueOf(sound.toUpperCase()),
                                (float) getConfig().getDouble("sound-volume", 1.0),
                                (float) getConfig().getDouble("sound-pitch", 1.0));
                    } catch (IllegalArgumentException ignored) { }
                }
            }
        }
    }

    private Component color(String text) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(text == null ? "" : text);
    }

    private void sendTitle(Player p, long now) {
        if (!getConfig().getBoolean("title.enabled", true)) return;
        long every = getConfig().getLong("title.resend-ms", 400);
        Long last = lastTitle.get(p.getUniqueId());
        if (last != null && now - last < every) return;
        lastTitle.put(p.getUniqueId(), now);

        Title t = Title.title(
                color(getConfig().getString("title.title", "")),
                color(getConfig().getString("title.subtitle", "")),
                Title.Times.times(
                        Duration.ofMillis(getConfig().getLong("title.fade-in-ms", 0)),
                        Duration.ofMillis(getConfig().getLong("title.stay-ms", 1000)),
                        Duration.ofMillis(getConfig().getLong("title.fade-out-ms", 300))));
        p.showTitle(t);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (!s.hasPermission("npcpush.admin")) {
            s.sendMessage("§cBrak uprawnień.");
            return true;
        }
        if (a.length == 0 || a[0].equalsIgnoreCase("info")) {
            s.sendMessage("§6NpcPush §7radius=" + getConfig().getDouble("radius")
                    + " horizontal=" + getConfig().getDouble("horizontal")
                    + " vertical=" + getConfig().getDouble("vertical")
                    + " interval=" + getConfig().getInt("interval-ticks"));
            s.sendMessage("§7/npcpush set <" + String.join("|", GLOBAL_KEYS) + "> <wartość>");
            s.sendMessage("§7/npcpush npc <nazwa> <" + String.join("|", KEYS) + "|reset> [wartość]");
            s.sendMessage("§7/npcpush reload");
            return true;
        }
        switch (a[0].toLowerCase()) {
            case "reload" -> {
                reloadConfig();
                start();
                s.sendMessage("§aPrzeładowano.");
            }
            case "set" -> {
                if (a.length < 3 || !GLOBAL_KEYS.contains(a[1])) {
                    s.sendMessage("§c/npcpush set <" + String.join("|", GLOBAL_KEYS) + "> <wartość>");
                    return true;
                }
                try {
                    double v = Double.parseDouble(a[2]);
                    if (a[1].equals("interval-ticks") || a[1].equals("cooldown-ms")) getConfig().set(a[1], (int) v);
                    else getConfig().set(a[1], v);
                    saveConfig();
                    start();
                    s.sendMessage("§a" + a[1] + " = " + a[2]);
                } catch (NumberFormatException e) {
                    s.sendMessage("§cTo nie liczba.");
                }
            }
            case "npc" -> {
                if (a.length < 3) {
                    s.sendMessage("§c/npcpush npc <nazwa> <" + String.join("|", KEYS) + "|reset> [wartość]");
                    return true;
                }
                String base = "npcs." + a[1].toLowerCase();
                if (a[2].equalsIgnoreCase("reset")) {
                    getConfig().set(base, null);
                    saveConfig();
                    s.sendMessage("§aUsunięto nadpisania dla " + a[1]);
                    return true;
                }
                if (a.length < 4 || !KEYS.contains(a[2])) {
                    s.sendMessage("§c/npcpush npc <nazwa> <" + String.join("|", KEYS) + "|reset> <wartość>");
                    return true;
                }
                try {
                    getConfig().set(base + "." + a[2], Double.parseDouble(a[3]));
                    saveConfig();
                    s.sendMessage("§a" + a[1] + "." + a[2] + " = " + a[3]);
                } catch (NumberFormatException e) {
                    s.sendMessage("§cTo nie liczba.");
                }
            }
            default -> s.sendMessage("§c/npcpush <info|reload|set|npc>");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (a.length == 1) return filter(List.of("info", "reload", "set", "npc"), a[0]);
        if (a.length == 2 && a[0].equalsIgnoreCase("set")) return filter(GLOBAL_KEYS, a[1]);
        if (a.length == 2 && a[0].equalsIgnoreCase("npc")) {
            List<String> names = new ArrayList<>();
            FancyNpcsPlugin.get().getNpcManager().getAllNpcs().forEach(n -> names.add(n.getData().getName()));
            return filter(names, a[1]);
        }
        if (a.length == 3 && a[0].equalsIgnoreCase("npc")) {
            List<String> k = new ArrayList<>(KEYS);
            k.add("reset");
            return filter(k, a[2]);
        }
        return List.of();
    }

    private List<String> filter(List<String> in, String prefix) {
        List<String> out = new ArrayList<>();
        for (String s : in) if (s.toLowerCase().startsWith(prefix.toLowerCase())) out.add(s);
        return out;
    }
}
