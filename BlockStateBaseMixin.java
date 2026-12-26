package br.quicksters.mixin;

import br.quicksters.power.Powers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Vibração: paredes deixam de colidir, mas o chão continua sustentando. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateBaseMixin {
	@Inject(method = "getCollisionShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
			at = @At("HEAD"), cancellable = true, require = 1)
	private void quicksters$phase(BlockGetter level, BlockPos pos, CollisionContext context, CallbackInfoReturnable<VoxelShape> cir) {
		if (!(context instanceof EntityCollisionContext entityContext)) {
			return;
		}

		Entity entity = entityContext.getEntity();

		if (!(entity instanceof Player player) || !Powers.get(player).phasing()) {
			return;
		}

		BlockBehaviour.BlockStateBase self = (BlockBehaviour.BlockStateBase) (Object) this;

		// Blocos inquebráveis (bedrock, barreira) continuam sólidos.
		if (self.getDestroySpeed(level, pos) < 0) {
			return;
		}

		// Formato sem contexto de entidade: não volta a entrar neste ramo.
		VoxelShape shape = self.getCollisionShape(level, pos);

		if (!shape.isEmpty() && pos.getY() + shape.max(Direction.Axis.Y) > player.getY() + 0.1) {
			cir.setReturnValue(Shapes.empty());
		}
	}
}
