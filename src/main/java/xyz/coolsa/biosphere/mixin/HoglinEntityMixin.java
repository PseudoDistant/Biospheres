package xyz.coolsa.biosphere.mixin;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.hoglin.HoglinBase;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

// DimensionType.piglinSafe() was removed in 26.1.1. Biome-based conversion
// behaviour needs re-investigation against the new entity AI in this version.
@Mixin(Hoglin.class)
public abstract class HoglinEntityMixin extends Animal implements HoglinBase {
    protected HoglinEntityMixin(EntityType<? extends Animal> entityType, Level level) {
        super(entityType, level);
    }
}
