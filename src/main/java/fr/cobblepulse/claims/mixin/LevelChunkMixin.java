package fr.cobblepulse.claims.mixin;

import fr.cobblepulse.claims.restore.TerrainJournal;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Journal du terrain : etat d'origine des blocs modifies dans un territoire joueur (restauration a l'abandon). */
@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin {
    @Inject(method = "setBlockState", at = @At("HEAD"))
    private void cpclaims$journal(BlockPos pos, BlockState state, boolean moved, CallbackInfoReturnable<BlockState> cir) {
        TerrainJournal.before((LevelChunk) (Object) this, pos, state);
    }
}
