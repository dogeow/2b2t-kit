package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import dev.twob2tkit.builder.LitematicaAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;

import java.util.HashSet;

/** Changes only the waterlogged bit of a supported, contained original component. */
final class ProjectedComponentWaterlog {
    static final String FLAG = "projected_component_waterlog";
    private static final dev.twob2tkit.runtime.engine.BorerMiningConfirmation PREDICTIONS =
        new dev.twob2tkit.runtime.engine.BorerMiningConfirmation();
    private final BlockPos target;
    private final ProjectedWaterFlowPolicy.Bounds bounds;
    private final String placement;
    private final BlockState dry;
    private final BlockState wet;

    static boolean requested(JsonObject request) {
        if (!request.has(FLAG)) return false;
        var value = request.get(FLAG);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("Component waterlog flag must be boolean");
        return value.getAsBoolean();
    }

    static boolean exactPair(BlockState dry, BlockState wet) {
        var waterlogged = BlockStateProperties.WATERLOGGED;
        return supported(wet) && wet.hasProperty(waterlogged) && wet.getValue(waterlogged)
            && dry.equals(wet.setValue(waterlogged, false));
    }

    private static boolean supported(BlockState state) {
        return state.is(Blocks.MANGROVE_ROOTS) || state.is(Blocks.POWERED_RAIL)
            || state.is(Blocks.OAK_LEAVES) && state.getValue(BlockStateProperties.PERSISTENT)
            || state.is(Blocks.POLISHED_BLACKSTONE_STAIRS)
                && state.getValue(BlockStateProperties.HALF) == Half.BOTTOM
                && state.getValue(BlockStateProperties.STAIRS_SHAPE) == StairsShape.STRAIGHT
            || state.is(Blocks.OAK_STAIRS) && state.getValue(BlockStateProperties.HALF) == Half.BOTTOM
                && switch (state.getValue(BlockStateProperties.STAIRS_SHAPE)) {
                    case STRAIGHT, INNER_LEFT, INNER_RIGHT -> true;
                    default -> false;
                };
    }

    ProjectedComponentWaterlog(Minecraft client, JsonObject request, BlockPos target) {
        this.target = target.immutable();
        placement = ProjectionLoadPolicy.text(request,"placement_key",8192);
        var box = request.getAsJsonObject("component_water_bounds");
        if (box == null) throw new IllegalArgumentException("Original waterlogged component bounds required");
        var low = ProjectedSourceColumnGuard.point(box.get("min"));
        var high = ProjectedSourceColumnGuard.point(box.get("max"));
        bounds = new ProjectedWaterFlowPolicy.Bounds(cell(low),cell(high));
        if (!bounds.valid() || !bounds.contains(cell(target)) || high.getY() != target.getY()+1
                || low.getY() < target.getY()-3 || low.getY() >= target.getY())
            throw new IllegalArgumentException("Invalid component water containment bounds");
        var model = LitematicaAccess.schematicWorld();
        if (model == null) throw new IllegalStateException("Original projection required");
        dry = client.level.getBlockState(target);
        wet = model.getBlockState(target);
        if (!exactPair(dry,wet) || !wet.toString().equals(ProjectionLoadPolicy.text(request,"expected_wet_state",2048)))
            throw new IllegalStateException("Only the original waterlogged bit may change");
    }

    private static ProjectedWaterFlowPolicy.Cell cell(BlockPos p) {
        return new ProjectedWaterFlowPolicy.Cell(p.getX(),p.getY(),p.getZ());
    }

    private static BlockPos pos(ProjectedWaterFlowPolicy.Cell p) {
        return new BlockPos(p.x(),p.y(),p.z());
    }

    private BlockState proposed(BlockGetter level, BlockPos p) {
        return p.equals(target) ? wet : level.getBlockState(p);
    }

    private boolean canCross(BlockGetter level, BlockPos from, BlockPos to, Direction direction) {
        return !Shapes.mergedFaceOccludes(proposed(level,from).getCollisionShape(level,from),
            proposed(level,to).getCollisionShape(level,to),direction);
    }

    void require(Minecraft client, boolean before) {
        var level = client.level;
        var model = LitematicaAccess.schematicWorld();
        var selection = LitematicaAccess.lockedBuildSelection();
        var actual = level.getBlockState(target);
        if (model == null || !placement.equals(selection.key()) || !selection.contains(target)
                || !LitematicaAccess.inVisibleLayer(target) || !LitematicaAccess.loadingReason(selection).isEmpty()
                || !wet.equals(model.getBlockState(target)) || !(actual.equals(dry) || !before && actual.equals(wet))
                || level.getBlockEntity(target) != null || level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES,target))
            throw new IllegalStateException("Original waterlogged component context changed");

        var low = bounds.min();
        var high = bounds.max();
        for (int x=low.x()-1; x<=high.x()+1; x++) for (int z=low.z()-1; z<=high.z()+1; z++) {
            if (!ProjectedModelWaterGuard.loaded(client,new BlockPos(x,low.y(),z)))
                throw new IllegalStateException("Component water boundary must remain server-loaded");
            for (int y=low.y(); y<=high.y(); y++) {
                var p = new BlockPos(x,y,z);
                if ((before || !p.equals(target)) && PREDICTIONS.pending(level,p))
                    throw new IllegalStateException("Unsettled prediction in component water boundary");
            }
        }
        var world = new ProjectedWaterFlowPolicy.World() {
            public ProjectedWaterFlowPolicy.Kind kind(ProjectedWaterFlowPolicy.Cell position) {
                return classify(level,model,pos(position));
            }
            public boolean living(ProjectedWaterFlowPolicy.Cell position) {
                return !level.getEntities(client.player,new AABB(pos(position)),e->e.isAlive()
                    && !(e instanceof ItemEntity) && !(e instanceof ExperienceOrb)).isEmpty();
            }
            public boolean canCross(ProjectedWaterFlowPolicy.Cell from, ProjectedWaterFlowPolicy.Cell to) {
                var a=pos(from);var b=pos(to);
                var face=Direction.getNearest(b.getX()-a.getX(),b.getY()-a.getY(),b.getZ()-a.getZ(),Direction.UP);
                return ProjectedComponentWaterlog.this.canCross(level,a,b,face);
            }
        };
        String rejection = ProjectedWaterFlowPolicy.rejection(world,bounds,cell(target));
        if (rejection != null) throw new IllegalStateException(rejection);
        requireRegenerationWithinModel(level,model);
    }

    private ProjectedWaterFlowPolicy.Kind classify(BlockGetter level, BlockGetter model, BlockPos p) {
        if (p.equals(target)) return ProjectedWaterFlowPolicy.Kind.SOURCE;
        var current=level.getBlockState(p);
        var goal=model.getBlockState(p);
        if (!current.getFluidState().isEmpty() && !Fluids.WATER.isSame(current.getFluidState().getType()))
            return ProjectedWaterFlowPolicy.Kind.UNSAFE;
        if (ModelWaterPlan.source(current))
            return ModelWaterPlan.source(goal) ? ProjectedWaterFlowPolicy.Kind.SOURCE : ProjectedWaterFlowPolicy.Kind.UNSAFE;
        if (goal.is(Blocks.WATER) && (current.isAir() || current.is(Blocks.WATER)))
            return current.isAir() ? ProjectedWaterFlowPolicy.Kind.AIR : ProjectedWaterFlowPolicy.Kind.FLOWING;
        if ((ModelWaterPlan.same(current,goal) || exactPair(current,goal)) && !ModelWaterPlan.holds(level,p,Fluids.FLOWING_WATER))
            return ProjectedWaterFlowPolicy.Kind.BARRIER;
        return ProjectedWaterFlowPolicy.Kind.UNSAFE;
    }

    private void requireRegenerationWithinModel(BlockGetter level, BlockGetter model) {
        var low = bounds.min();
        var high = bounds.max();
        var sources = new HashSet<BlockPos>();
        for (int y=low.y();y<=target.getY();y++) {
            for(int x=low.x()-1;x<=high.x()+1;x++) for(int z=low.z()-1;z<=high.z()+1;z++) {
                var p=new BlockPos(x,y,z);
                if(ModelWaterPlan.source(proposed(level,p)))sources.add(p);
            }
            boolean changed;
            do {
                changed=false;
                for(int x=low.x();x<=high.x();x++) for(int z=low.z();z<=high.z();z++) {
                    var p=new BlockPos(x,y,z);
                    if(sources.contains(p)||!ModelWaterPlan.holds(level,p,Fluids.WATER))continue;
                    int neighbors=0;
                    for(var face:Direction.Plane.HORIZONTAL) {
                        var adjacent=p.relative(face);
                        if(sources.contains(adjacent)&&canCross(level,p,adjacent,face))neighbors++;
                    }
                    var floor=proposed(level,p.below());
                    if(neighbors<2||!(floor.isSolid()||ModelWaterPlan.source(floor)))continue;
                    if(x==low.x()||x==high.x()||z==low.z()||z==high.z()||!ModelWaterPlan.source(model.getBlockState(p)))
                        throw new IllegalStateException("Component water may regenerate outside the original source cells at "+p);
                    sources.add(p);
                    changed=true;
                }
            } while(changed);
        }
    }

    boolean expectedPacket(BlockState state) { return state.equals(wet); }
    String expectedWet() { return wet.toString(); }
}
