package fr.cobblepulse.claims.mine;

import com.google.gson.JsonParser;
import fr.cobblepulse.claims.ClaimsConfig;
import fr.cobblepulse.claims.CobblePulseClaims;
import fr.cobblepulse.claims.Msg;
import fr.cobblepulse.claims.claim.ClaimManager;
import fr.cobblepulse.claims.data.Claim;
import fr.cobblepulse.claims.flag.Flag;
import fr.cobblepulse.claims.flag.Flags;
import fr.cobblepulse.claims.perm.Perms;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Zones de minage (demande du 02/12) : claim admin ou parcelle d'un claim admin (jamais un claim joueur, 04/12) dont un
 * volume (rectangle du claim, entre y_min et y_max)
 * est rempli d'un melange pondere de blocs et regenere chaque jour. Le volume est enferme dans un « sceau » de bedrock :
 * fond en y_min - 1 et murs sur le pourtour du claim, ouvert en haut. Creation et reglages reserves au staff
 * (cobblepulse.admin.mine). Donnees : config/cobblepulse/claims/mines.json (aussi modifiable a la main, puis
 * /claimadmin reload).
 */
public final class Mines {
    public static final class Entry {
        public String block;
        public double weight;

        public Entry() {}

        public Entry(String block, double weight) {
            this.block = block;
            this.weight = weight;
        }
    }

    public static final class Exit {
        public double x, y, z;
        public float yaw;
    }

    public static final class Mine {
        public int y_min = 0;
        public int y_max = 40;
        /** « HH:MM » (fuseau de mines.json) ; vide = default_regen_time. */
        public String regen_time = "";
        /** Regeneration quotidienne automatique. */
        public boolean auto = true;
        /** Point de sortie (joueurs presents pendant la regeneration) ; null = au-dessus du centre de la mine. */
        public Exit exit;
        public List<Entry> composition = new ArrayList<>();
        /** Derniere regeneration (millisecondes epoch). */
        public long last_regen;
        /** Boite remplie a la derniere regeneration (x1, y1, z1, x2, y2, z2) : ce qui en sort retrouve son terrain d'origine. */
        public int[] filled_box;
    }

    public static final class Data {
        public String timezone = "Europe/Paris";
        public String default_regen_time = "05:00";
        /** Blocs poses par tick (toutes mines confondues). */
        public int blocks_per_tick = 4096;
        /** Volume maximal d'une mine (blocs). */
        public long max_volume = 4_000_000L;
        public List<Integer> warnings_seconds = new ArrayList<>(List.of(600, 60, 10));
        /** Annonces a tous les joueurs (false : seulement ceux de la dimension de la mine). */
        public boolean announce_to_all = true;
        /**
         * Suppression du claim de la mine (ou du claim admin qui contient la parcelle) : le volume et le sceau de bedrock
         * redeviennent le terrain d'avant la mine. L'etat d'origine de chaque bloc est retenu dans son chunk.
         */
        public boolean restore_terrain_on_delete = true;
        /** Blocs que les joueurs peuvent poser dans le volume (ils disparaissent a la regeneration). */
        public List<String> allowed_place = new ArrayList<>(List.of("minecraft:torch", "minecraft:soul_torch", "minecraft:redstone_torch",
                "minecraft:ladder", "minecraft:scaffolding", "minecraft:lantern", "minecraft:soul_lantern"));
        /** Melange d'une nouvelle mine. */
        public List<Entry> default_composition = classic();
        public Map<String, List<Entry>> presets = defaultPresets();
        /** Mines par identifiant de claim. */
        public Map<String, Mine> mines = new LinkedHashMap<>();
    }

    private static Data data = new Data();
    /** Identifiants des claims-mines (lecture rapide pour le journal du terrain, a chaque pose de bloc). */
    private static volatile it.unimi.dsi.fastutil.ints.IntOpenHashSet ids = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    private Mines() {}

    // ------------------------------------------------------------------ melanges par defaut

    private static List<Entry> list(Object... kv) {
        List<Entry> l = new ArrayList<>();
        for (int i = 0; i + 1 < kv.length; i += 2) l.add(new Entry((String) kv[i], ((Number) kv[i + 1]).doubleValue()));
        return l;
    }

    static List<Entry> classic() {
        return list("minecraft:stone", 49.5, "minecraft:deepslate", 14, "minecraft:andesite", 6, "minecraft:diorite", 5, "minecraft:granite", 5,
                "minecraft:tuff", 4, "minecraft:gravel", 2, "minecraft:coal_ore", 5, "minecraft:iron_ore", 3.5, "minecraft:copper_ore", 3,
                "minecraft:gold_ore", 1, "minecraft:redstone_ore", 1, "minecraft:lapis_ore", 0.6, "minecraft:diamond_ore", 0.3,
                "minecraft:emerald_ore", 0.1);
    }

    private static Map<String, List<Entry>> defaultPresets() {
        Map<String, List<Entry>> m = new LinkedHashMap<>();
        m.put("Mine classique", classic());
        m.put("Mine riche", list("minecraft:stone", 45, "minecraft:deepslate", 12, "minecraft:andesite", 5, "minecraft:tuff", 4,
                "minecraft:coal_ore", 9, "minecraft:iron_ore", 8, "minecraft:copper_ore", 5, "minecraft:gold_ore", 4, "minecraft:redstone_ore", 3,
                "minecraft:lapis_ore", 2.5, "minecraft:diamond_ore", 1.5, "minecraft:emerald_ore", 1));
        m.put("Mine des abîmes", list("minecraft:deepslate", 60, "minecraft:tuff", 12, "minecraft:cobbled_deepslate", 6,
                "minecraft:deepslate_coal_ore", 4, "minecraft:deepslate_iron_ore", 6, "minecraft:deepslate_copper_ore", 3,
                "minecraft:deepslate_gold_ore", 3, "minecraft:deepslate_redstone_ore", 3, "minecraft:deepslate_lapis_ore", 1.6,
                "minecraft:deepslate_diamond_ore", 1, "minecraft:deepslate_emerald_ore", 0.4));
        m.put("Pierres d'évolution", list("minecraft:stone", 70, "minecraft:deepslate", 15, "cobblemon:fire_stone_ore", 1.5,
                "cobblemon:water_stone_ore", 1.5, "cobblemon:thunder_stone_ore", 1.5, "cobblemon:leaf_stone_ore", 1.5, "cobblemon:moon_stone_ore", 1.5,
                "cobblemon:sun_stone_ore", 1.5, "cobblemon:shiny_stone_ore", 1, "cobblemon:dusk_stone_ore", 1, "cobblemon:dawn_stone_ore", 1,
                "cobblemon:ice_stone_ore", 1.5));
        return m;
    }

    // ------------------------------------------------------------------ fichier

    private static Path file() {
        return ClaimsConfig.dir().resolve("mines.json");
    }

    public static void load() {
        Data d = null;
        try {
            if (Files.exists(file())) d = ClaimsConfig.GSON.fromJson(JsonParser.parseString(Files.readString(file(), StandardCharsets.UTF_8)), Data.class);
        } catch (Exception e) {
            CobblePulseClaims.LOG.error("[CobblePulse-Claims] mines.json illisible, valeurs par défaut utilisées : {}", e.toString());
        }
        if (d == null) d = new Data();
        if (d.timezone == null || d.timezone.isBlank()) d.timezone = "Europe/Paris";
        if (parseTime(d.default_regen_time) == null) d.default_regen_time = "05:00";
        d.blocks_per_tick = Math.max(64, d.blocks_per_tick);
        if (d.max_volume <= 0) d.max_volume = 4_000_000L;
        if (d.warnings_seconds == null) d.warnings_seconds = new ArrayList<>();
        if (d.allowed_place == null) d.allowed_place = new ArrayList<>();
        if (d.default_composition == null || d.default_composition.isEmpty()) d.default_composition = classic();
        if (d.presets == null) d.presets = new LinkedHashMap<>();
        if (d.mines == null) d.mines = new LinkedHashMap<>();
        for (Mine m : d.mines.values()) {
            if (m.composition == null) m.composition = new ArrayList<>();
            if (m.regen_time == null) m.regen_time = "";
        }
        data = d;
        refreshIds();
        for (String k : d.mines.keySet()) {
            try {
                Claim c = ClaimManager.get(Integer.parseInt(k));
                if (c != null && !ClaimManager.top(c).isAdmin())
                    CobblePulseClaims.LOG.warn("[CobblePulse-Claims] Mine {} dans un claim joueur : une mine est toujours un claim admin, elle ne se régénère plus (à supprimer par le staff)", k);
            } catch (NumberFormatException ignored) {
            }
        }
        // melanges : blocs inconnus signales au chargement
        for (Map.Entry<String, Mine> e : d.mines.entrySet()) warnUnknown("mine " + e.getKey(), e.getValue().composition);
        warnUnknown("default_composition", d.default_composition);
        save();
    }

    private static void warnUnknown(String where, List<Entry> l) {
        for (Entry e : l) {
            if (block(e.block) == null) CobblePulseClaims.LOG.warn("[CobblePulse-Claims] mines.json ({}) : bloc inconnu « {} », ignoré", where, e.block);
        }
    }

    public static void save() {
        ClaimsConfig.writeAtomic(file(), ClaimsConfig.GSON.toJson(data));
    }

    public static Data settings() {
        return data;
    }

    // ------------------------------------------------------------------ acces

    public static Mine get(int claimId) {
        return data.mines.get(String.valueOf(claimId));
    }

    public static Mine of(Claim c) {
        return c == null ? null : get(c.id);
    }

    public static Map<String, Mine> all() {
        return data.mines;
    }

    public static void put(int claimId, Mine m) {
        data.mines.put(String.valueOf(claimId), m);
        refreshIds();
        save();
    }

    public static boolean remove(int claimId) {
        MineRegen.cancel(claimId);
        boolean had = data.mines.remove(String.valueOf(claimId)) != null;
        refreshIds();
        if (had) save();
        return had;
    }

    private static void refreshIds() {
        it.unimi.dsi.fastutil.ints.IntOpenHashSet s = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
        for (String k : data.mines.keySet()) {
            try {
                s.add(Integer.parseInt(k));
            } catch (NumberFormatException ignored) {
            }
        }
        ids = s;
    }

    /** Lecture rapide (journal du terrain). */
    public static boolean isMine(int claimId) {
        return ids.contains(claimId);
    }

    public static boolean any() {
        return !ids.isEmpty();
    }

    /** Boite de la mine : volume + sceau (x1, y1, z1, x2, y2, z2). */
    public static int[] box(Claim c, Mine m) {
        return new int[]{c.minX, m.y_min - 1, c.minZ, c.maxX, m.y_max, c.maxZ};
    }

    /**
     * Claim supprime : si c'etait une mine, son volume et son sceau redeviennent le terrain d'avant (restauration
     * progressive), puis la mine est oubliee. Appele pour chaque claim supprime (parcelles comprises).
     */
    public static void onClaimRemoved(Claim c) {
        Mine m = get(c.id);
        if (m != null && data.restore_terrain_on_delete) fr.cobblepulse.claims.restore.TerrainRestore.scheduleMine(c, m);
        remove(c.id);
    }

    /** Le claim est une mine, ou un claim principal qui en contient une (parcelle). */
    public static boolean touches(Claim c) {
        if (c == null) return false;
        if (get(c.id) != null) return true;
        for (Claim s : c.children) if (get(s.id) != null) return true;
        return false;
    }

    public static Block block(String id) {
        ResourceLocation rl = id == null ? null : ResourceLocation.tryParse(id.trim().toLowerCase(Locale.ROOT));
        if (rl == null) return null;
        return BuiltInRegistries.BLOCK.getOptional(rl).filter(b -> b != Blocks.AIR || rl.getPath().equals("air")).orElse(null);
    }

    /** Melange valide : blocs connus, poids > 0, doublons fusionnes (ordre conserve). */
    public static List<Entry> sanitize(List<Entry> in) {
        Map<String, Double> m = new LinkedHashMap<>();
        if (in != null) {
            for (Entry e : in) {
                if (e == null || !(e.weight > 0) || Double.isInfinite(e.weight)) continue;
                Block b = block(e.block);
                if (b == null) continue;
                String id = BuiltInRegistries.BLOCK.getKey(b).toString();
                m.merge(id, e.weight, Double::sum);
            }
        }
        List<Entry> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : m.entrySet()) out.add(new Entry(e.getKey(), e.getValue()));
        return out;
    }

    public static LocalTime parseTime(String s) {
        if (s == null) return null;
        try {
            String[] p = s.trim().split("[:hH]");
            int h = Integer.parseInt(p[0].trim());
            int min = p.length > 1 && !p[1].isBlank() ? Integer.parseInt(p[1].trim()) : 0;
            if (h < 0 || h > 23 || min < 0 || min > 59) return null;
            return LocalTime.of(h, min);
        } catch (Exception e) {
            return null;
        }
    }

    public static LocalTime regenTime(Mine m) {
        LocalTime t = parseTime(m.regen_time);
        if (t != null) return t;
        t = parseTime(data.default_regen_time);
        return t == null ? LocalTime.of(5, 0) : t;
    }

    // ------------------------------------------------------------------ volume

    /** Volume minable : interieur du claim (pourtour = murs de bedrock), de y_min a y_max. */
    public static boolean inVolume(Claim c, Mine m, BlockPos pos) {
        return pos.getX() > c.minX && pos.getX() < c.maxX && pos.getZ() > c.minZ && pos.getZ() < c.maxZ && pos.getY() >= m.y_min && pos.getY() <= m.y_max;
    }

    /** Volume + sceau de bedrock (fond et murs). */
    public static boolean inBox(Claim c, Mine m, double x, double y, double z) {
        return x >= c.minX && x < c.maxX + 1 && z >= c.minZ && z < c.maxZ + 1 && y >= m.y_min - 1 && y < m.y_max + 1;
    }

    public static long volume(Claim c, Mine m) {
        return (long) (c.maxX - c.minX + 1) * (c.maxZ - c.minZ + 1) * (m.y_max - m.y_min + 2);
    }

    /** Raison du refus, ou null si la zone peut etre (ou rester) une mine avec ces hauteurs. */
    public static String validate(Claim c, int yMin, int yMax, Level level) {
        if (c == null) return "Aucun territoire ici.";
        Claim top = ClaimManager.top(c);
        if (top == null || !top.isAdmin() || !c.isAdmin())
            return "Une zone de minage est toujours un claim admin (ou une parcelle d'un claim admin), jamais un claim joueur.";
        if (!c.isSub() && !c.children.isEmpty()) return "Supprimez d'abord les parcelles de ce claim.";
        if (c.maxX - c.minX < 2 || c.maxZ - c.minZ < 2) return "Il faut au moins 3 × 3 blocs (murs de bedrock compris).";
        if (yMax < yMin) return "La hauteur haute doit être au-dessus de la basse.";
        if (level != null) {
            if (yMin - 1 < level.getMinBuildHeight()) return "Trop bas : le fond de bedrock serait sous le monde (min " + (level.getMinBuildHeight() + 1) + ").";
            if (yMax >= level.getMaxBuildHeight()) return "Trop haut (max " + (level.getMaxBuildHeight() - 1) + ").";
        }
        Mine probe = new Mine();
        probe.y_min = yMin;
        probe.y_max = yMax;
        if (volume(c, probe) > data.max_volume) return "Volume trop grand (" + volume(c, probe) + " blocs, max " + data.max_volume + " dans mines.json).";
        return null;
    }

    // ------------------------------------------------------------------ protections

    private static Claim mineClaimAt(Level level, BlockPos pos) {
        Claim c = ClaimManager.at(level, pos);
        return c != null && get(c.id) != null ? c : null;
    }

    /**
     * Casse et pose dans une mine (prioritaires sur les permissions du claim, proprietaire compris) : casser seulement
     * dans le volume (jamais le sceau ni plus bas), rien poser hors de la liste allowed_place. null = pas une mine.
     */
    public static Boolean decide(ServerPlayer p, Level level, BlockPos pos, Flag f) {
        if (f != Flags.BLOCK_BREAK && f != Flags.BLOCK_PLACE) return null;
        Claim c = mineClaimAt(level, pos);
        if (c == null || Perms.bypass(p)) return null;
        Mine m = get(c.id);
        if (f == Flags.BLOCK_BREAK) {
            if (inVolume(c, m, pos) && !MineRegen.running(c.id)) return true;
            Msg.deny(p, "mine_break", MineRegen.running(c.id) ? "La mine se régénère, patientez." : "Hors du volume de la mine : le sceau de bedrock ne se casse pas.");
            return false;
        }
        Msg.deny(p, "mine_place", "Dans la mine, seuls les torches, lanternes, échelles et échafaudages se posent.");
        return false;
    }

    /** Pose d'un bloc connu dans une mine : autorisee dans le volume pour la liste allowed_place. null = pas une mine. */
    public static Boolean placeDecision(ServerPlayer p, Level level, BlockPos pos, Block block) {
        Claim c = mineClaimAt(level, pos);
        if (c == null || Perms.bypass(p)) return null;
        Mine m = get(c.id);
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        if (inVolume(c, m, pos) && data.allowed_place.contains(id) && !MineRegen.running(c.id)) return true;
        Msg.deny(p, "mine_place", "Dans la mine, seuls les torches, lanternes, échelles et échafaudages se posent.");
        return false;
    }
}
