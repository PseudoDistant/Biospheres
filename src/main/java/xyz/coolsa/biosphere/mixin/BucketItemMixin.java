package xyz.coolsa.biosphere.mixin;

import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Mixin;

// DimensionType.ultraWarm() was removed in 26.1.1. Biome-based water evaporation
// behaviour needs re-investigation against the new fluid system.
@Mixin(BucketItem.class)
public abstract class BucketItemMixin extends Item {
    public BucketItemMixin(Properties properties) { super(properties); }
}
