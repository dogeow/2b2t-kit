package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;

/** A single witnessed hopper cart touching the final flow cell of a fixed collector. */
record ModelWaterCollector(BlockPos tail, UUID cart) {
    private static final Identifier HOPPER_MINECART = Identifier.parse("minecraft:hopper_minecart");

    static ModelWaterCollector parse(JsonObject request) {
        if (!request.has("model_water_collector")) return null;
        var value = request.get("model_water_collector");
        if (!value.isJsonObject()) throw new IllegalArgumentException("Expected collector tail and cart UUID");
        var pin = value.getAsJsonObject();
        if (pin.size() != 2 || !pin.has("tail") || !pin.has("cart_uuid"))
            throw new IllegalArgumentException("Expected collector tail and cart UUID");
        return new ModelWaterCollector(ProjectedSourceColumnGuard.point(pin.get("tail")),
                UUID.fromString(ProjectionLoadPolicy.text(pin, "cart_uuid", 36)));
    }

    boolean inPlan(ProjectedWaterFlowPolicy.Bounds bounds, BlockPos source) {
        return !source.equals(tail) && source.getY() == tail.getY()
                && bounds.contains(new ProjectedWaterFlowPolicy.Cell(tail.getX(), tail.getY(), tail.getZ()))
                && bounds.contains(new ProjectedWaterFlowPolicy.Cell(tail.getX()+1, tail.getY(), tail.getZ()));
    }

    boolean hasOriginalStop(BlockGetter actual, BlockGetter model) {
        var incoming = model.getBlockState(tail);
        if (!incoming.is(Blocks.WATER) || incoming.getValue(LiquidBlock.LEVEL) != 7) return false;
        var stop = model.getBlockState(tail.east());
        if (!stop.is(Blocks.OAK_TRAPDOOR) || !stop.getValue(TrapDoorBlock.OPEN)
                || stop.getValue(TrapDoorBlock.POWERED) || stop.getValue(TrapDoorBlock.WATERLOGGED)
                || stop.getValue(TrapDoorBlock.FACING) != Direction.WEST
                || stop.getValue(TrapDoorBlock.HALF) != Half.BOTTOM
                || !actual.getBlockState(tail.east()).equals(stop)) return false;
        var honey = Blocks.HONEY_BLOCK.defaultBlockState();
        return actual.getBlockState(tail.below()).equals(honey)
                && model.getBlockState(tail.below()).equals(honey)
                && actual.getBlockState(tail.east().below()).equals(honey)
                && model.getBlockState(tail.east().below()).equals(honey);
    }

    boolean allows(BlockPos cell, Entity entity) {
        return allows(cell, entity.getUUID(), entity.getType(), entity.position(), entity.getDeltaMovement());
    }

    boolean allows(BlockPos cell, UUID uuid, EntityType<?> type, Vec3 position, Vec3 velocity) {
        if (!tail.equals(cell) || !cart.equals(uuid) || !HOPPER_MINECART.equals(BuiltInRegistries.ENTITY_TYPE.getKey(type))) return false;
        // The east cell's open west-facing trapdoor starts at x + 13/16.
        // The cart's 0.98-wide collision box rests against it atop the 15/16-high honey.
        var expected = new Vec3(tail.getX()+1+13/16.0-.49, tail.getY()-1/16.0, tail.getZ()+.5);
        return position.distanceToSqr(expected) < .02*.02 && velocity.lengthSqr() < .025*.025;
    }
}
