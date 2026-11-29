package dev.twob2tkit.automation;

import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectedStraightRailPlacementTest {
    @Test
    void northApproachUsesAVisibleOffCenterRayOnlyWhenItsAxisMatches() {
        Vec3 eye = new Vec3(760898.31, 49.74, 797858.66);
        Vec3 center = new Vec3(760898.5, 49, 797859.5);
        Vec3 edge = new Vec3(760898.9, 49, 797859.1);
        assertFalse(ProjectedStraightRailPlacement.aligned(RailShape.EAST_WEST, eye, center));
        assertTrue(ProjectedStraightRailPlacement.aligned(RailShape.EAST_WEST, eye, edge));
        assertTrue(ProjectedStraightRailPlacement.aligned(RailShape.NORTH_SOUTH, eye, center));
        assertFalse(ProjectedStraightRailPlacement.aligned(RailShape.ASCENDING_EAST, eye, edge));
        assertFalse(ProjectedStraightRailPlacement.aligned(RailShape.EAST_WEST, eye, eye.add(.52, 0, .5)));
    }
}
