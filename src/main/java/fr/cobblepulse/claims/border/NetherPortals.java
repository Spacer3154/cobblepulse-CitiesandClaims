package fr.cobblepulse.claims.border;

import fr.cobblepulse.claims.ClaimsConfig;
import fr.cobblepulse.claims.Msg;
import fr.cobblepulse.claims.claim.ClaimManager;
import fr.cobblepulse.claims.data.Claim;
import fr.cobblepulse.claims.perm.Perms;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Portails du Nether (config.json → portals). Allumage reserve au staff en contournement, passage limite aux zones admin,
 * et jamais vers une destination hors WorldBorder (le passage par portail ne passe pas par teleportTo : sans ce controle,
 * un portail du Nether menait au-dela de la bordure de l'Overworld et y generait des chunks).
 */
public final class NetherPortals {
    /** Joueur qui utilise un briquet ou une boule de feu pendant la pose du feu (meme fil, appel synchrone). */
    private static final ThreadLocal<Player> LIGHTER = new ThreadLocal<>();

    private NetherPortals() {}

    public static void beginLight(Player p) {
        LIGHTER.set(p);
    }

    public static void endLight() {
        LIGHTER.remove();
    }

    private static ClaimsConfig.Portals cfg() {
        return ClaimsConfig.get().portals;
    }

    public static boolean inAdminZone(Level level, BlockPos pos) {
        Claim c = ClaimManager.top(ClaimManager.at(level, pos));
        return c != null && c.isAdmin();
    }

    /** Un feu vient d'etre pose dans un cadre d'obsidienne valide : le portail peut-il s'allumer ? */
    public static boolean allowCreate(Level level, BlockPos pos) {
        // cote client : jamais de portail predit, le serveur envoie les vrais blocs s'il l'autorise
        if (level.isClientSide()) return false;
        if (!cfg().block_player_nether_portals) return true;
        Player p = LIGHTER.get();
        if (p instanceof ServerPlayer sp) {
            if (Perms.bypass(sp)) return true;
            Msg.deny(sp, "portal_create", cfg().message);
        }
        return false;
    }

    /** Passage d'une entite par un portail du Nether depuis « from » ; false = passage annule (aucun portail genere). */
    public static boolean allowTravel(ServerLevel from, Entity e, BlockPos portal) {
        ServerPlayer p = e instanceof ServerPlayer sp ? sp : null;
        if (p != null && Perms.bypass(p)) return true;
        if (cfg().block_player_nether_portals && !(cfg().allow_in_admin_zones && inAdminZone(from, portal))) {
            if (p != null) Msg.deny(p, "portal_use", cfg().message);
            return false;
        }
        ResourceKey<Level> key = from.dimension() == Level.NETHER ? Level.OVERWORLD : Level.NETHER;
        ServerLevel to = from.getServer().getLevel(key);
        if (to == null) return true;
        double scale = DimensionType.getTeleportationScale(from.dimensionType(), to.dimensionType());
        if (WorldBorders.inside(ClaimManager.dim(to), e.getX() * scale, e.getZ() * scale)) return true;
        if (p != null) Msg.deny(p, "border_tp", "Portail inutilisable : la destination est au-delà de la bordure du monde.");
        return false;
    }
}
