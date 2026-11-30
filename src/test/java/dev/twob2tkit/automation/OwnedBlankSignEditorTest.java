package dev.twob2tkit.automation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class OwnedBlankSignEditorTest {
    @Test void directPlacementRequiresBooleanOptIn() {
        var request=new com.google.gson.JsonObject();
        assertFalse(OwnedBlankSignEditor.directRequested(request));
        request.addProperty("projected_blank_sign_place",true);
        assertTrue(OwnedBlankSignEditor.directRequested(request));
        request.addProperty("projected_blank_sign_place","true");
        assertThrows(IllegalArgumentException.class,()->OwnedBlankSignEditor.directRequested(request));
    }
    @Test void theOrdinaryInteractionArmsBeforeDispatchingTheDirectSign()throws Exception {
        var node=new org.objectweb.asm.tree.ClassNode();
        try(var in=getClass().getResourceAsStream("AutomationBridge.class")){
            assertNotNull(in);
            new org.objectweb.asm.ClassReader(in).accept(node,0);
        }
        assertTrue(node.methods.stream().anyMatch(method->{
            boolean armed=false;
            for(var instruction:method.instructions){
                if(instruction instanceof org.objectweb.asm.tree.MethodInsnNode call&&call.owner.endsWith("OwnedBlankSignEditor")){
                    if(call.name.equals("armDirect"))armed=true;
                    if(call.name.equals("placeDirect"))return armed;
                }
            }
            return false;
        }));
    }
    @Test void recoversOnlyTheExactSupportedSignMaterialAndAttachment() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var spruce = net.minecraft.world.level.block.Blocks.SPRUCE_WALL_SIGN.defaultBlockState();
        var paleOak = net.minecraft.world.level.block.Blocks.PALE_OAK_WALL_SIGN.defaultBlockState();
        assertSame(net.minecraft.world.item.Items.SPRUCE_SIGN, OwnedBlankSignEditor.supportedItem(spruce));
        assertSame(net.minecraft.world.item.Items.PALE_OAK_SIGN, OwnedBlankSignEditor.supportedItem(paleOak));
        assertNull(OwnedBlankSignEditor.supportedItem(net.minecraft.world.level.block.Blocks.PALE_OAK_SIGN.defaultBlockState()));
        var birchStanding = net.minecraft.world.level.block.Blocks.BIRCH_SIGN.defaultBlockState();
        var birchWall = net.minecraft.world.level.block.Blocks.BIRCH_WALL_SIGN.defaultBlockState();
        assertSame(net.minecraft.world.item.Items.BIRCH_SIGN, OwnedBlankSignEditor.supportedItem(birchStanding));
        assertSame(net.minecraft.world.item.Items.BIRCH_SIGN, OwnedBlankSignEditor.supportedItem(birchWall));
        for(var face : net.minecraft.core.Direction.values()) {
            assertEquals(face==net.minecraft.core.Direction.UP,OwnedBlankSignEditor.acceptsSupportFace(birchStanding,face));
            assertEquals(face.getAxis().isHorizontal(),OwnedBlankSignEditor.acceptsSupportFace(birchWall,face));
        }
    }
    @Test void onlySupportedSchematicContainersAllowSneakingAgainstTheirFace() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        for(var block : new net.minecraft.world.level.block.Block[]{
                net.minecraft.world.level.block.Blocks.CHEST,
                net.minecraft.world.level.block.Blocks.DROPPER,
                net.minecraft.world.level.block.Blocks.DISPENSER}) {
            assertTrue(OwnedBlankSignEditor.containerSupport(block.defaultBlockState()));
        }
        for(var block : new net.minecraft.world.level.block.Block[]{
                net.minecraft.world.level.block.Blocks.ENDER_CHEST,
                net.minecraft.world.level.block.Blocks.BARREL,
                net.minecraft.world.level.block.Blocks.HOPPER,
                net.minecraft.world.level.block.Blocks.SMOOTH_STONE}) {
            assertFalse(OwnedBlankSignEditor.containerSupport(block.defaultBlockState()));
        }
    }
    private boolean allowed(boolean[] gates,String[] lines,long remaining){return OwnedBlankSignEditor.policy(gates[0],gates[1],gates[2],gates[3],gates[4],gates[5],gates[6],gates[7],gates[8],lines,remaining);}
    private boolean[] good(){return new boolean[]{true,true,true,true,true,true,true,true,true};}
    @Test void exactOwnedNewBlankEditorMayCloseWithinBoundedLifetime(){assertTrue(allowed(good(),new String[]{"","","",""},30_000));assertTrue(allowed(good(),new String[]{"","","",""},1));}
    @Test void everyOwnershipWorldBatchInputPlacementAndInventoryGateIsRequired(){for(int j=0;j<9;j++){var gates=good();gates[j]=false;assertFalse(allowed(gates,new String[]{"","","",""},100),"gate"+j);}}
    @Test void anyDraftIncludingSpacesNullAndMalformedLinesIsPreserved(){for(String value:new String[]{"draft"," ","\t",null})for(int j=0;j<4;j++){var lines=new String[]{"","","",""};lines[j]=value;assertFalse(allowed(good(),lines,100));}assertFalse(allowed(good(),null,100));assertFalse(allowed(good(),new String[]{"","",""},100));}
    @Test void expiredOrInvalidLifetimeNeverCloses(){for(long n:new long[]{0,-1,30_001,Long.MAX_VALUE})assertFalse(allowed(good(),new String[]{"","","",""},n));}
    @Test void currentMinecraftFieldsAndNormalCloseCallbackExist()throws Exception{var type=Class.forName("net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen",false,getClass().getClassLoader());assertEquals(String[].class,type.getDeclaredField("messages").getType());assertEquals("net.minecraft.world.level.block.entity.SignBlockEntity",type.getDeclaredField("sign").getType().getName());assertNotNull(type.getMethod("onClose"));}
    @Test void hostHooksRecoveryBeforeInterfacePauseAndOnlyArmsOnOwnedPrinterStart()throws Exception{
        var node=new org.objectweb.asm.tree.ClassNode();try(var in=getClass().getResourceAsStream("AutomationBridge.class")){assertNotNull(in);new org.objectweb.asm.ClassReader(in).accept(node,0);}boolean before=false,arm=false,clear=false;
        for(var m:node.methods){int hook=-1,pause=-1,k=0;for(var ins:m.instructions){if(ins instanceof org.objectweb.asm.tree.MethodInsnNode call){if(m.name.equals("beforeInput")&&call.owner.endsWith("OwnedBlankSignEditor")&&call.name.equals("closeIfOwned"))hook=k;if(m.name.equals("beforeInput")&&call.name.equals("interfacePaused"))pause=k;arm|=m.name.equals("startOwnedProfessionalPrinter")&&call.owner.endsWith("OwnedBlankSignEditor")&&call.name.equals("arm");clear|=m.name.equals("disconnected")&&call.owner.endsWith("OwnedBlankSignEditor")&&call.name.equals("clear");}k++;}if(m.name.equals("beforeInput"))before=hook>=0&&pause>hook;}assertTrue(before&&arm&&clear);
    }
}
