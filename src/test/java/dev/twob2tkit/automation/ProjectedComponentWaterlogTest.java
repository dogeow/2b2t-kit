package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.phys.shapes.Shapes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectedComponentWaterlogTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void originalDimensionAndShapeAreNotChangedByWaterlogging() {
        var waterlogged = BlockStateProperties.WATERLOGGED;
        var stairs = Blocks.POLISHED_BLACKSTONE_STAIRS.defaultBlockState();
        var roots = Blocks.MANGROVE_ROOTS.defaultBlockState();
        var rail = Blocks.POWERED_RAIL.defaultBlockState().setValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT,RailShape.EAST_WEST);
        for (var dry : new net.minecraft.world.level.block.state.BlockState[]{stairs,roots,rail}) {
            var wet=dry.setValue(waterlogged,true);
            assertTrue(ProjectedComponentWaterlog.exactPair(dry,wet));
            assertFalse(ProjectedComponentWaterlog.exactPair(wet,wet));
        }
        var wetRail=rail.setValue(waterlogged,true);
        assertFalse(ProjectedComponentWaterlog.exactPair(rail.setValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT,RailShape.NORTH_SOUTH),wetRail));
        assertFalse(ProjectedComponentWaterlog.exactPair(stairs,stairs.setValue(BlockStateProperties.HALF,Half.TOP).setValue(waterlogged,true)));
    }

    @Test void originalTreeCollectorLeavesAndBottomInnerStairsCanBeWaterlogged() {
        var waterlogged=BlockStateProperties.WATERLOGGED;
        var oak=Blocks.OAK_STAIRS.defaultBlockState();
        for (var shape : new StairsShape[]{StairsShape.STRAIGHT,StairsShape.INNER_LEFT,StairsShape.INNER_RIGHT}) {
            var dry=oak.setValue(BlockStateProperties.STAIRS_SHAPE,shape);
            assertTrue(ProjectedComponentWaterlog.exactPair(dry,dry.setValue(waterlogged,true)));
        }
        var outer=oak.setValue(BlockStateProperties.STAIRS_SHAPE,StairsShape.OUTER_LEFT);
        assertFalse(ProjectedComponentWaterlog.exactPair(outer,outer.setValue(waterlogged,true)));
        var natural=Blocks.OAK_LEAVES.defaultBlockState();
        var permanent=natural.setValue(BlockStateProperties.PERSISTENT,true);
        assertFalse(ProjectedComponentWaterlog.exactPair(natural,natural.setValue(waterlogged,true)));
        assertTrue(ProjectedComponentWaterlog.exactPair(permanent,permanent.setValue(waterlogged,true)));
    }

    @Test void blackstoneWashStairsSealOnlyTheFaceThatProtectsTheRepeater() {
        var west=Blocks.POLISHED_BLACKSTONE_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING,Direction.WEST)
            .setValue(BlockStateProperties.WATERLOGGED,true);
        var collision=west.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO);
        assertTrue(Shapes.mergedFaceOccludes(collision,Shapes.empty(),Direction.WEST));
        assertFalse(Shapes.mergedFaceOccludes(collision,Shapes.empty(),Direction.EAST));
    }

    @Test void componentAdmissionIsExplicitAndStrictlyTyped() {
        var request=new JsonObject();
        assertFalse(ProjectedComponentWaterlog.requested(request));
        request.addProperty(ProjectedComponentWaterlog.FLAG,"true");
        assertThrows(IllegalArgumentException.class,()->ProjectedComponentWaterlog.requested(request));
        request.addProperty(ProjectedComponentWaterlog.FLAG,true);
        assertTrue(ProjectedComponentWaterlog.requested(request));
    }
}
