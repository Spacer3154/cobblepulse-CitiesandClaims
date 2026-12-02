package fr.cobblepulse.claims.mixin;

import fr.cobblepulse.claims.border.NetherPortals;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Allumage d'un portail du Nether : le cadre reste eteint (le feu pose s'eteint normalement) si NetherPortals refuse. */
@Mixin(BaseFireBlock.class)
public abstract class BaseFireBlockMixin {
    @Inject(method = "onPlace", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/portal/PortalShape;createPortalBlocks()V"), cancellable = true)
    private void cpclaims$light(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved, CallbackInfo ci) {
        if (!NetherPortals.allowCreate(level, pos)) ci.cancel();
    }
}
