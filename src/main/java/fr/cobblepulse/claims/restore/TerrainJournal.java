package fr.cobblepulse.claims.restore;

import fr.cobblepulse.claims.CobblePulseClaims;
import fr.cobblepulse.claims.claim.ClaimManager;
import fr.cobblepulse.claims.data.Claim;
import fr.cobblepulse.claims.mine.Mines;
import fr.cobblepulse.claims.storage.Store;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Journal du terrain d'origine des zones de minage. A la premiere modification d'un bloc de la boite d'une mine
 * (volume + sceau de bedrock), son etat d'avant (et le contenu de son bloc-entite) est retenu dans le chunk lui-meme
 * (piece jointe persistante Fabric) : le journal est sauvegarde, charge et decharge avec le chunk, en meme temps que
 * les blocs qu'il decrit. A la suppression du claim, la mine redevient le terrain d'avant.
 */
public final class TerrainJournal {
    /** Vrai pendant une restauration : les poses de blocs ne sont pas journalisees. */
    public static boolean restoring;
    private static final Map<ResourceKey<Level>, String> DIMS = new java.util.concurrent.ConcurrentHashMap<>();

    public static final AttachmentType<ChunkJournal> TYPE = AttachmentRegistry.createPersistent(
            ResourceLocation.fromNamespaceAndPath(CobblePulseClaims.MOD_ID, "terrain_journal"),
            CompoundTag.CODEC.xmap(ChunkJournal::fromTag, ChunkJournal::toTag));

    private TerrainJournal() {}

    public static void init() {
        CobblePulseClaims.LOG.debug("[CobblePulse-Claims] Journal du terrain : {}", TYPE.identifier());
    }

    /** Etats d'origine, par claim, des blocs modifies d'un chunk. */
    public static final class ChunkJournal {
        /** claim -> (index local -> etat d'origine, id global). */
        final Int2ObjectOpenHashMap<Int2IntOpenHashMap> states = new Int2ObjectOpenHashMap<>();
        /** claim -> (index local -> bloc-entite d'origine). */
        final Int2ObjectOpenHashMap<Int2ObjectOpenHashMap<CompoundTag>> blockEntities = new Int2ObjectOpenHashMap<>();
        transient boolean purged;

        public int size(int claimId) {
            Int2IntOpenHashMap m = states.get(claimId);
            return m == null ? 0 : m.size();
        }

        boolean isEmpty() {
            return states.isEmpty();
        }

        CompoundTag toTag() {
            CompoundTag root = new CompoundTag();
            ListTag claims = new ListTag();
            for (Int2ObjectMap.Entry<Int2IntOpenHashMap> e : states.int2ObjectEntrySet()) {
                if (e.getValue().isEmpty()) continue;
                CompoundTag ct = new CompoundTag();
                ct.putInt("claim", e.getIntKey());
                ListTag palette = new ListTag();
                Object2IntOpenHashMap<BlockState> ids = new Object2IntOpenHashMap<>();
                ids.defaultReturnValue(-1);
                int[] pos = new int[e.getValue().size()], pal = new int[pos.length];
                int k = 0;
                for (Int2IntMap.Entry s : e.getValue().int2IntEntrySet()) {
                    BlockState st = Block.stateById(s.getIntValue());
                    int id = ids.getInt(st);
                    if (id < 0) {
                        palette.add(NbtUtils.writeBlockState(st));
                        ids.put(st, id = palette.size() - 1);
                    }
                    pos[k] = s.getIntKey();
                    pal[k++] = id;
                }
                ct.put("palette", palette);
                ct.putIntArray("pos", pos);
                ct.putIntArray("state", pal);
                Int2ObjectOpenHashMap<CompoundTag> bes = blockEntities.get(e.getIntKey());
                if (bes != null && !bes.isEmpty()) {
                    ListTag list = new ListTag();
                    for (Int2ObjectMap.Entry<CompoundTag> b : bes.int2ObjectEntrySet()) {
                        CompoundTag bt = new CompoundTag();
                        bt.putInt("i", b.getIntKey());
                        bt.put("nbt", b.getValue());
                        list.add(bt);
                    }
                    ct.put("block_entities", list);
                }
                claims.add(ct);
            }
            root.put("claims", claims);
            return root;
        }

        static ChunkJournal fromTag(CompoundTag root) {
            ChunkJournal j = new ChunkJournal();
            for (Tag t : root.getList("claims", Tag.TAG_COMPOUND)) {
                CompoundTag ct = (CompoundTag) t;
                int claim = ct.getInt("claim");
                ListTag palette = ct.getList("palette", Tag.TAG_COMPOUND);
                int[] ids = new int[palette.size()];
                for (int i = 0; i < ids.length; i++) ids[i] = Block.getId(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), palette.getCompound(i)));
                int[] pos = ct.getIntArray("pos"), pal = ct.getIntArray("state");
                Int2IntOpenHashMap m = new Int2IntOpenHashMap(pos.length);
                for (int i = 0; i < pos.length && i < pal.length; i++) if (pal[i] >= 0 && pal[i] < ids.length) m.put(pos[i], ids[pal[i]]);
                if (!m.isEmpty()) j.states.put(claim, m);
                ListTag bes = ct.getList("block_entities", Tag.TAG_COMPOUND);
                if (!bes.isEmpty()) {
                    Int2ObjectOpenHashMap<CompoundTag> bm = new Int2ObjectOpenHashMap<>();
                    for (Tag b : bes) bm.put(((CompoundTag) b).getInt("i"), ((CompoundTag) b).getCompound("nbt"));
                    j.blockEntities.put(claim, bm);
                }
            }
            return j;
        }
    }

    // ------------------------------------------------------------------ positions

    static int index(BlockPos pos) {
        return (pos.getY() + 2048) << 8 | (pos.getZ() & 15) << 4 | pos.getX() & 15;
    }

    static BlockPos pos(int chunkX, int chunkZ, int index) {
        return new BlockPos(chunkX << 4 | index & 15, (index >>> 8) - 2048, chunkZ << 4 | index >> 4 & 15);
    }

    public static ChunkJournal get(LevelChunk chunk) {
        return ((AttachmentTarget) (Object) chunk).getAttached(TYPE);
    }

    static void set(LevelChunk chunk, ChunkJournal j) {
        AttachmentTarget t = (AttachmentTarget) (Object) chunk;
        if (j == null || j.isEmpty()) t.removeAttached(TYPE);
        else t.setAttached(TYPE, j);
        chunk.setUnsaved(true);
    }

    private static String dim(Level level) {
        return DIMS.computeIfAbsent(level.dimension(), k -> k.location().toString());
    }

    // ------------------------------------------------------------------ enregistrement

    /** Appele avant chaque changement de bloc d'un chunk serveur (LevelChunk#setBlockState). */
    public static void before(LevelChunk chunk, BlockPos pos, BlockState next) {
        if (restoring || !Mines.any()) return;
        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel)) return;
        Claim c = ClaimManager.at(dim(level), pos.getX(), pos.getZ());
        if (c == null || !Mines.isMine(c.id)) return;
        Mines.Mine mine = Mines.get(c.id);
        if (mine == null || pos.getY() < mine.y_min - 1 || pos.getY() > mine.y_max) return;
        BlockState old = chunk.getBlockState(pos);
        if (old == next) return;
        AttachmentTarget t = (AttachmentTarget) (Object) chunk;
        ChunkJournal j = t.getAttached(TYPE);
        if (j == null) {
            j = new ChunkJournal();
            j.purged = true;
            t.setAttached(TYPE, j);
        } else if (!j.purged) purge(chunk, j);
        Int2IntOpenHashMap m = j.states.get(c.id);
        if (m == null) j.states.put(c.id, m = new Int2IntOpenHashMap());
        int idx = index(pos);
        if (m.containsKey(idx)) return;
        m.put(idx, Block.getId(old));
        if (old.hasBlockEntity()) {
            BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
            if (be != null) {
                try {
                    j.blockEntities.computeIfAbsent(c.id, k -> new Int2ObjectOpenHashMap<>()).put(idx, be.saveWithFullMetadata(level.registryAccess()));
                } catch (Exception e) {
                    CobblePulseClaims.LOG.warn("[CobblePulse-Claims] Bloc-entité non journalisé en {} : {}", pos, e.toString());
                }
            }
        }
        chunk.setUnsaved(true);
        if (c.journalChunks.add(chunk.getPos().toLong())) Store.saveClaim(c);
    }

    /** Oublie les entrees des claims qui ne sont plus des mines, sans restauration en attente (une fois par chargement). */
    private static void purge(LevelChunk chunk, ChunkJournal j) {
        j.purged = true;
        IntArrayList dead = new IntArrayList();
        for (int id : j.states.keySet()) if ((ClaimManager.get(id) == null || !Mines.isMine(id)) && !TerrainRestore.pending(id)) dead.add(id);
        if (dead.isEmpty()) return;
        for (int id : dead) {
            j.states.remove(id);
            j.blockEntities.remove(id);
        }
        chunk.setUnsaved(true);
    }

    /** Nombre de blocs journalises pour un claim dans les chunks charges (tests, fiche admin). */
    public static int loadedEntries(ServerLevel level, Claim c) {
        int n = 0;
        for (long key : new ArrayList<>(c.journalChunks)) {
            LevelChunk ch = level.getChunkSource().getChunkNow((int) key, (int) (key >> 32));
            if (ch == null) continue;
            ChunkJournal j = get(ch);
            if (j != null) n += j.size(c.id);
        }
        return n;
    }

    /** Positions journalisees d'un claim dans les chunks charges (tests). */
    public static List<BlockPos> positions(ServerLevel level, Claim c) {
        List<BlockPos> out = new ArrayList<>();
        for (long key : new ArrayList<>(c.journalChunks)) {
            LevelChunk ch = level.getChunkSource().getChunkNow((int) key, (int) (key >> 32));
            ChunkJournal j = ch == null ? null : get(ch);
            if (j == null) continue;
            for (int[] e : entries(j, c.id)) out.add(pos((int) key, (int) (key >> 32), e[0]));
        }
        return out;
    }

    /** Entrees d'un claim dans un chunk (ordre quelconque). */
    static List<int[]> entries(ChunkJournal j, int claimId) {
        List<int[]> out = new ArrayList<>();
        Int2IntOpenHashMap m = j.states.get(claimId);
        if (m != null) for (Int2IntMap.Entry e : m.int2IntEntrySet()) out.add(new int[]{e.getIntKey(), e.getIntValue()});
        return out;
    }
}
