package dev.twob2tkit.runtime.engine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.twob2tkit.runtime.api.RotationAim;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.projectile.ShulkerBullet;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Unload an explicitly protected seed by breaking its stopped cart with one normal axe attack. */
final class ShulkerCartUnload {
    private String last = "";
    private String stableRequest = "";
    private ClientLevel stableLevel;
    private Vec3 stablePosition;
    private long stableSince, nextRead;

    private static String text(JsonObject o, String k) { return o.get(k).getAsString(); }
    private static long integer(JsonObject o, String k) { return o.get(k).getAsBigDecimal().longValueExact(); }
    private static boolean flag(JsonObject o, String k) { return o.has(k) && o.get(k).getAsBoolean(); }

    private void resetStability() {
        stableRequest = "";
        stableLevel = null;
        stablePosition = null;
        stableSince = 0;
    }

    static boolean fresh(long now, long issued, long expires, long observed) {
        return issued <= now && expires > now && expires - issued > 0 && expires - issued <= 5000
            && observed <= now && now - observed <= 1000;
    }

    static Direction horizontalWall(JsonObject r) {
        if (r == null || !r.has("temporary_wall") || !r.get("temporary_wall").isJsonPrimitive()
                || !r.getAsJsonPrimitive("temporary_wall").isString())
            throw new IllegalArgumentException("A horizontal temporary attachment wall is required");
        var wall = Direction.byName(r.get("temporary_wall").getAsString());
        if (wall == null || wall.getAxis().isVertical())
            throw new IllegalArgumentException("A horizontal temporary attachment wall is required");
        return wall;
    }

    static boolean settled(Vec3 cart, Vec3 velocity, Vec3 passenger, BlockPos stop) {
        return Math.hypot(cart.x - (stop.getX() + .5), cart.z - (stop.getZ() + .5)) <= .22
            && Math.abs(cart.y - stop.getY()) <= .08 && velocity.lengthSqr() < .0001
            && Math.hypot(passenger.x-cart.x, passenger.z-cart.z) <= .12
            && passenger.y >= stop.getY() && passenger.y < stop.getY() + .49;
    }

    static boolean clearRay(Vec3 eye, Vec3 aim, AABB cart, List<AABB> otherBoxes, double reach) {
        var hit = cart.clip(eye,aim);
        if (cart.contains(eye) || hit.isEmpty() || eye.distanceTo(aim) > reach - .1
                || aim.y > cart.minY + .14 || aim.y < cart.minY + .02) return false;
        for (AABB box : otherBoxes) {
            if (box.contains(eye) || box.clip(eye,hit.get()).isPresent() || box.contains(hit.get())) return false;
        }
        return true;
    }

    private static Vec3 aim(Minecraft c, Minecart cart, Shulker seed) {
        var eye=c.player.getEyePosition(); var box=cart.getBoundingBox();
        var obstructing=c.level.getEntities(c.player,new AABB(eye,box.getCenter()).inflate(1),
            e->e!=cart && e.isAlive() && (e==seed || e.isPickable())).stream()
            .map(e->e.getBoundingBox().inflate(Math.max(.015,e.getPickRadius()))).toList();
        for (double y : new double[]{.06,.10,.13}) {
            for (double x : new double[]{.5,.1,.9}) for (double z : new double[]{.5,.1,.9}) {
                var point=new Vec3(box.minX+box.getXsize()*x,box.minY+y,box.minZ+box.getZsize()*z);
                if (!clearRay(eye,point,box,obstructing,c.player.entityInteractionRange())) continue;
                var block=c.level.clip(new ClipContext(eye,point,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,c.player));
                if (block.getType()==HitResult.Type.MISS) return point;
            }
        }
        return null;
    }

    static boolean landingGeometry(boolean stopClear, boolean floorSolid, boolean roofSturdy,
                                   boolean temporaryWallSolid, boolean oppositeClear,
                                   boolean shellSpaceUnobstructed) {
        return stopClear && floorSolid && roofSturdy && temporaryWallSolid
            && oppositeClear && shellSpaceUnobstructed;
    }

    private static boolean safeLanding(Minecraft c, BlockPos stop, Direction wall, Shulker seed) {
        if (wall.getAxis().isVertical()) return false;
        var support=stop.relative(wall);
        var opening=stop.relative(wall.getOpposite());
        for (BlockPos cell : List.of(stop,support,opening)) {
            var chunk=c.level.getChunkSource().getChunk(cell.getX()>>4,cell.getZ()>>4,ChunkStatus.FULL,false);
            if (!LoadedServerChunkEvidence.isServerChunk(c.level,chunk)) return false;
        }
        // The temporary wall provides an immediately valid attachment side while floor and
        // ceiling are both solid. Until its opposite side is vacant and free of collidable
        // entities, the shell cannot open and the dismounted shulker may teleport away.
        var shellSpace=new AABB(stop).minmax(new AABB(opening)).deflate(1.0E-6);
        return landingGeometry(c.level.isEmptyBlock(stop) && c.level.getFluidState(stop).isEmpty(),
            c.level.getBlockState(stop.below()).is(Blocks.SMOOTH_STONE),
            c.level.getBlockState(stop.above()).isFaceSturdy(c.level,stop.above(),Direction.DOWN)
                && c.level.getFluidState(stop.above()).isEmpty(),
            c.level.getBlockState(support).is(Blocks.SMOOTH_STONE),
            c.level.isEmptyBlock(opening) && c.level.getFluidState(opening).isEmpty(),
            c.level.noCollision(seed,shellSpace));
    }

    private static boolean nearbyThreat(Minecraft c, Minecart cart, Shulker seed) {
        var zone=c.player.getBoundingBox().minmax(cart.getBoundingBox()).inflate(9);
        return c.level.getEntities(c.player,zone,e->e!=seed && e.isAlive()).stream().anyMatch(e->
            e instanceof ShulkerBullet && (e.distanceTo(c.player)<8 || e.distanceTo(cart)<8)
            || e instanceof Enemy && (e.distanceTo(c.player)<5 || e.distanceTo(cart)<3)
                && c.player.hasLineOfSight(e));
    }

    void tick(Minecraft c, boolean enabled, CaptureTargetProtection protection) {
        if (!enabled || c.player==null || c.level==null || c.gameMode==null) {
            resetStability();
            return;
        }
        if (stableLevel!=c.level) resetStability();
        long now=System.currentTimeMillis();
        if (now<nextRead) return;
        nextRead=now+100;
        Path root=c.gameDirectory.toPath().resolve("config/twob2tkit/automation");
        Path file=root.resolve("shulker-cart-unload.json");
        if (!Files.isRegularFile(file)) return;
        String id=""; Path claim=null;
        try {
            if (Files.size(file)>4096) return;
            var r=JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            id=text(r,"id");
            if (id.equals(last)) return;
            if (!id.matches("[A-Za-z0-9_-]{1,96}") || integer(r,"protocol")!=2)
                throw new IllegalArgumentException("Invalid shulker cart unload protocol");
            UUID cartId=UUID.fromString(text(r,"cart_uuid")),seedId=UUID.fromString(text(r,"shulker_uuid"));
            claim=root.resolve("shulker-cart-unload-claim-"+cartId+".json");
            if (Files.exists(claim)) throw new IllegalStateException("A prior attack on this cart was already reserved");
            var host=JsonParser.parseString(Files.readString(root.resolve("status.json"))).getAsJsonObject();
            var owner=host.getAsJsonObject("supervision_lease");
            String world=text(r,"world_session"),lease=text(r,"lease_id"),task=text(r,"task_session");
            long revision=integer(r,"control_revision");
            if (owner==null || !"materials".equals(text(owner,"kind")) || !lease.equals(text(owner,"id"))
                    || !task.equals(text(owner,"job_session")) || !world.equals(text(owner,"world_session"))
                    || !world.equals(text(host,"world_session")) || revision!=integer(host,"control_revision")
                    || revision!=integer(owner,"revision") || !text(r,"player_uuid").equals(c.player.getUUID().toString())
                    || !text(r,"server").equals(text(host,"server")) || !text(r,"dimension").equals(c.level.dimension().identifier().toString())
                    || integer(r,"input_serial")!=integer(host.getAsJsonObject("game_interaction"),"interaction_serial")
                    || c.gameMode.getPlayerMode()!=GameType.SURVIVAL || "running".equals(text(host,"phase"))
                    || !flag(host,"guard_armed") || !flag(host,"guard_pve_only") || flag(host,"guard_busy")
                    || flag(host,"manual_movement") || flag(host,"navigating") || flag(host,"health_recovery_hold")
                    || flag(host.getAsJsonObject("safety_hold"),"active")
                    || !fresh(now,integer(r,"issued_at"),integer(r,"expires_at"),integer(host,"time")))
                throw new IllegalStateException("Current idle guarded material owner required");
            var wall=horizontalWall(r);
            var xyz=r.getAsJsonArray("stop");
            if (xyz.size()!=3) throw new IllegalArgumentException("Expected integer stop [x,y,z]");
            var stop=new BlockPos(xyz.get(0).getAsBigDecimal().intValueExact(),xyz.get(1).getAsBigDecimal().intValueExact(),xyz.get(2).getAsBigDecimal().intValueExact());
            var vehicle=c.level.getEntity(Math.toIntExact(integer(r,"entity_id")));
            if (!(vehicle instanceof Minecart cart) || !cart.getUUID().equals(cartId) || !cart.isAlive()
                    || cart.isRemoved() || cart.hasCustomName() || cart.isPassenger() || cart.isInWater() || cart.isOnFire()
                    || cart.getPassengers().size()!=1 || !(cart.getFirstPassenger() instanceof Shulker seed)
                    || !seedId.equals(seed.getUUID()) || seed.getVehicle()!=cart || !seed.isAlive() || seed.isOnFire()
                    || !protection.protectsTransportSeed(seed,world,lease,task))
                throw new IllegalStateException("Stopped ordinary minecart with its exact protected live seed required");
            var axe=c.player.getMainHandItem();
            if (c.gui.screen()!=null || c.player.containerMenu!=c.player.inventoryMenu
                    || !c.player.containerMenu.getCarried().isEmpty() || c.player.isUsingItem() || c.player.hurtTime!=0
                    || c.player.isInWater() || c.player.isOnFire() || c.player.getHealth()<19 || c.player.getFoodData().getFoodLevel()<16
                    || c.options.keyAttack.isDown() || c.options.keyUse.isDown()
                    || BorerAreaRunner.physicalMovementHeld(c,c.options.keyUp,c.options.keyDown,c.options.keyLeft,c.options.keyRight,
                        c.options.keyJump,c.options.keyShift,c.options.keyAttack,c.options.keyUse)
                    || !(axe.is(Items.DIAMOND_AXE)||axe.is(Items.NETHERITE_AXE)) || axe.getMaxDamage()-axe.getDamageValue()<=32
                    || c.player.getAttributeValue(Attributes.ATTACK_DAMAGE)<=5 || c.player.getAttackStrengthScale(0)<.99F
                    || !cart.onGround() || !settled(cart.position(),cart.getDeltaMovement(),seed.position(),stop)
                    || !safeLanding(c,stop,wall,seed) || nearbyThreat(c,cart,seed))
                throw new IllegalStateException("Unload stance, axe, cart stop, support, ceiling or hostile clearance changed");
            var aim=aim(c,cart,seed);
            if (aim==null) throw new IllegalStateException("No reachable clear ray to the exposed lower cart body");
            if (!id.equals(stableRequest) || stablePosition==null || stablePosition.distanceToSqr(cart.position())>.0001) {
                stableRequest=id;stableLevel=c.level;stablePosition=cart.position();stableSince=now;return;
            }
            if (now-stableSince<150) return;
            // An interrupted write or an unknown packet outcome must never cause a second hit.
            Files.writeString(claim,r.toString(),StandardOpenOption.CREATE_NEW);
            last=id;
            resetStability();
            RotationAim.apply(c.player,RotationAim.lookAt(c.player,aim));
            protection.attackTransportCart(c,cart,seed);
            c.player.swing(InteractionHand.MAIN_HAND);
            publish(root,id,"attack_sent","Verify cart removal and the same living unmounted seed independently",now);
        } catch (Exception error) {
            resetStability();
            if (!id.isEmpty()) {
                last=id;
                String detail=error.getMessage()==null || error.getMessage().isBlank()
                    ? error.getClass().getSimpleName() : error.getMessage();
                publish(root,id,claim!=null && Files.exists(claim)?"retained_attempt":"rejected_preflight",detail,now);
            }
        }
    }

    private static void publish(Path root,String id,String phase,String detail,long now) {
        var out=new JsonObject();
        out.addProperty("protocol",2);out.addProperty("runtime_version",EngineBuildVersion.VALUE);
        out.addProperty("id",id);out.addProperty("time",now);out.addProperty("phase",phase);
        out.addProperty("detail",detail);out.addProperty("dismount_verified",false);
        var tmp=root.resolve("shulker-cart-unload-state.json.writing");
        try {
            Files.writeString(tmp,out.toString());
            Files.move(tmp,root.resolve("shulker-cart-unload-state.json"),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        } catch (java.io.IOException ignored) { /* The durable claim remains authoritative. */ }
    }
}
