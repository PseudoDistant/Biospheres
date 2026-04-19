package xyz.coolsa.biosphere.mixin;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

// DimensionType.piglinSafe() was removed in 26.1.1. Biome-based conversion
// behaviour needs re-investigation against the new entity AI in this version.
@Mixin(AbstractPiglin.class)
public abstract class AbstractPiglinEntityMixin extends Monster {
    protected AbstractPiglinEntityMixin(EntityType<? extends Monster> entityType, Level level) {
        super(entityType, level);
    }
}
