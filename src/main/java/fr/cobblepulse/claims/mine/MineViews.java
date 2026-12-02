package fr.cobblepulse.claims.mine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import fr.cobblepulse.claims.CobblePulseClaims;
import fr.cobblepulse.claims.data.Claim;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/** Donnees de l'ecran de mine (« mine »). */
public final class MineViews {
    private MineViews() {}

    public static JsonArray entries(List<Mines.Entry> l) {
        JsonArray a = new JsonArray();
        double sum = 0;
        for (Mines.Entry e : l) sum += Math.max(0, e.weight);
        for (Mines.Entry e : l) {
            JsonObject o = new JsonObject();
            o.addProperty("block", e.block);
            o.addProperty("weight", e.weight);
            o.addProperty("percent", sum > 0 ? e.weight * 100 / sum : 0);
            o.addProperty("known", Mines.block(e.block) != null);
            a.add(o);
        }
        return a;
    }

    public static JsonObject mine(ServerPlayer p, Claim c) {
        JsonObject o = new JsonObject();
        JsonObject cl = new JsonObject();
        cl.addProperty("id", c.id);
        cl.addProperty("name", c.displayName());
        cl.addProperty("dim", c.dimension);
        cl.addProperty("minX", c.minX);
        cl.addProperty("maxX", c.maxX);
        cl.addProperty("minZ", c.minZ);
        cl.addProperty("maxZ", c.maxZ);
        cl.addProperty("sub", c.isSub());
        o.add("claim", cl);
        ServerLevel level = CobblePulseClaims.server() == null ? null : MineRegen.levelOf(CobblePulseClaims.server(), c);
        o.addProperty("minBuild", level == null ? -64 : level.getMinBuildHeight());
        o.addProperty("maxBuild", level == null ? 320 : level.getMaxBuildHeight());
        Mines.Mine m = Mines.of(c);
        o.addProperty("isMine", m != null);
        Mines.Data d = Mines.settings();
        if (m == null) {
            int[] s = MineOps.suggestHeights(p, c);
            o.addProperty("suggestMin", s[0]);
            o.addProperty("suggestMax", s[1]);
            String err = Mines.validate(c, s[0], s[1], level);
            o.addProperty("blocker", err == null ? "" : err);
        } else {
            JsonObject mo = new JsonObject();
            mo.addProperty("yMin", m.y_min);
            mo.addProperty("yMax", m.y_max);
            mo.addProperty("time", m.regen_time == null ? "" : m.regen_time);
            mo.addProperty("effectiveTime", Mines.regenTime(m).toString());
            mo.addProperty("auto", m.auto);
            mo.addProperty("exit", m.exit == null ? "Au-dessus du centre" : String.format("%d, %d, %d", (int) Math.floor(m.exit.x), (int) Math.floor(m.exit.y), (int) Math.floor(m.exit.z)));
            mo.addProperty("volume", Mines.volume(c, m));
            mo.addProperty("lastRegen", m.last_regen);
            mo.addProperty("running", MineRegen.running(c.id));
            mo.addProperty("progress", MineRegen.progress(c.id));
            long next = -1;
            if (m.auto) {
                try {
                    ZonedDateTime now = ZonedDateTime.now(ZoneId.of(d.timezone));
                    ZonedDateTime t = now.truncatedTo(ChronoUnit.DAYS).with(Mines.regenTime(m));
                    if (!t.isAfter(now)) t = t.plusDays(1);
                    next = t.toInstant().toEpochMilli() - System.currentTimeMillis();
                } catch (Exception ignored) {
                }
            }
            mo.addProperty("nextIn", next);
            mo.add("composition", entries(m.composition));
            o.add("mine", mo);
        }
        JsonArray presets = new JsonArray();
        for (Map.Entry<String, List<Mines.Entry>> e : d.presets.entrySet()) {
            JsonObject po = new JsonObject();
            po.addProperty("name", e.getKey());
            po.addProperty("size", e.getValue().size());
            presets.add(po);
        }
        o.add("presets", presets);
        JsonArray allowed = new JsonArray();
        for (String s : d.allowed_place) allowed.add(s);
        o.add("allowedPlace", allowed);
        o.addProperty("timezone", d.timezone);
        o.addProperty("defaultTime", d.default_regen_time);
        return o;
    }
}
