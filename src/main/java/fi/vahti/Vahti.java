package fi.vahti;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.ban.BanListType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.*;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class Vahti extends JavaPlugin implements Listener {
    private YamlData data;
    private final Set<UUID> vanished = new HashSet<>();
    private final Set<UUID> frozen = new HashSet<>();
    private final Map<UUID, PlayerProfile> originals = new HashMap<>();
    private final Map<String, Deque<Long>> veins = new HashMap<>();
    private final Map<String, Location> lastOre = new HashMap<>();
    private final Map<String, Long> cooldown = new HashMap<>();

    private static class YamlData {
        final File file;
        final org.bukkit.configuration.file.YamlConfiguration yml;
        YamlData(File file) {
            this.file = file;
            this.yml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        data = new YamlData(new File(getDataFolder(), "data.yml"));
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Checks(this), this);
    }

    @Override
    public void onDisable() {
        originals.forEach((id, profile) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.setPlayerProfile(profile);
        });
        save();
    }

    private void save() {
        try { data.yml.save(data.file); }
        catch (IOException e) { getLogger().warning("Tallennus epäonnistui: " + e.getMessage()); }
    }

    // ---------- roolit ja nimet ----------
    String realName(Player p) {
        PlayerProfile o = originals.get(p.getUniqueId());
        return o != null ? o.getName() : p.getName();
    }

    private boolean listed(String path, Player p) {
        return getConfig().getStringList(path).stream().anyMatch(realName(p)::equalsIgnoreCase);
    }

    private boolean isOwner(CommandSender s) {
        if (s instanceof ConsoleCommandSender) return true;
        return s instanceof Player p && (p.hasPermission("vahti.owner") || listed("owners", p));
    }

    boolean isStaff(CommandSender s) {
        return isOwner(s) || s instanceof Player p && (p.hasPermission("vahti.admin") || listed("admins", p));
    }

    private Player online(String name) {
        for (Player p : Bukkit.getOnlinePlayers())
            if (realName(p).equalsIgnoreCase(name)) return p;
        return null;
    }

    private UUID find(String name) {
        Player p = online(name);
        if (p != null) return p.getUniqueId();
        var section = data.yml.getConfigurationSection("players");
        if (section != null)
            for (String id : section.getKeys(false))
                if (name.equalsIgnoreCase(section.getString(id + ".name"))) return UUID.fromString(id);
        OfflinePlayer off = Bukkit.getOfflinePlayerIfCached(name);
        return off != null ? off.getUniqueId() : null;
    }

    // ---------- viestit ----------
    static Component key(String s) {
        return Component.text(s, NamedTextColor.DARK_PURPLE).decorate(TextDecoration.BOLD);
    }

    static Component txt(String s) {
        return Component.text(s, NamedTextColor.GRAY);
    }

    void report(Component body) {
        Component msg = Component.text("<" + getConfig().getString("server-name") + "> ", NamedTextColor.WHITE)
                .append(body);
        for (Player p : Bukkit.getOnlinePlayers())
            if (isStaff(p)) p.sendMessage(msg);
        getServer().getConsoleSender().sendMessage(msg);
        List<String> log = new ArrayList<>(data.yml.getStringList("log"));
        log.add(MiniMessage.miniMessage().serialize(msg));
        while (log.size() > 20) log.remove(0);
        data.yml.set("log", log);
        save();
    }

    // ---------- varoitukset ja bannit ----------
    private void warn(UUID id, String name, String reason) {
        int max = getConfig().getInt("warnings-before-ban");
        int count = data.yml.getInt("players." + id + ".count") + 1;
        data.yml.set("players." + id + ".name", name);
        data.yml.set("players." + id + ".count", count);
        report(key("VAROITUS ").append(key(name)).append(txt(" epäilty syy: ")).append(key(reason))
                .append(txt(" (" + count + "/" + max + ")")));
        Player p = Bukkit.getPlayer(id);
        if (p != null) p.sendMessage(txt("Sait varoituksen: ").append(key(reason)));
        if (count >= max) ban(id, name, getConfig().getInt("ban-days"), reason);
    }

    private void ban(UUID id, String name, int days, String reason) {
        Player p = Bukkit.getPlayer(id);
        PlayerProfile original = originals.remove(id);
        if (p != null && original != null) p.setPlayerProfile(original);
        Bukkit.getOfflinePlayer(id).ban(reason, Duration.ofDays(days), getConfig().getString("server-name"));
        data.yml.set("players." + id + ".name", name);
        data.yml.set("players." + id + ".count", 0);
        if (p != null && p.isOnline()) p.kick(Component.text("Sait bannin: " + reason + " (" + days + " pv)"));
        report(key("BAN ").append(key(name)).append(txt(" syy: ")).append(key(reason))
                .append(txt(" aika: ")).append(key(days + " päivää")));
    }

    void suspicious(Player p, String reason) {
        String k = p.getUniqueId() + reason;
        long now = System.currentTimeMillis();
        if (now - cooldown.getOrDefault(k, 0L) < 300_000) return;
        cooldown.put(k, now);
        warn(p.getUniqueId(), realName(p), reason);
    }

    // ---------- tapahtumat ----------
    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (isStaff(p) || p.getGameMode() == GameMode.CREATIVE) return;
        Material m = e.getBlock().getType();
        boolean debris = m == Material.ANCIENT_DEBRIS;
        if (!debris && m != Material.DIAMOND_ORE && m != Material.DEEPSLATE_DIAMOND_ORE) return;

        String k = p.getUniqueId() + (debris ? "d" : "t");
        Location here = e.getBlock().getLocation();
        Location last = lastOre.put(k, here);
        // saman suonen palikat lasketaan vain kerran
        if (last != null && last.getWorld() == here.getWorld() && last.distanceSquared(here) <= 16) return;

        long now = System.currentTimeMillis();
        long window = getConfig().getInt("xray.window-minutes") * 60_000L;
        Deque<Long> q = veins.computeIfAbsent(k, x -> new ArrayDeque<>());
        q.add(now);
        while (now - q.peekFirst() > window) q.removeFirst();
        if (q.size() >= getConfig().getInt(debris ? "xray.debris-veins" : "xray.diamond-veins")) {
            q.clear();
            suspicious(p, "mahdollinen x-ray (" + (debris ? "netheriitti" : "timantti") + ")");
        }
    }

    @EventHandler
    public void onCommandUse(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (isStaff(p)) return;
        String cmd = e.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        cmd = cmd.substring(cmd.indexOf(':') + 1);
        if (getConfig().getStringList("warn-commands").contains(cmd)) suspicious(p, "komento /" + cmd);
        else if (getConfig().getStringList("notify-commands").contains(cmd))
            report(txt("Epäilyttävä: ").append(key(realName(p))).append(txt(" yritti ")).append(key("/" + cmd)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (isStaff(p)) return;
        for (UUID id : vanished) {
            Player hidden = Bukkit.getPlayer(id);
            if (hidden != null) p.hidePlayer(this, hidden);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        if (vanished.remove(p.getUniqueId())) {
            e.quitMessage(null);
            for (Player other : Bukkit.getOnlinePlayers()) other.showPlayer(this, p);
        }
        PlayerProfile original = originals.remove(p.getUniqueId());
        if (original != null) p.setPlayerProfile(original);
        if (frozen.contains(p.getUniqueId()))
            report(key(realName(p)).append(txt(" poistui jäädytettynä")));
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (frozen.contains(e.getPlayer().getUniqueId()) && e.hasChangedPosition()) e.setCancelled(true);
    }

    // ---------- komennot ----------
    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] a) {
        String c = command.getName();
        if (!isStaff(s) || c.equals("apply") && !isOwner(s)) {
            s.sendMessage(txt("Ei oikeutta."));
            return true;
        }
        if (c.equals("vahtiloki")) {
            data.yml.getStringList("log").forEach(l -> s.sendMessage(MiniMessage.miniMessage().deserialize(l)));
            return true;
        }
        if (c.equals("sc")) {
            if (a.length == 0) return false;
            Component m = key("[Staff] ").append(txt(s.getName() + ": " + String.join(" ", a)));
            for (Player p : Bukkit.getOnlinePlayers()) if (isStaff(p)) p.sendMessage(m);
            return true;
        }
        if (c.equals("vanish") || c.equals("disguise")) {
            if (!(s instanceof Player p)) { s.sendMessage("Vain pelissä."); return true; }
            if (c.equals("vanish")) vanish(p);
            else if (a.length == 1 && a[0].equalsIgnoreCase("self")) disguise(p);
            else if (a.length == 1 && a[0].equalsIgnoreCase("off")) undisguise(p);
            else return false;
            return true;
        }
        if (a.length == 0) return false;
        UUID id = find(a[0]);
        if (id == null) { s.sendMessage(txt("Pelaajaa ei löydy.")); return true; }
        Player t = Bukkit.getPlayer(id);
        String name = t != null ? realName(t) : data.yml.getString("players." + id + ".name", a[0]);
        if (t != null && isStaff(t) && (c.equals("warn") || c.equals("sban") || c.equals("freeze")) && !isOwner(s)) {
            s.sendMessage(txt("Et voi tehdä tätä henkilökunnalle."));
            return true;
        }
        switch (c) {
            case "apply" -> {
                data.yml.set("players." + id + ".count", 0);
                ProfileBanList bans = Bukkit.getBanList(BanListType.PROFILE);
                bans.pardon(Bukkit.createProfile(id, name));
                report(txt("Varoitukset ja bannit ohitettu: ").append(key(name)));
            }
            case "warns" -> s.sendMessage(key(name).append(txt(" varoituksia: "
                    + data.yml.getInt("players." + id + ".count"))));
            case "warn" -> {
                if (a.length < 2) return false;
                warn(id, name, String.join(" ", Arrays.copyOfRange(a, 1, a.length)));
            }
            case "sban" -> {
                if (a.length < 3 || !a[1].matches("[1-9]\\d{0,3}")) return false;
                ban(id, name, Integer.parseInt(a[1]), String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
            }
            case "freeze" -> {
                if (t == null) { s.sendMessage(txt("Pelaaja ei ole paikalla.")); return true; }
                boolean on = frozen.add(id);
                if (!on) frozen.remove(id);
                t.sendMessage(txt(on ? "Sinut on jäädytetty, odota." : "Voit taas liikkua."));
                s.sendMessage(key(name).append(txt(on ? " jäädytetty" : " vapautettu")));
            }
            case "invsee" -> {
                if (s instanceof Player p && t != null) p.openInventory(t.getInventory());
                else s.sendMessage(txt("Pelaaja ei ole paikalla."));
            }
            default -> { return false; }
        }
        save();
        return true;
    }

    private void vanish(Player p) {
        boolean on = vanished.add(p.getUniqueId());
        if (!on) vanished.remove(p.getUniqueId());
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (on && !isStaff(other)) other.hidePlayer(this, p);
            else other.showPlayer(this, p);
        }
        p.sendMessage(txt("Näkymättömyys ").append(key(on ? "PÄÄLLÄ" : "POIS")));
    }

    private void disguise(Player p) {
        List<String> skins = getConfig().getStringList("disguise-skins");
        var r = ThreadLocalRandom.current();
        String[] first = {"Pikku", "Iso", "Nopea", "Hiljainen", "Metsa", "Yo"};
        String[] second = {"Kettu", "Karhu", "Ilves", "Susi", "Majava", "Pollo"};
        String name = first[r.nextInt(first.length)] + second[r.nextInt(second.length)] + r.nextInt(10, 100);
        String skin = skins.isEmpty() ? null : skins.get(r.nextInt(skins.size()));
        UUID id = p.getUniqueId();
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            PlayerProfile source = skin == null ? null : Bukkit.createProfile(skin);
            if (source != null) source.complete(true);
            Bukkit.getScheduler().runTask(this, () -> {
                if (!p.isOnline()) return;
                originals.putIfAbsent(id, p.getPlayerProfile());
                PlayerProfile fake = Bukkit.createProfile(id, name);
                if (source != null) fake.setProperties(source.getProperties());
                p.setPlayerProfile(fake);
                p.displayName(Component.text(name));
                p.playerListName(Component.text(name));
                p.sendMessage(txt("Olet nyt ").append(key(name)));
            });
        });
    }

    private void undisguise(Player p) {
        PlayerProfile original = originals.remove(p.getUniqueId());
        if (original == null) { p.sendMessage(txt("Sinulla ei ole valeasua.")); return; }
        p.setPlayerProfile(original);
        p.displayName(null);
        p.playerListName(null);
        p.sendMessage(txt("Valeasu poistettu."));
    }
}
