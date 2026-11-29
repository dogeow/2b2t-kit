package dev.twob2tkit.automation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ModelWaterCollectorTest {
    private static final BlockPos TAIL = new BlockPos(7, 61, 1);
    private static final UUID UPPER_CART = new UUID(3, 4);
    private static final Vec3 SETTLED = new Vec3(8.3225, 60.9375, 1.5);

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    @Test
    void onlyTheWitnessedStationaryHopperCartInTheTailCellIsAllowed() {
        var pin = new ModelWaterCollector(TAIL, UPPER_CART);
        var hopperCart = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("minecraft:hopper_minecart"));
        assertTrue(pin.allows(TAIL, UPPER_CART, hopperCart, SETTLED, Vec3.ZERO));
        assertFalse(pin.allows(TAIL.east(), UPPER_CART, hopperCart, SETTLED, Vec3.ZERO));
        assertFalse(pin.allows(TAIL, new UUID(1, 2), hopperCart, SETTLED, Vec3.ZERO));
        assertFalse(pin.allows(TAIL, UPPER_CART, BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("minecraft:chest_minecart")), SETTLED, Vec3.ZERO));
        assertFalse(pin.allows(TAIL, UPPER_CART, BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("minecraft:villager")), SETTLED, Vec3.ZERO));
        assertFalse(pin.allows(TAIL, UPPER_CART, hopperCart, SETTLED.add(.08, 0, 0), Vec3.ZERO));
        assertFalse(pin.allows(TAIL, UPPER_CART, hopperCart, SETTLED, new Vec3(.08, 0, 0)));
    }

    @Test
    void requiresOriginalHoneyAndUnchangedDryWestFacingOpenStop() {
        var pin = new ModelWaterCollector(TAIL, UPPER_CART);
        var actual = new ModelWaterPlanTest.Grid();
        var model = new ModelWaterPlanTest.Grid();
        var stop = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, Direction.WEST)
                .setValue(TrapDoorBlock.HALF, Half.BOTTOM).setValue(TrapDoorBlock.OPEN, true);
        for (var grid : new ModelWaterPlanTest.Grid[]{actual, model}) {
            grid.rows.put(TAIL.east(), stop);
            grid.rows.put(TAIL.below(), Blocks.HONEY_BLOCK.defaultBlockState());
            grid.rows.put(TAIL.east().below(), Blocks.HONEY_BLOCK.defaultBlockState());
        }
        model.rows.put(TAIL, Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 7));
        assertTrue(pin.hasOriginalStop(actual, model));
        actual.rows.put(TAIL.east(), stop.setValue(TrapDoorBlock.OPEN, false));
        assertFalse(pin.hasOriginalStop(actual, model));
        actual.rows.put(TAIL.east(), stop);
        actual.rows.remove(TAIL.east().below());
        assertFalse(pin.hasOriginalStop(actual, model));
    }
}
