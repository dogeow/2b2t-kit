package dev.twob2tkit.automation;

import dev.twob2tkit.KitKeys;
import dev.twob2tkit.MeteorModules;
import dev.twob2tkit.combat.EmergencyExit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Short normal walking routes from a fixed AFK position. Vanilla picks the items up. */
public final class NearbyPickup {
    private static final double RADIUS = 4;
    private static final double REACH = .65;
    private final List<KeyMapping> held = new ArrayList<>(2);
    private final Map<UUID, Integer> skipped = new HashMap<>();
    private ClientLevel level;
    private Vec3 anchor;
    private UUID target;
    private int targetSince;
    private boolean stringOnly;
    private String status = "已停止";

    public boolean isActive() { return anchor != null; }
    public String status() { return status; }

    public boolean start(Minecraft c, boolean stringOnly) {
        if (!ready(c) || !c.player.onGround() || !safePath(c, c.player.position(), c.player.position())) {
            status = "请站在干燥平地上，关闭飞行并停止其它移动任务";
            return false;
        }
        this.level = c.level;
        this.anchor = c.player.position();
        this.stringOnly = stringOnly;
        status = "等待附近掉落物";
        return true;
    }

    public void release(Minecraft c) {
        for (var key : held) key.setDown(c.gui.screen() == null && c.isWindowActive() && KitKeys.isPhysicallyDown(c, key));
        held.clear();
    }

    public void stop(Minecraft c, String reason) {
        release(c);
        if (anchor != null) status = reason;
        anchor = null;
        level = null;
        target = null;
        skipped.clear();
    }

    public void tick(Minecraft c) {
        if (anchor == null) return;
        if (c.level != level || !ready(c) || KitKeys.manualMovementDown(c)
                || !c.player.onGround() || horizontal(c.player.position(), anchor) > RADIUS + .35) {
            stop(c, "已停止拾取，移动控制已释放");
            return;
        }
        Vec3 feet = c.player.position();
        int tick = c.player.tickCount;
        skipped.values().removeIf(until -> until <= tick);
        ItemEntity closest = null;
        Vec3 destination = null;
        double best = Double.POSITIVE_INFINITY;
        for (var entity : c.level.getEntities(c.player, new AABB(anchor, anchor).inflate(RADIUS, 1, RADIUS),
                e -> e instanceof ItemEntity && e.isAlive())) {
            var item = (ItemEntity) entity;
            if (skipped.containsKey(item.getUUID()) || item.hasPickUpDelay() || !fits(c, item.getItem())) continue;
            Vec3 pos = new Vec3(item.getX(), anchor.y, item.getZ());
            if (horizontal(anchor, pos) > RADIUS || Math.abs(anchor.y - item.getY()) > .6) continue;
            double distance = horizontal(feet, pos);
            if (distance >= best) continue;
            Vec3 goal = distance <= REACH ? feet : feet.add(pos.subtract(feet).normalize().scale(distance - REACH + .1));
            goal = new Vec3(goal.x, anchor.y, goal.z);
            if (!safePath(c, feet, goal)) continue;
            best = distance;
            closest = item;
            destination = goal;
        }
        if (closest == null) {
            target = null;
            if (horizontal(feet, anchor) > .25) {
                status = "返回挂机点";
                if (!walk(c, feet, anchor)) stop(c, "已停止：返回路线受阻");
            } else {
                status = "等待附近掉落物";
            }
            return;
        }
        if (!closest.getUUID().equals(target)) {
            target = closest.getUUID();
            targetSince = tick;
        }
        if (tick - targetSince >= 50) {
            skipped.put(target, tick + 60);
            target = null;
            return;
        }
        status = best <= REACH ? "等待服务端拾取" : "走向掉落物";
        if (best > REACH && !walk(c, feet, destination)) {
            skipped.put(target, tick + 60);
            target = null;
        }
    }

    private boolean fits(Minecraft c, ItemStack stack) {
        if (stack.isEmpty() || stringOnly && !stack.is(Items.STRING)) return false;
        for (int i = 0; i < 36; i++) {
            var slot = c.player.getInventory().getItem(i);
            if (slot.isEmpty() || ItemStack.isSameItemSameComponents(slot, stack) && slot.getCount() < slot.getMaxStackSize())
                return true;
        }
        return false;
    }

    private static boolean ready(Minecraft c) {
        return c.player != null && c.level != null && !c.player.isDeadOrDying()
                && c.player.getHealth() >= 18 && c.player.getFoodData().getFoodLevel() >= 16
                && !c.player.isInWater() && !c.player.isOnFire() && !c.player.isPassenger()
                && !c.player.isFallFlying() && !c.player.getAbilities().flying
                && !MeteorModules.isActive(MeteorModules.FLIGHT)
                && !EmergencyExit.held(c) && !AutomationBridge.localPickupBlocked();
    }

    static double horizontal(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }

    private boolean walk(Minecraft c, Vec3 feet, Vec3 goal) {
        if (!safePath(c, feet, goal)) return false;
        var velocity = c.player.getDeltaMovement();
        Vec3 drift = new Vec3(velocity.x, 0, velocity.z).scale(2);
        if (velocity.horizontalDistance() > .35 || !safePath(c, feet, feet.add(drift))) return false;
        var delta = goal.subtract(feet);
        double yaw = Math.toRadians(c.player.getYRot());
        double forward = -Math.sin(yaw)*delta.x + Math.cos(yaw)*delta.z;
        double left = Math.cos(yaw)*delta.x + Math.sin(yaw)*delta.z;
        // Use a direction key relative to the current camera, so aim stays with the player or Meteor.
        int f = Math.abs(forward) >= Math.abs(left)*.42 ? (forward > 0 ? 1 : -1) : 0;
        int l = Math.abs(left) >= Math.abs(forward)*.42 ? (left > 0 ? 1 : -1) : 0;
        double length = Math.hypot(f,l);
        if (length==0) return true;
        var next = feet.add((Math.cos(yaw)*l-Math.sin(yaw)*f)*.45/length, 0,
                            (Math.sin(yaw)*l+Math.cos(yaw)*f)*.45/length);
        if (horizontal(next,anchor)>RADIUS+.15 || !safePath(c,feet,next)) return false;
        if (f != 0) hold(f > 0 ? c.options.keyUp : c.options.keyDown);
        if (l != 0) hold(l > 0 ? c.options.keyLeft : c.options.keyRight);
        return true;
    }

    private void hold(KeyMapping key) {
        held.add(key);
        key.setDown(true);
    }

    private static boolean safePath(Minecraft c, Vec3 from, Vec3 to) {
        if (Math.abs(from.y - Math.rint(from.y)) > .07 || Math.abs(to.y-from.y) > .1) return false;
        int steps=Math.max(1, (int)Math.ceil(horizontal(from,to)/.2));
        for (int i=0;i<=steps;i++) {
            var p=from.lerp(to,(double)i/steps);
            var body=c.player.getBoundingBox().move(p.subtract(from)).deflate(.015);
            if (!c.level.getWorldBorder().isWithinBounds(BlockPos.containing(p)) || !c.level.noCollision(c.player,body)) return false;
            int floorY=(int)Math.rint(p.y)-1;
            for (int x=(int)Math.floor(body.minX);x<=Math.floor(body.maxX);x++) {
                for (int z=(int)Math.floor(body.minZ);z<=Math.floor(body.maxZ);z++) {
                    var floor=new BlockPos(x,floorY,z);
                    if (!c.level.hasChunkAt(floor)) return false;
                    var support=c.level.getBlockState(floor);
                    if (!support.isFaceSturdy(c.level,floor,Direction.UP) || !support.getFluidState().isEmpty()
                            || support.is(Blocks.MAGMA_BLOCK) || support.is(Blocks.CAMPFIRE) || support.is(Blocks.SOUL_CAMPFIRE)) return false;
                    for (int y=floorY+1;y<=Math.floor(body.maxY);y++) {
                        var state=c.level.getBlockState(new BlockPos(x,y,z));
                        if (!state.getFluidState().isEmpty() || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                                || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.COBWEB) || state.is(Blocks.SWEET_BERRY_BUSH)
                                || state.is(Blocks.WITHER_ROSE)) return false;
                    }
                }
            }
        }
        return true;
    }
}
