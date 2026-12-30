package fi.vahti;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.*;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.*;

/** Karkeat cheat-tarkistukset. Hälytys vasta useamman osuman jälkeen. */
class Checks implements Listener {
    private final Vahti plugin;
    private final Map<String, Deque<Long>> times = new HashMap<>();
    private final Map<UUID, Long> exempt = new HashMap<>();
    private final Map<UUID, Integer> air = new HashMap<>();
    private final Map<UUID, Integer> water = new HashMap<>();
    private final Map<UUID, Deque<double[]>> moves = new HashMap<>();
    private final Map<String, Long> alerted = new HashMap<>();

    Checks(Vahti plugin) { this.plugin = plugin; }

    private double limit(String key, double def) {
        return plugin.getConfig().getDouble("checks." + key, def);
    }

    private boolean skip(Player p) {
        return plugin.isStaff(p) || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR;
    }

    /** Montako tapahtumaa viimeisen window-ajan sisällä. */
    private int count(Player p, String what, long window) {
        long now = System.currentTimeMillis();
        Deque<Long> q = times.computeIfAbsent(p.getUniqueId() + what, k -> new ArrayDeque<>());
        q.add(now);
        while (now - q.peekFirst() > window) q.removeFirst();
        return q.size();
    }

    private void flag(Player p, String cheat, int needed) {
        if (count(p, "flag" + cheat, 30_000) < needed) return;
        times.remove(p.getUniqueId() + "flag" + cheat);
        String key = p.getUniqueId() + cheat;
        long now = System.currentTimeMillis();
        if (now - alerted.getOrDefault(key, 0L) < 60_000) return;
        alerted.put(key, now);
        if (plugin.getConfig().getBoolean("checks.give-warnings", false))
            plugin.suspicious(p, "mahdollinen " + cheat);
        else
            plugin.report(Vahti.txt("Epäilyttävä: ").append(Vahti.key(plugin.realName(p)))
                    .append(Vahti.txt(" mahdollinen ")).append(Vahti.key(cheat)));
    }

    private void pause(UUID id, long ms) {
        exempt.merge(id, System.currentTimeMillis() + ms, Math::max);
        air.remove(id);
        water.remove(id);
        moves.remove(id);
    }

    @EventHandler public void onTeleport(PlayerTeleportEvent e) { pause(e.getPlayer().getUniqueId(), 2000); }
    @EventHandler public void onVelocity(PlayerVelocityEvent e) { pause(e.getPlayer().getUniqueId(), 3000); }
    @EventHandler public void onJoin(PlayerJoinEvent e) { pause(e.getPlayer().getUniqueId(), 5000); }
    @EventHandler public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p) pause(p.getUniqueId(), 2000);
    }

    // ---------- fly, speed, vedellä kävely ----------
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        if (!e.hasChangedPosition() || skip(p)) return;
        if (p.getAllowFlight() || p.isGliding() || p.isRiptiding() || p.isInsideVehicle()
                || p.hasPotionEffect(PotionEffectType.LEVITATION)
                || p.hasPotionEffect(PotionEffectType.SLOW_FALLING)) {
            pause(id, 3000);
            return;
        }
        long now = System.currentTimeMillis();
        if (now < exempt.getOrDefault(id, 0L)) return;

        Location to = e.getTo();
        double dy = to.getY() - e.getFrom().getY();
        boolean liquid = to.getBlock().isLiquid() || p.isSwimming() || p.isClimbing();

        boolean solidBelow = false;
        boolean waterBelow = false;
        for (double x : new double[]{-0.31, 0.31})
            for (double z : new double[]{-0.31, 0.31})
                for (double y : new double[]{-0.1, -1.1}) {
                    Block b = to.clone().add(x, y, z).getBlock();
                    if (b.isLiquid()) waterBelow = true;
                    else if (!b.isEmpty()) solidBelow = true;
                }

        // fly: pitkään ilmassa putoamatta
        if (!solidBelow && !waterBelow && !liquid && dy > -0.08
                && p.getNearbyEntities(1, 2, 1).isEmpty()) {
            if (air.merge(id, 1, Integer::sum) > 30) {
                air.remove(id);
                flag(p, "fly", 2);
            }
        } else air.remove(id);

        // vedellä kävely
        if (waterBelow && !solidBelow && !liquid && Math.abs(dy) < 0.05) {
            if (water.merge(id, 1, Integer::sum) > 20) {
                water.remove(id);
                flag(p, "jesus (vedellä kävely)", 2);
            }
        } else water.remove(id);

        // speed: vaakasuora matka sekunnissa
        Deque<double[]> q = moves.computeIfAbsent(id, k -> new ArrayDeque<>());
        double d = Math.hypot(to.getX() - e.getFrom().getX(), to.getZ() - e.getFrom().getZ());
        q.add(new double[]{now, d});
        while (now - q.peekFirst()[0] > 1000) q.removeFirst();
        double total = q.stream().mapToDouble(m -> m[1]).sum();
        PotionEffect speed = p.getPotionEffect(PotionEffectType.SPEED);
        double max = limit("max-speed", 12) * (1 + (speed == null ? 0 : 0.2 * (speed.getAmplifier() + 1)));
        if (to.clone().add(0, -1, 0).getBlock().getType().name().contains("ICE")) max *= 2;
        if (total > max) {
            q.clear();
            flag(p, "speed", 3);
        }
    }

    // ---------- killaura, reach, autoclicker ----------
    @EventHandler
    public void onAttack(PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (skip(p)) return;
        Entity target = e.getAttacked();
        if (count(p, "cps", 1000) > limit("max-cps", 16)) flag(p, "autoclicker", 3);

        BoundingBox box = target.getBoundingBox();
        Vector eye = p.getEyeLocation().toVector();
        Vector closest = new Vector(
                Math.clamp(eye.getX(), box.getMinX(), box.getMaxX()),
                Math.clamp(eye.getY(), box.getMinY(), box.getMaxY()),
                Math.clamp(eye.getZ(), box.getMinZ(), box.getMaxZ()));
        double distance = eye.distance(closest);
        // keihäillä on pidempi ulottuvuus
        if (distance > limit("max-reach", 4) && !p.getInventory().getItemInMainHand().getType().name().endsWith("SPEAR"))
            flag(p, "reach", 3);

        Vector look = p.getLocation().getDirection().setY(0);
        Vector to = box.getCenter().subtract(eye).setY(0);
        if (distance > 1.5 && look.lengthSquared() > 0.01 && to.lengthSquared() > 0.01
                && Math.toDegrees(look.angle(to)) > 100)
            flag(p, "killaura", 3);
    }

    // ---------- nuker, fastplace, scaffold ----------
    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (skip(p) || e.getBlock().getType().getHardness() <= 0) return;
        // Haste + hyvä työkalu voi olla todella nopea
        if (p.hasPotionEffect(PotionEffectType.HASTE)) return;
        if (count(p, "break", 1000) > limit("max-breaks-per-second", 20)) flag(p, "nuker / fastbreak", 2);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (skip(p)) return;
        if (count(p, "place", 1000) > limit("max-places-per-second", 15)) flag(p, "fastplace", 2);
        if (p.isSprinting() && e.getBlock().getY() < p.getLocation().getBlockY()
                && count(p, "scaffold", 3000) > 8) flag(p, "scaffold", 2);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        String id = e.getPlayer().getUniqueId().toString();
        times.keySet().removeIf(k -> k.startsWith(id));
        pause(e.getPlayer().getUniqueId(), 0);
        exempt.remove(e.getPlayer().getUniqueId());
    }
}
