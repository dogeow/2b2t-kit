package dev.twob2tkit.runtime.engine;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShulkerCartUnloadTest {
    @Test void exactStoppedCartKeepsPassengerInRequestedVoxel() {
        var stop=new BlockPos(8155,70,-60467);
        var cart=new Vec3(8155.5,70,-60466.51);
        var passenger=cart.add(0,.1875,0);
        assertTrue(ShulkerCartUnload.settled(cart,Vec3.ZERO,passenger,stop));
        assertFalse(ShulkerCartUnload.settled(cart,new Vec3(0,0,.08),passenger,stop));
        assertFalse(ShulkerCartUnload.settled(cart.add(.4,0,0),Vec3.ZERO,passenger,stop));
        assertFalse(ShulkerCartUnload.settled(cart,Vec3.ZERO,passenger.add(0,1,0),stop));
    }

    @Test void cartRayMayOnlyTouchExposedLowerBody() {
        var cart=new AABB(0,0,0,1,.7,1);
        var seed=new AABB(-.01,.18,-.01,1.01,1.18,1.01);
        var near=new Vec3(.5,.09,-1);
        var top=new Vec3(.5,1.6,-1);
        var aim=new Vec3(.5,.09,.1);
        assertTrue(ShulkerCartUnload.clearRay(near,aim,cart,List.of(seed),3));
        assertFalse(ShulkerCartUnload.clearRay(top,aim,cart,List.of(seed),3));
        assertFalse(ShulkerCartUnload.clearRay(near,new Vec3(.5,.5,.5),cart,List.of(),3));
        assertFalse(ShulkerCartUnload.clearRay(near,aim,cart,List.of(new AABB(0,0,-.5,1,.5,-.3)),3));
        assertFalse(ShulkerCartUnload.clearRay(new Vec3(.5,.09,-5),aim,cart,List.of(),3));
    }

    @Test void conflictingFloorAndCeilingNeedAnImmediateSideAttachmentWithOpenShellSpace() {
        assertTrue(ShulkerCartUnload.landingGeometry(true,true,true,true,true,true));
        assertFalse(ShulkerCartUnload.landingGeometry(true,true,true,false,true,true));
        assertFalse(ShulkerCartUnload.landingGeometry(true,true,true,true,false,true));
        assertFalse(ShulkerCartUnload.landingGeometry(true,true,true,true,true,false));
        assertFalse(ShulkerCartUnload.landingGeometry(false,true,true,true,true,true));
        assertFalse(ShulkerCartUnload.landingGeometry(true,false,true,true,true,true));
        assertFalse(ShulkerCartUnload.landingGeometry(true,true,false,true,true,true));
    }

    @Test void temporaryWallRequiresHorizontalDirectionString() {
        for (var dir : List.of(Direction.WEST,Direction.EAST,Direction.NORTH,Direction.SOUTH)) {
            var r=new JsonObject();
            r.addProperty("temporary_wall",dir.getName());
            assertEquals(dir,ShulkerCartUnload.horizontalWall(r));
        }
        assertThrows(IllegalArgumentException.class,()->ShulkerCartUnload.horizontalWall(new JsonObject()));
        var nullWall=new JsonObject(); nullWall.add("temporary_wall",JsonNull.INSTANCE);
        assertThrows(IllegalArgumentException.class,()->ShulkerCartUnload.horizontalWall(nullWall));
        var numericWall=new JsonObject(); numericWall.addProperty("temporary_wall",1);
        assertThrows(IllegalArgumentException.class,()->ShulkerCartUnload.horizontalWall(numericWall));
        for (var bad : List.of("up","down","","invalid")) {
            var r=new JsonObject();
            r.addProperty("temporary_wall",bad);
            assertThrows(IllegalArgumentException.class,()->ShulkerCartUnload.horizontalWall(r));
        }
    }

    @Test void unloadRequestRemainsFreshAcrossItsBoundedFiveSecondTtl() {
        assertTrue(ShulkerCartUnload.fresh(2500,1000,6000,2400));
        assertTrue(ShulkerCartUnload.fresh(5999,1000,6000,5900));
        assertFalse(ShulkerCartUnload.fresh(6000,1000,6000,5900));
        assertFalse(ShulkerCartUnload.fresh(999,1000,6000,900));
        assertFalse(ShulkerCartUnload.fresh(2500,1000,6001,2400));
        assertFalse(ShulkerCartUnload.fresh(2500,1000,6000,1499));
    }

    @Test void lowHealthShulkerProtectionRequiresExplicitTransportPurposeAndExactUuid() {
        var id=UUID.randomUUID();
        var scope=new CaptureTargetPolicy.Scope("w","l","t",1,"p",id,"minecraft:shulker",0,5000);
        assertTrue(CaptureTargetPolicy.admissionHealth("minecraft:shulker","shulker_transport",3.76f));
        assertFalse(CaptureTargetPolicy.admissionHealth("minecraft:shulker","",3.76f));
        assertFalse(CaptureTargetPolicy.admissionHealth("minecraft:shulker","shulker_transport",0));
        assertFalse(CaptureTargetPolicy.admissionHealth("minecraft:zombie","shulker_transport",3.76f));
        assertTrue(CaptureTargetPolicy.subject(scope,id,"minecraft:shulker",true,false,3.76f,false,"",2));
        assertFalse(CaptureTargetPolicy.subject(scope,UUID.randomUUID(),"minecraft:shulker",true,false,3.76f,false,"",2));
    }
}
