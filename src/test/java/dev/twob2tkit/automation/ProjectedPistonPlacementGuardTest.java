package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectedPistonPlacementGuardTest {
    @Test void pistonUsesTheOppositeNormalLookWhileObserverKeepsItsFacing() {
        for (Direction direction : Direction.values()) {
            assertEquals(direction, ProjectedObserverPlacementGuard.lookDirection(direction, false));
            assertEquals(direction.getOpposite(), ProjectedObserverPlacementGuard.lookDirection(direction, true));
        }
    }

    @Test void pistonPlacementRequiresAnExplicitBooleanOptIn() {
        var request = new JsonObject();
        assertFalse(ProjectedObserverPlacementGuard.pistonRequested(request));
        request.addProperty("projected_piston_place", "true");
        assertThrows(IllegalArgumentException.class, () -> ProjectedObserverPlacementGuard.pistonRequested(request));
        request.addProperty("projected_piston_place", true);
        assertTrue(ProjectedObserverPlacementGuard.pistonRequested(request));
    }
}
