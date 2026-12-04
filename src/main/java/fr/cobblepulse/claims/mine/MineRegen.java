package fr.cobblepulse.claims.mine;

import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import fr.cobblepulse.claims.CobblePulseClaims;
import fr.cobblepulse.claims.Msg;
import fr.cobblepulse.claims.claim.ClaimManager;
import fr.cobblepulse.claims.data.Claim;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Regeneration des mines : remplissage progressif (blocks_per_tick, colonne de chunk par colonne), sceau de bedrock,
 * evacuation des joueurs, nettoyage des objets au sol ; planification quotidienne avec avertissements.
 */
public final class MineRegen {
    /** Tirage pondere du melange. */
    static final class Picker {
        final BlockState[] states;
        final double[] cumulative;
        final SplittableRandom rnd;

        Picker(List<Mines.Entry> entries, long seed) {
            List<Mines.Entry> l = Mines.sanitize(entries);
            if (l.isEmpty()) l = List.of(new Mines.Entry("minecraft:stone", 1));
            states = new BlockState[l.size()];
            cumulative = new double[l.size()];
            double sum = 0;
            for (int i = 0; i < l.size(); i++) {
                Block b = Mines.block(l.get(i).block);
                states[i] = (b == null ? Blocks.STONE : b).defaultBlockState();
                sum += l.get(i).weight;
                cumulative[i] = sum;
            }
            rnd = new SplittableRandom(seed);
        }

        BlockState next() {
            double r = rnd.nextDouble() * cumulative[cumulative.length - 1];
            int lo = 0, hi = cumulative.length - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (cumulative[mid] > r) hi = mid;
                else lo = mid + 1;
            }
            return states[lo];
        }
    }

    static final class Job {
        final int claimId;
        final ServerLevel level;
        final int minX, maxX, minZ, maxZ, yMin, yMax;
        final Picker picker;
        final List<int[]> columns = new ArrayList<>();
        int col, y, x, z;
        long placed;
        final long total;
        final long started = System.currentTimeMillis();

        Job(int claimId, ServerLevel level, Claim c, Mines.Mine m, long seed) {
            this.claimId = claimId;
            this.level = level;
            minX = c.minX;
            maxX = c.maxX;
            minZ = c.minZ;
            maxZ = c.maxZ;
            yMin = m.y_min;
            yMax = m.y_max;
            picker = new Picker(m.composition, seed);
            for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
                for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                    columns.add(new int[]{Math.max(minX, cx << 4), Math.min(maxX, (cx << 4) + 15), Math.max(minZ, cz << 4), Math.min(maxZ, (cz << 4) + 15)});
                }
            }
            total = (long) (maxX - minX + 1) * (maxZ - minZ + 1) * (yMax - yMin + 2);
            resetColumn();
        }

        private void resetColumn() {
            if (col >= columns.size()) return;
            int[] b = columns.get(col);
            y = yMin - 1;
            x = b[0];
            z = b[2];
        }

        boolean done() {
            return col >= columns.size();
        }

        BlockState stateAt(int px, int py, int pz) {
            if (py == yMin - 1 || px == minX || px == maxX || pz == minZ || pz == maxZ) return Blocks.BEDROCK.defaultBlockState();
            return picker.next();
        }

        /** Pose jusqu'a « budget » blocs ; renvoie le nombre pose. */
        int step(int budget) {
            int n = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (n < budget && !done()) {
                int[] b = columns.get(col);
                level.setBlock(pos.set(x, y, z), stateAt(x, y, z), 18);
                n++;
                placed++;
                if (++z > b[3]) {
                    z = b[2];
                    if (++x > b[1]) {
                        x = b[0];
                        if (++y > yMax) {
                            col++;
                            resetColumn();
                        }
                    }
                }
            }
            return n;
        }
    }

    private static final Map<Integer, Job> JOBS = new LinkedHashMap<>();
    private static final Set<String> WARNED = new HashSet<>();
    private static long seconds;

    private MineRegen() {}

    /** Tests : la planification n'attend pas la minute de demarrage. */
    public static void testSkipStartupGrace() {
        seconds = Math.max(seconds, 61);
    }

    public static boolean running(int claimId) {
        return JOBS.containsKey(claimId);
    }

    public static double progress(int claimId) {
        Job j = JOBS.get(claimId);
        return j == null ? 1 : Math.min(1, j.placed / (double) Math.max(1, j.total));
    }

    public static void cancel(int claimId) {
        JOBS.remove(claimId);
    }

    public static ServerLevel levelOf(MinecraftServer server, Claim c) {
        ResourceLocation rl = ResourceLocation.tryParse(c.dimension);
        return rl == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, rl));
    }

    /** Lance la regeneration ; message d'erreur ou null. */
    public static String start(MinecraftServer server, Claim c, boolean announce) {
        Mines.Mine m = Mines.of(c);
        if (m == null) return "Ce territoire n'est pas une zone de minage.";
        if (running(c.id)) return "Régénération déjà en cours.";
        ServerLevel level = levelOf(server, c);
        if (level == null) return "Monde « " + c.dimension + " » introuvable (non chargé).";
        String err = Mines.validate(c, m.y_min, m.y_max, level);
        if (err != null) return err;
        evacuate(level, c, m);
        clearEntities(level, c, m);
        int[] box = Mines.box(c, m);
        if (m.filled_box != null && !java.util.Arrays.equals(m.filled_box, box)) fr.cobblepulse.claims.restore.TerrainRestore.scheduleTrim(c, m);
        m.filled_box = box;
        Job j = new Job(c.id, level, c, m, System.nanoTime() ^ c.id);
        JOBS.put(c.id, j);
        m.last_regen = System.currentTimeMillis();
        Mines.save();
        if (announce) announce(server, c, "⛏ Régénération de la mine « " + c.displayName() + " » en cours…", ChatFormatting.GOLD);
        CobblePulseClaims.LOG.info("[CobblePulse-Claims] Mine {} : régénération de {} blocs", c.id, j.total);
        return null;
    }

    /** Joueurs dans la mine ou juste au-dessus : vers la sortie. */
    static void evacuate(ServerLevel level, Claim c, Mines.Mine m) {
        for (ServerPlayer p : new ArrayList<>(level.players())) {
            if (!Mines.inBox(c, m, p.getX(), p.getY() - 2, p.getZ()) && !Mines.inBox(c, m, p.getX(), p.getY(), p.getZ())) continue;
            double[] e = exit(c, m);
            p.teleportTo(level, e[0], e[1], e[2], m.exit == null ? p.getYRot() : m.exit.yaw, p.getXRot());
            Msg.info(p, "Régénération de la mine : vous avez été déplacé à la sortie.");
        }
    }

    public static double[] exit(Claim c, Mines.Mine m) {
        if (m.exit != null) return new double[]{m.exit.x, m.exit.y, m.exit.z};
        return new double[]{(c.minX + c.maxX) / 2 + 0.5, m.y_max + 1, (c.minZ + c.maxZ) / 2 + 0.5};
    }

    /** Objets au sol, orbes, blocs qui tombent et Pokemon sauvages dans le volume ; les Pokemon des joueurs vont a la sortie. */
    public static void clearEntities(ServerLevel level, Claim c, Mines.Mine m) {
        AABB box = new AABB(c.minX, m.y_min - 1, c.minZ, c.maxX + 1, m.y_max + 1, c.maxZ + 1);
        double[] e = exit(c, m);
        for (Entity en : level.getEntitiesOfClass(Entity.class, box, en -> !(en instanceof ServerPlayer))) {
            if (en instanceof ItemEntity || en instanceof ExperienceOrb || en instanceof FallingBlockEntity) en.discard();
            else if (en instanceof PokemonEntity pe) {
                if (pe.getPokemon().getOwnerUUID() == null) pe.discard();
                else pe.teleportTo(e[0], e[1], e[2]);
            }
        }
    }

    static void announce(MinecraftServer server, Claim c, String text, ChatFormatting color) {
        Component msg = Msg.prefix().append(Component.literal(text).withStyle(color));
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (Mines.settings().announce_to_all || ClaimManager.dim(p.level()).equals(c.dimension)) p.sendSystemMessage(msg);
        }
    }

    private static String fmt(long s) {
        if (s >= 3600) return (s / 3600) + " h";
        if (s >= 60) return (s / 60) + " min";
        return s + " s";
    }

    /** Chaque tick : pose des blocs (budget partage). */
    public static void tick(MinecraftServer server) {
        if (JOBS.isEmpty()) return;
        int budget = Mines.settings().blocks_per_tick;
        Iterator<Map.Entry<Integer, Job>> it = JOBS.entrySet().iterator();
        while (it.hasNext() && budget > 0) {
            Job j = it.next().getValue();
            Claim c = ClaimManager.get(j.claimId);
            if (c == null || Mines.get(j.claimId) == null) {
                it.remove();
                continue;
            }
            try {
                budget -= j.step(budget);
            } catch (Exception e) {
                CobblePulseClaims.LOG.error("[CobblePulse-Claims] Mine {} : régénération interrompue", j.claimId, e);
                it.remove();
                continue;
            }
            if (j.done()) {
                it.remove();
                CobblePulseClaims.LOG.info("[CobblePulse-Claims] Mine {} régénérée : {} blocs en {} s", j.claimId, j.placed, (System.currentTimeMillis() - j.started) / 1000);
                announce(server, c, "⛏ La mine « " + c.displayName() + " » est régénérée !", ChatFormatting.GREEN);
            }
        }
    }

    /** Chaque seconde : evacuation pendant les travaux, avertissements et regenerations planifiees. */
    public static void second(MinecraftServer server) {
        seconds++;
        for (Job j : JOBS.values()) {
            Claim c = ClaimManager.get(j.claimId);
            Mines.Mine m = Mines.get(j.claimId);
            if (c != null && m != null) evacuate(j.level, c, m);
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(Mines.settings().timezone);
        } catch (Exception e) {
            zone = ZoneId.systemDefault();
        }
        ZonedDateTime now = ZonedDateTime.now(zone);
        for (Map.Entry<String, Mines.Mine> e : new ArrayList<>(Mines.all().entrySet())) {
            Mines.Mine m = e.getValue();
            if (!m.auto) continue;
            int id;
            try {
                id = Integer.parseInt(e.getKey());
            } catch (NumberFormatException ex) {
                continue;
            }
            Claim c = ClaimManager.get(id);
            if (c == null) continue;
            ZonedDateTime today = now.truncatedTo(ChronoUnit.DAYS).with(Mines.regenTime(m));
            ZonedDateTime last = today.isAfter(now) ? today.minusDays(1) : today;
            ZonedDateTime next = last.plusDays(1);
            // rattrapage (serveur eteint a l'heure prevue) apres une minute de fonctionnement
            if (m.last_regen < last.toInstant().toEpochMilli() && !running(id) && seconds > 60) {
                String err = start(server, c, true);
                if (err != null) {
                    CobblePulseClaims.LOG.warn("[CobblePulse-Claims] Mine {} : régénération planifiée impossible : {}", id, err);
                    m.last_regen = System.currentTimeMillis();
                    Mines.save();
                }
                continue;
            }
            long left = Duration.between(now, next).getSeconds();
            for (int w : Mines.settings().warnings_seconds) {
                if (w <= 0 || left > w || left <= w - 3) continue;
                String key = id + ":" + next.toEpochSecond() + ":" + w;
                if (WARNED.add(key)) announce(server, c, "⛏ La mine « " + c.displayName() + " » se régénère dans " + fmt(w) + ".", ChatFormatting.YELLOW);
            }
        }
        if (WARNED.size() > 500) WARNED.clear();
    }
}
