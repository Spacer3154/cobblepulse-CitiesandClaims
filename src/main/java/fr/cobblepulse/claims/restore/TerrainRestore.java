package fr.cobblepulse.claims.restore;

import com.google.gson.reflect.TypeToken;
import fr.cobblepulse.claims.ClaimsConfig;
import fr.cobblepulse.claims.CobblePulseClaims;
import fr.cobblepulse.claims.claim.ClaimManager;
import fr.cobblepulse.claims.data.Claim;
import fr.cobblepulse.claims.mine.MineRegen;
import fr.cobblepulse.claims.mine.Mines;
import fr.cobblepulse.claims.storage.Store;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Restauration du terrain d'une zone de minage : chaque bloc journalise de sa boite (volume + sceau) reprend son etat
 * d'avant la mine. Deux cas : suppression du claim (tout est restaure) et regeneration apres changement de profondeur
 * ou de taille (seul ce qui sort de la nouvelle boite est restaure). Progressif (budget de blocs par tick, celui des
 * mines) ; les travaux en attente survivent a un redemarrage (restore_pending.json).
 */
public final class TerrainRestore {
    /** Pas de mises a jour de voisins ni de formes : le terrain d'origine etait deja coherent ; pas de butin au sol. */
    static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    public static final class Job {
        public int claim;
        public String dim;
        public String name;
        /** Rectangle du claim au moment de la demande. */
        public int minX, minZ, maxX, maxZ;
        /** Boite de la mine (x1, y1, z1, x2, y2, z2) : les joueurs qui s'y trouvent sont sortis avant la restauration. */
        public int[] box;
        /** Point de sortie. */
        public double[] exit;
        /** Regeneration : boite qui reste a la mine (non restauree), sinon null (claim supprime). */
        public int[] keep;
        public List<Long> chunks = new ArrayList<>();
        public int restored;

        boolean kept(BlockPos p) {
            return keep != null && p.getX() >= keep[0] && p.getX() <= keep[3] && p.getY() >= keep[1] && p.getY() <= keep[4]
                    && p.getZ() >= keep[2] && p.getZ() <= keep[5];
        }
    }

    private static final List<Job> JOBS = new ArrayList<>();
    private static MinecraftServer server;

    private TerrainRestore() {}

    // ------------------------------------------------------------------ persistance

    private static Path file() {
        return Store.root().resolve("restore_pending.json");
    }

    public static void load(MinecraftServer s) {
        server = s;
        JOBS.clear();
        Path f = file();
        if (!Files.exists(f)) return;
        try {
            List<Job> l = ClaimsConfig.GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), new TypeToken<List<Job>>() {}.getType());
            if (l != null) for (Job j : l) if (j != null && j.dim != null && j.chunks != null) JOBS.add(j);
            if (!JOBS.isEmpty()) CobblePulseClaims.LOG.info("[CobblePulse-Claims] {} restauration(s) de terrain reprise(s)", JOBS.size());
        } catch (Exception e) {
            CobblePulseClaims.LOG.error("[CobblePulse-Claims] restore_pending.json illisible : {}", e.toString());
        }
    }

    private static void save() {
        try {
            if (JOBS.isEmpty()) Files.deleteIfExists(file());
            else ClaimsConfig.writeAtomic(file(), ClaimsConfig.GSON.toJson(JOBS));
        } catch (Exception e) {
            CobblePulseClaims.LOG.warn("[CobblePulse-Claims] restore_pending.json non écrit : {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ requetes

    public static boolean pending(int claimId) {
        for (Job j : JOBS) if (j.claim == claimId) return true;
        return false;
    }

    public static int pendingJobs() {
        return JOBS.size();
    }

    /** Une mine supprimee est-elle encore en cours de restauration sur ce rectangle ? (on ne le reclame pas avant) */
    public static boolean blocks(String dim, int x1, int z1, int x2, int z2) {
        for (Job j : JOBS) {
            if (j.keep == null && j.dim.equals(dim) && x2 >= j.minX && x1 <= j.maxX && z2 >= j.minZ && z1 <= j.maxZ) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ planification

    /** Claim d'une mine supprime : toute la boite redevient le terrain d'avant. Renvoie le nombre de chunks a traiter. */
    public static int scheduleMine(Claim c, Mines.Mine m) {
        if (c.journalChunks.isEmpty()) {
            CobblePulseClaims.LOG.warn("[CobblePulse-Claims] Mine {} supprimée sans journal du terrain (créée avant la 1.5.0) : blocs laissés en place", c.id);
            return 0;
        }
        Job j = job(c, m);
        j.chunks.addAll(c.journalChunks);
        JOBS.add(j);
        save();
        ServerLevel level = server == null ? null : MineRegen.levelOf(server, c);
        if (level != null) MineRegen.clearEntities(level, c, m);
        return j.chunks.size();
    }

    /** Regeneration avec une autre boite : ce qui en sort (ancien fond, anciens murs) retrouve son terrain. */
    public static int scheduleTrim(Claim c, Mines.Mine m) {
        if (c.journalChunks.isEmpty()) return 0;
        Job j = job(c, m);
        j.keep = Mines.box(c, m);
        j.box = null;
        j.chunks.addAll(c.journalChunks);
        JOBS.add(j);
        save();
        return j.chunks.size();
    }

    private static Job job(Claim c, Mines.Mine m) {
        Job j = new Job();
        j.claim = c.id;
        j.dim = c.dimension;
        j.name = c.displayName();
        j.minX = c.minX;
        j.minZ = c.minZ;
        j.maxX = c.maxX;
        j.maxZ = c.maxZ;
        j.box = Mines.box(c, m);
        j.exit = MineRegen.exit(c, m);
        return j;
    }

    // ------------------------------------------------------------------ execution

    public static void tick(MinecraftServer s) {
        if (JOBS.isEmpty()) return;
        server = s;
        int budget = Math.max(64, Mines.settings().blocks_per_tick);
        while (budget > 0 && !JOBS.isEmpty()) {
            Job j = JOBS.get(0);
            if (j.chunks.isEmpty()) {
                finish(j);
                continue;
            }
            long key = j.chunks.get(j.chunks.size() - 1);
            int used;
            try {
                used = restoreChunk(j, key, budget);
            } catch (Exception e) {
                CobblePulseClaims.LOG.error("[CobblePulse-Claims] Restauration du chunk {} (claim {}) : {}", key, j.claim, e.toString());
                used = -1;
            }
            if (used >= budget) {
                budget = 0; // chunk pas fini : reprise au tick suivant
            } else {
                j.chunks.remove(j.chunks.size() - 1);
                budget -= Math.max(1, used);
            }
        }
    }

    /** Termine tout de suite les restaurations en attente (tests). */
    public static void drain() {
        for (int guard = 0; guard < 100_000 && !JOBS.isEmpty(); guard++) tick(server);
    }

    private static void finish(Job j) {
        JOBS.remove(j);
        save();
        CobblePulseClaims.LOG.info("[CobblePulse-Claims] Terrain de la mine « {} » (claim {}) restauré : {} blocs{}", j.name, j.claim, j.restored,
                j.keep == null ? "" : " hors de la nouvelle boîte");
    }

    private static ServerLevel level(String dim) {
        if (server == null) return null;
        for (ServerLevel l : server.getAllLevels()) if (l.dimension().location().toString().equals(dim)) return l;
        return null;
    }

    /** Joueurs dans la boite de la mine (meme partiellement restauree) : vers la sortie, au-dessus du sol. */
    private static void evacuate(ServerLevel level, Job j) {
        if (j.box == null || j.exit == null) return;
        for (ServerPlayer p : new ArrayList<>(level.players())) {
            if (p.getX() < j.box[0] || p.getX() >= j.box[3] + 1 || p.getZ() < j.box[2] || p.getZ() >= j.box[5] + 1) continue;
            if (p.getY() < j.box[1] - 1 || p.getY() >= j.box[4] + 1) continue;
            int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(j.exit[0]), (int) Math.floor(j.exit[2]));
            p.teleportTo(level, j.exit[0], Math.max(j.exit[1], ground), j.exit[2], p.getYRot(), p.getXRot());
            fr.cobblepulse.claims.Msg.info(p, "La zone de minage disparaît : vous avez été déplacé.");
        }
    }

    /** Restaure au plus « budget » blocs du chunk ; renvoie le nombre traite (= budget s'il en reste). */
    private static int restoreChunk(Job j, long key, int budget) {
        ServerLevel level = level(j.dim);
        if (level == null) return 0;
        int cx = (int) key, cz = (int) (key >> 32);
        LevelChunk ch = level.getChunk(cx, cz);
        TerrainJournal.ChunkJournal jr = TerrainJournal.get(ch);
        if (jr == null) return 0;
        Int2IntOpenHashMap m = jr.states.get(j.claim);
        Int2ObjectOpenHashMap<CompoundTag> bes = jr.blockEntities.get(j.claim);
        if (m == null) return 0;
        evacuate(level, j);
        List<int[]> todo = new ArrayList<>();
        boolean more = false;
        for (int[] e : TerrainJournal.entries(jr, j.claim)) {
            if (j.kept(TerrainJournal.pos(cx, cz, e[0]))) continue;
            if (todo.size() >= budget) {
                more = true;
                break;
            }
            todo.add(e);
        }
        TerrainJournal.restoring = true;
        try {
            // 1) contenus vides : rien ne tombe au sol
            for (int[] e : todo) {
                BlockEntity cur = level.getBlockEntity(TerrainJournal.pos(cx, cz, e[0]));
                if (cur instanceof Clearable cl) cl.clearContent();
            }
            // 2) etats d'origine
            for (int[] e : todo) {
                level.setBlock(TerrainJournal.pos(cx, cz, e[0]), Block.stateById(e[1]), FLAGS);
                m.remove(e[0]);
                j.restored++;
            }
            // 3) blocs-entites d'origine
            if (bes != null) {
                for (int[] e : todo) {
                    CompoundTag tag = bes.remove(e[0]);
                    if (tag == null) continue;
                    BlockPos pos = TerrainJournal.pos(cx, cz, e[0]);
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be == null) continue;
                    be.loadWithComponents(tag, level.registryAccess());
                    be.setChanged();
                    BlockState st = level.getBlockState(pos);
                    level.sendBlockUpdated(pos, st, st, Block.UPDATE_CLIENTS);
                }
            }
        } finally {
            TerrainJournal.restoring = false;
        }
        Claim alive = ClaimManager.get(j.claim);
        if (m.isEmpty()) {
            jr.states.remove(j.claim);
            jr.blockEntities.remove(j.claim);
            if (alive != null && alive.journalChunks.remove(key)) Store.saveClaim(alive);
        }
        TerrainJournal.set(ch, jr);
        return more ? budget : todo.size();
    }
}
