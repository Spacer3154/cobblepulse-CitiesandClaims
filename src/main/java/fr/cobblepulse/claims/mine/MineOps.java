package fr.cobblepulse.claims.mine;

import fr.cobblepulse.claims.CobblePulseClaims;
import fr.cobblepulse.claims.claim.ClaimManager;
import fr.cobblepulse.claims.data.Claim;
import fr.cobblepulse.claims.perm.Perms;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/** Operations staff sur les mines (commandes et ecrans), toutes sous cobblepulse.admin.mine. */
public final class MineOps {
    public record Res(boolean ok, String message) {
        static Res ok(String m) {
            return new Res(true, m);
        }

        static Res no(String m) {
            return new Res(false, m);
        }
    }

    private MineOps() {}

    private static Res guard(ServerPlayer p, Claim c, boolean mustBeMine) {
        if (p != null && !Perms.has(p, Perms.ADMIN_MINE)) return Res.no("Réservé au staff : cobblepulse.admin.mine requis.");
        if (c == null) return Res.no("Aucun territoire ici.");
        if (mustBeMine && Mines.of(c) == null) return Res.no("« " + c.displayName() + " » n'est pas une zone de minage.");
        return null;
    }

    private static ServerLevel level(Claim c) {
        var s = CobblePulseClaims.server();
        return s == null ? null : MineRegen.levelOf(s, c);
    }

    /** Hauteurs proposees : 40 blocs sous les pieds du joueur (ou sous y = 64), bornees au monde. */
    public static int[] suggestHeights(ServerPlayer p, Claim c) {
        ServerLevel l = level(c);
        int top = (p != null && ClaimManager.dim(p.level()).equals(c.dimension) ? p.getBlockY() : 64) - 1;
        int min = l == null ? -63 : l.getMinBuildHeight() + 1;
        int bottom = Math.max(min, top - 39);
        return new int[]{bottom, Math.max(bottom, top)};
    }

    public static Res create(ServerPlayer p, Claim c, Integer yMin, Integer yMax) {
        Res g = guard(p, c, false);
        if (g != null) return g;
        if (Mines.of(c) != null) return Res.no("C'est déjà une zone de minage.");
        int[] s = suggestHeights(p, c);
        int lo = yMin == null ? s[0] : yMin, hi = yMax == null ? s[1] : yMax;
        String err = Mines.validate(c, lo, hi, level(c));
        if (err != null) return Res.no(err);
        Mines.Mine m = new Mines.Mine();
        m.y_min = lo;
        m.y_max = hi;
        m.composition = copy(Mines.settings().default_composition);
        Mines.put(c.id, m);
        String r = CobblePulseClaims.server() == null ? "serveur absent" : MineRegen.start(CobblePulseClaims.server(), c, false);
        CobblePulseClaims.LOG.info("[CobblePulse-Claims] Mine créée sur le claim {} par {} (y {} à {})", c.id, p == null ? "console" : p.getGameProfile().getName(), lo, hi);
        return Res.ok("Zone de minage « " + c.displayName() + " » créée (y " + lo + " à " + hi + ")" + (r == null ? " : remplissage en cours." : " ; remplissage impossible : " + r));
    }

    public static Res update(ServerPlayer p, Claim c, int yMin, int yMax, String time, boolean auto) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        Mines.Mine m = Mines.of(c);
        if (MineRegen.running(c.id)) return Res.no("Régénération en cours : réessayez à la fin.");
        String err = Mines.validate(c, yMin, yMax, level(c));
        if (err != null) return Res.no(err);
        String t = time == null ? "" : time.trim();
        if (!t.isEmpty() && Mines.parseTime(t) == null) return Res.no("Heure invalide (format HH:MM, ex : 05:00).");
        boolean heights = m.y_min != yMin || m.y_max != yMax;
        m.y_min = yMin;
        m.y_max = yMax;
        m.regen_time = t.isEmpty() ? "" : String.format("%02d:%02d", Mines.parseTime(t).getHour(), Mines.parseTime(t).getMinute());
        m.auto = auto;
        Mines.save();
        return Res.ok("Mine enregistrée : y " + yMin + " à " + yMax + ", " + (auto ? "régénération chaque jour à " + Mines.regenTime(m) : "régénération manuelle")
                + (heights ? ". Nouvelle profondeur appliquée à la prochaine régénération." : "."));
    }

    public static Res setComposition(ServerPlayer p, Claim c, List<Mines.Entry> entries) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        List<Mines.Entry> clean = Mines.sanitize(entries);
        if (clean.isEmpty()) return Res.no("Le mélange doit contenir au moins un bloc avec un taux supérieur à 0.");
        int dropped = (entries == null ? 0 : entries.size()) - clean.size();
        Mines.of(c).composition = clean;
        Mines.save();
        return Res.ok("Mélange enregistré : " + clean.size() + " bloc(s)" + (dropped > 0 ? " (" + dropped + " entrée(s) invalide(s) ou fusionnée(s))" : "")
                + ". Appliqué à la prochaine régénération.");
    }

    public static Res setExit(ServerPlayer p, Claim c, boolean clear) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        Mines.Mine m = Mines.of(c);
        if (clear) {
            m.exit = null;
            Mines.save();
            return Res.ok("Sortie : au-dessus du centre de la mine.");
        }
        if (!ClaimManager.dim(p.level()).equals(c.dimension)) return Res.no("Placez-vous dans le monde de la mine.");
        if (Mines.inBox(c, m, p.getX(), p.getY(), p.getZ())) return Res.no("La sortie doit être hors du volume de la mine.");
        Mines.Exit e = new Mines.Exit();
        e.x = p.getX();
        e.y = p.getY();
        e.z = p.getZ();
        e.yaw = p.getYRot();
        m.exit = e;
        Mines.save();
        return Res.ok("Sortie de la mine placée ici (" + p.getBlockX() + ", " + p.getBlockY() + ", " + p.getBlockZ() + ").");
    }

    public static Res regen(ServerPlayer p, Claim c) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        String err = MineRegen.start(CobblePulseClaims.server(), c, true);
        return err == null ? Res.ok("Régénération de « " + c.displayName() + " » lancée.") : Res.no(err);
    }

    public static Res remove(ServerPlayer p, Claim c) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        Mines.remove(c.id);
        // les blocs restent : le terrain d'origine n'est plus a restaurer
        c.journalChunks.clear();
        fr.cobblepulse.claims.storage.Store.saveClaim(c);
        return Res.ok("« " + c.displayName() + " » n'est plus une zone de minage (les blocs restent en place, le territoire aussi).");
    }

    public static Res applyPreset(ServerPlayer p, Claim c, String name) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        List<Mines.Entry> l = name == null ? null : Mines.settings().presets.get(name);
        if (l == null) return Res.no("Préréglage inconnu.");
        return setComposition(p, c, copy(l));
    }

    public static Res savePreset(ServerPlayer p, Claim c, String name) {
        Res g = guard(p, c, true);
        if (g != null) return g;
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 32) return Res.no("Nom du préréglage : 1 à 32 caractères.");
        Mines.settings().presets.put(n, copy(Mines.of(c).composition));
        Mines.save();
        return Res.ok("Préréglage « " + n + " » enregistré.");
    }

    public static Res deletePreset(ServerPlayer p, String name) {
        if (p != null && !Perms.has(p, Perms.ADMIN_MINE)) return Res.no("Réservé au staff : cobblepulse.admin.mine requis.");
        if (name == null || Mines.settings().presets.remove(name) == null) return Res.no("Préréglage inconnu.");
        Mines.save();
        return Res.ok("Préréglage « " + name + " » supprimé.");
    }

    static List<Mines.Entry> copy(List<Mines.Entry> l) {
        List<Mines.Entry> out = new ArrayList<>();
        if (l != null) for (Mines.Entry e : l) out.add(new Mines.Entry(e.block, e.weight));
        return out;
    }
}
