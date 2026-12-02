package fr.cobblepulse.claims.mixin;

import fr.cobblepulse.claims.border.NetherPortals;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.FireChargeItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.context.UseOnContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Briquet et boule de feu : retient le joueur pendant la pose du feu (qui peut allumer un portail). */
@Mixin({FlintAndSteelItem.class, FireChargeItem.class})
public abstract class FireStarterItemMixin {
    @Inject(method = "useOn", at = @At("HEAD"))
    private void cpclaims$begin(UseOnContext ctx, CallbackInfoReturnable<InteractionResult> cir) {
        NetherPortals.beginLight(ctx.getPlayer());
    }

    @Inject(method = "useOn", at = @At("RETURN"))
    private void cpclaims$end(UseOnContext ctx, CallbackInfoReturnable<InteractionResult> cir) {
        NetherPortals.endLight();
    }
}
