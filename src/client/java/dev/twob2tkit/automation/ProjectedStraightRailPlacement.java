package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import dev.twob2tkit.builder.LitematicaAccess;
import dev.twob2tkit.runtime.engine.BorerMiningConfirmation;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Ordinary top-face placement constrained to the original straight powered rail. */
final class ProjectedStraightRailPlacement {
    private static final BorerMiningConfirmation PREDICTIONS = new BorerMiningConfirmation();
    private static final double[] TOP_SAMPLES = {.5, .2, .8, .1, .9};

    private ProjectedStraightRailPlacement() {}

    static boolean requested(JsonObject request) {
        if (!request.has("projected_straight_rail")) return false;
        var flag = request.get("projected_straight_rail");
        if (!flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Straight rail placement flag must be boolean");
        }
        return flag.getAsBoolean();
    }

    static boolean aligned(RailShape shape, Vec3 eye, Vec3 point) {
        double x = Math.abs(point.x - eye.x);
        double z = Math.abs(point.z - eye.z);
        return shape == RailShape.EAST_WEST && x > z + .08
            || shape == RailShape.NORTH_SOUTH && z > x + .08;
    }

    static RailShape require(Minecraft client, JsonObject request, BlockPos anchor, Direction face, boolean owned) {
        if (!owned || client.player.getHealth() < 19 || client.player.getFoodData().getFoodLevel() < 18
            || client.player.getAirSupply() < 270 || client.player.hasInfiniteMaterials()
            || client.player.isInWater() || client.player.isInLava() || client.player.isOnFire()
            || client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu
            || !client.player.containerMenu.getCarried().isEmpty()
            || client.player.isUsingItem() || client.options.keyUse.isDown()
            || !client.player.getMainHandItem().is(Items.POWERED_RAIL) || face != Direction.UP) {
            throw new IllegalStateException("Dry guarded straight rail placement requires a powered rail and top face");
        }
        var target = anchor.above();
        var selection = LitematicaAccess.lockedBuildSelection();
        var model = LitematicaAccess.schematicWorld();
        if (model == null || !selection.key().equals(ProjectionLoadPolicy.text(request, "placement_key", 8192))
            || !selection.contains(target) || !LitematicaAccess.inVisibleLayer(target)
            || !LitematicaAccess.loadingReason(selection).isEmpty()
            || !ProjectedModelWaterGuard.loaded(client, target) || !ProjectedModelWaterGuard.loaded(client, anchor)) {
            throw new IllegalStateException("Locked projection and server-loaded rail site required");
        }
        var goal = model.getBlockState(target);
        var foundation = client.level.getBlockState(anchor);
        if (!goal.is(Blocks.POWERED_RAIL) || !goal.getFluidState().isEmpty()
            || !client.level.getBlockState(target).isAir() || PREDICTIONS.pending(client.level, target)
            || !foundation.equals(model.getBlockState(anchor)) || !foundation.getFluidState().isEmpty()
            || client.level.getBlockEntity(anchor) != null || !foundation.isCollisionShapeFullBlock(client.level, anchor)
            || client.player.getBoundingBox().intersects(new AABB(target))
            || !client.level.getEntities(client.player, new AABB(target),
                entity -> entity instanceof LivingEntity && entity.isAlive()).isEmpty()) {
            throw new IllegalStateException("Original dry straight rail cell and matching dry solid foundation required");
        }
        var shape = goal.getValue(PoweredRailBlock.SHAPE);
        if (shape != RailShape.EAST_WEST && shape != RailShape.NORTH_SOUTH) {
            throw new IllegalStateException("Slopes and curves require ordinary rail construction");
        }
        return shape;
    }

    static BlockHitResult visible(Minecraft client, BlockPos anchor, RailShape shape) {
        Vec3 eye = client.player.getEyePosition();
        for (double x : TOP_SAMPLES) {
            for (double z : TOP_SAMPLES) {
                Vec3 aim = new Vec3(anchor.getX() + x, anchor.getY() + 1 - BlockFaceTarget.INSET, anchor.getZ() + z);
                if (!aligned(shape, eye, aim) || eye.distanceTo(aim) > client.player.blockInteractionRange() - .1) continue;
                var hit = client.level.clip(new ClipContext(eye, aim, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
                if (BlockFaceTarget.matches(hit, anchor, Direction.UP)) return hit;
            }
        }
        throw new IllegalStateException("No visible top-face ray aligned with the original rail");
    }

    static void verifyVanillaPrediction(Minecraft client, BlockPos anchor, RailShape shape, BlockHitResult hit) {
        var context = new BlockPlaceContext(client.player, InteractionHand.MAIN_HAND, client.player.getMainHandItem(), hit);
        var predicted = Blocks.POWERED_RAIL.getStateForPlacement(context);
        if (!anchor.above().equals(context.getClickedPos()) || predicted == null
            || predicted.getValue(PoweredRailBlock.SHAPE) != shape
            || !aligned(shape, client.player.getEyePosition(), hit.getLocation())) {
            throw new IllegalStateException("The current ordinary use would place a different rail axis");
        }
    }
}
