package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import dev.twob2tkit.builder.LitematicaAccess;
import dev.twob2tkit.runtime.engine.LoadedServerChunkEvidence;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import java.util.Arrays;
import java.util.Set;

/** Opt-in completion of our own new blank sign editor through vanilla onClose, never keyboard input. */
final class OwnedBlankSignEditor {
    private record Intent(Object level,Object connection,String request,String task,long revision,
                          BlockPos target,BlockState expected,Item item,int beforeCount,long inputSerial,long expires,
                          boolean direct) {}
    private static Intent intent;
    private static boolean directAccepted;
    private static int closed;
    private OwnedBlankSignEditor() {}
    static boolean policy(boolean optedIn,boolean sameOwner,boolean sameWorld,boolean sameBatch,
                          boolean inputQuiet,boolean exactTarget,boolean exactPlacement,
                          boolean inventoryDelta,boolean emptyTransient,String[] lines,long remaining) {
        if(!optedIn||!sameOwner||!sameWorld||!sameBatch||!inputQuiet||!exactTarget
                ||!exactPlacement||!inventoryDelta||!emptyTransient||remaining<=0||remaining>30_000
                ||lines==null||lines.length!=4)return false;
        for(String line:lines)if(!"".equals(line))return false;
        return true;
    }
    static void clear(){intent=null;directAccepted=false;}
    static boolean directRequested(JsonObject request) {
        if(!request.has("projected_blank_sign_place"))return false;
        var value=request.get("projected_blank_sign_place");
        if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("Blank sign placement flag must be boolean");
        return value.getAsBoolean();
    }
    static Item supportedItem(BlockState expected) {
        if (expected.is(Blocks.SPRUCE_WALL_SIGN)) return Items.SPRUCE_SIGN;
        if (expected.is(Blocks.PALE_OAK_WALL_SIGN)) return Items.PALE_OAK_SIGN;
        if (expected.is(Blocks.BIRCH_SIGN) || expected.is(Blocks.BIRCH_WALL_SIGN)) return Items.BIRCH_SIGN;
        return null;
    }
    static boolean acceptsSupportFace(BlockState expected,Direction face) {
        return supportedItem(expected)!=null&&(expected.is(Blocks.BIRCH_SIGN)
            ?face==Direction.UP:face.getAxis().isHorizontal());
    }
    static boolean containerSupport(BlockState support) {
        return support.is(Blocks.CHEST) || support.is(Blocks.DROPPER) || support.is(Blocks.DISPENSER);
    }
    private static int count(Minecraft c,Item item){
        int n=0;for(int i=0;i<36;i++){var s=c.player.getInventory().getItem(i);if(s.is(item))n+=s.getCount();}return n;
    }
    static void arm(Minecraft c,JsonObject request,Set<BlockPos> targets,long revision) {
        clear();
        if(!request.has("close_owned_blank_sign")||!request.get("close_owned_blank_sign").getAsBoolean())return;
        if(c.player==null||c.level==null||c.gui.screen()!=null||targets.size()!=1)
            throw new IllegalStateException("Blank sign editor recovery requires one owned new sign target");
        BlockPos pos=targets.iterator().next();
        Object model=dev.twob2tkit.builder.LitematicaAccess.schematicWorld();
        if(!(model instanceof BlockGetter schematic)||!c.level.getBlockState(pos).isAir())
            throw new IllegalStateException("Blank sign editor recovery requires an empty original sign cell");
        var expected=schematic.getBlockState(pos);
        var item=supportedItem(expected);
        int before=item==null?0:count(c,item);
        if(before<1)throw new IllegalStateException("Blank sign editor recovery requires the exact original sign item");
        intent=new Intent(c.level,c.getConnection(),request.get("id").getAsString(),
            request.get("task_session").getAsString(),revision,pos.immutable(),expected,item,before,GameInteractionClock.serial(),System.currentTimeMillis()+30_000,false);
    }
    private static boolean blank(SignBlockEntity sign) {
        return Arrays.stream(sign.getFrontText().getMessages(false)).allMatch(line->line.getString().isEmpty())
            &&Arrays.stream(sign.getBackText().getMessages(false)).allMatch(line->line.getString().isEmpty())
            &&Arrays.stream(sign.getFrontText().getMessages(true)).allMatch(line->line.getString().isEmpty())
            &&Arrays.stream(sign.getBackText().getMessages(true)).allMatch(line->line.getString().isEmpty());
    }
    private static boolean loaded(Minecraft c,BlockPos pos) {
        return LoadedServerChunkEvidence.isServerChunk(c.level,c.level.getChunkSource().getChunk(
            pos.getX()>>4,pos.getZ()>>4,ChunkStatus.FULL,false));
    }
    static void armDirect(Minecraft c,JsonObject request,BlockHitResult hit,long revision,boolean owned,Set<BlockPos> targets) {
        clear();
        var target=ProjectedSourceColumnGuard.point(request.get("place_pos"));
        var anchor=hit.getBlockPos();
        var selection=LitematicaAccess.lockedBuildSelection();
        var model=LitematicaAccess.schematicWorld();
        if(!owned||c.player==null||c.level==null||c.gui.screen()!=null||c.player.getHealth()<19
                ||c.player.isInWater()||c.player.isInLava()||c.player.isOnFire()||c.player.hasInfiniteMaterials()
                ||c.player.containerMenu!=c.player.inventoryMenu||!c.player.containerMenu.getCarried().isEmpty()
                ||c.options.keyUse.isDown()||c.player.isUsingItem()||dev.twob2tkit.KitClient.forceSneakForPlacement()
                ||!targets.equals(Set.of(target))
                ||!anchor.relative(hit.getDirection()).equals(target)
                ||model==null||!selection.key().equals(ProjectionLoadPolicy.text(request,"placement_key",8192))
                ||!selection.contains(target)||!LitematicaAccess.inVisibleLayer(target)||!LitematicaAccess.loadingReason(selection).isEmpty()
                ||!loaded(c,target)||!loaded(c,anchor)||!c.level.getBlockState(target).isAir()
                ||c.level.getBlockEntity(target)!=null||c.player.getBoundingBox().intersects(new AABB(target))
                ||!c.level.getEntities(c.player,new AABB(target),e->e instanceof LivingEntity&&e.isAlive()).isEmpty())
            throw new IllegalStateException("Blank sign placement requires one dry visible original cell and guarded owner");
        var support=c.level.getBlockState(anchor);
        var entity=c.level.getBlockEntity(anchor);
        if(!support.equals(model.getBlockState(anchor))||!support.getFluidState().isEmpty()
                ||!(entity==null&&support.isCollisionShapeFullBlock(c.level,anchor)
                    ||entity instanceof SignBlockEntity sign&&supportedItem(support)!=null&&blank(sign)
                    ||entity!=null&&containerSupport(support)))
            throw new IllegalStateException("Blank sign needs its original solid, blank sign, or supported container anchor");
        var expected=model.getBlockState(target);
        var item=supportedItem(expected);
        if(!acceptsSupportFace(expected,hit.getDirection())||!c.player.getMainHandItem().is(item)||!expected.getFluidState().isEmpty()
                ||!(model.getBlockEntity(target) instanceof SignBlockEntity sign)||!blank(sign))
            throw new IllegalStateException("Original projected sign text and exact held item must be blank and verified");
        var context=new BlockPlaceContext(c.player,InteractionHand.MAIN_HAND,c.player.getMainHandItem(),hit);
        if(!context.getClickedPos().equals(target)||!expected.equals(expected.getBlock().getStateForPlacement(context)))
            throw new IllegalStateException("Normal placement prediction differs from the original blank sign");
        intent=new Intent(c.level,c.getConnection(),request.get("id").getAsString(),request.get("task_session").getAsString(),
            revision,target.immutable(),expected,item,count(c,item),GameInteractionClock.serial(),System.currentTimeMillis()+12_000,true);
    }
    static InteractionResult placeDirect(Minecraft c,BlockHitResult hit) {
        if(intent==null||!intent.direct)throw new IllegalStateException("Direct sign placement was not armed");
        var old=c.player.input.keyPresses;
        boolean sneak=c.level.getBlockEntity(hit.getBlockPos()) instanceof SignBlockEntity
            ||containerSupport(c.level.getBlockState(hit.getBlockPos()));
        try {
            if(sneak){
                dev.twob2tkit.KitClient.setForceSneakForPlacement(true);
                c.player.input.keyPresses=new net.minecraft.world.entity.player.Input(old.forward(),old.backward(),old.left(),old.right(),old.jump(),true,old.sprint());
                c.player.connection.send(new net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(c.player.input.keyPresses));
            }
            var result=c.gameMode.useItemOn(c.player,InteractionHand.MAIN_HAND,hit);
            directAccepted=result.consumesAction();
            return result;
        } finally {
            if(sneak){
                dev.twob2tkit.KitClient.setForceSneakForPlacement(false);
                c.player.input.keyPresses=old;
                c.player.connection.send(new net.minecraft.network.protocol.game.ServerboundPlayerInputPacket(old));
            }
        }
    }
    static boolean closeIfOwned(Minecraft c,JsonObject active,long revision,boolean currentOwner,boolean currentBatch,Set<BlockPos> currentTargets) {
        Intent i=intent;if(i==null)return false;
        boolean same=active!=null&&active.has("id")&&active.has("task_session")
            &&i.request.equals(active.get("id").getAsString())&&i.task.equals(active.get("task_session").getAsString())&&i.revision==revision;
        if(!same||GameInteractionClock.serial()!=i.inputSerial||c.level!=i.level||c.getConnection()!=i.connection||System.currentTimeMillis()>=i.expires){clear();return false;}
        if(!(c.gui.screen() instanceof AbstractSignEditScreen screen)||c.player==null)return false;
        try {
            var signField=AbstractSignEditScreen.class.getDeclaredField("sign");signField.setAccessible(true);
            var linesField=AbstractSignEditScreen.class.getDeclaredField("messages");linesField.setAccessible(true);
            Object sign=signField.get(screen);String[] lines=(String[])linesField.get(screen);
            JsonObject proposal=ProfessionalPrinter.status().getAsJsonObject("last_proposal");
            boolean printerPlaced=proposal!=null&&proposal.has("target")&&proposal.has("final_target")&&proposal.has("hand")
                &&proposal.has("interaction_seen")&&proposal.get("interaction_seen").getAsBoolean()
                &&i.target.toShortString().equals(proposal.get("target").getAsString())
                &&i.expected.toString().equals(proposal.get("final_target").getAsString())
                &&BuiltInRegistries.ITEM.getKey(i.item).toString().equals(proposal.get("hand").getAsString());
            boolean placed=(i.direct?directAccepted:printerPlaced)&&c.level.getBlockState(i.target).equals(i.expected);
            boolean empty=c.player.containerMenu==c.player.inventoryMenu&&c.player.containerMenu.getCarried().isEmpty();
            for(int slot=0;slot<5;slot++)empty&=!c.player.inventoryMenu.getSlot(slot).hasItem();
            if(!policy(i.direct?directRequested(active):active.has("close_owned_blank_sign")&&active.get("close_owned_blank_sign").getAsBoolean(),
                same&&currentOwner,c.level==i.level&&c.getConnection()==i.connection,currentBatch&&currentTargets.equals(Set.of(i.target)),
                GameInteractionClock.idleMillis(System.currentTimeMillis())>=5_000&&!dev.twob2tkit.KitKeys.manualMovementDown(c),
                sign instanceof SignBlockEntity entity&&entity.getBlockPos().equals(i.target),placed,
                count(c,i.item)==i.beforeCount-1,empty,lines,i.expires-System.currentTimeMillis()))return false;
            // Consume before the normal screen callback; no retry if its outcome is uncertain.
            clear();screen.onClose();closed++;return true;
        }catch(ReflectiveOperationException|RuntimeException unavailable){clear();return false;}
    }
    static JsonObject snapshot(){var out=new JsonObject();out.addProperty("armed",intent!=null);out.addProperty("closed",closed);return out;}
}
