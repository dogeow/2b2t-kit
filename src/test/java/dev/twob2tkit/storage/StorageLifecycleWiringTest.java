package dev.twob2tkit.storage;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class StorageLifecycleWiringTest {
    private MethodNode method(String cls,String name)throws Exception{var node=new ClassNode();try(var in=getClass().getResourceAsStream("/dev/twob2tkit/"+cls+".class")){assertNotNull(in);new ClassReader(in).accept(node,0);}return node.methods.stream().filter(m->m.name.equals(name)).findFirst().orElseThrow();}
    private List<String> calls(String cls,String name)throws Exception{var result=new ArrayList<String>();for(var i:method(cls,name).instructions){if(i instanceof MethodInsnNode c)result.add(c.name);if(i instanceof InvokeDynamicInsnNode d)for(var arg:d.bsmArgs)if(arg instanceof Handle h&&h.getOwner().equals("dev/twob2tkit/"+cls)&&h.getName().startsWith("lambda$"))result.addAll(calls(cls,h.getName()));}return result;}
    @Test void blockPacketsAndClosedMenusDoNotRunWarehouseMaintenance()throws Exception{
        for (String handler : List.of("kit$concreteBlockUpdate","kit$concreteSectionUpdate")) {
            assertFalse(calls("mixin/ConcreteBlockUpdatesMixin",handler).contains("blockUpdated"),handler);
        }
        var menuTick=calls("storage/ContainerAssistant","tick");
        assertFalse(menuTick.contains("refresh"));
        assertFalse(menuTick.contains("getStateId"),"Menu contents must be acknowledged by the server, never inferred from time");
        assertTrue(menuTick.contains("recordSnapshot"));
    }
    @Test void onlyAPlayerUseBindingAndMatchingServerMenuCanStartRecording()throws Exception{
        var use=method("mixin/MinecraftTickMixin","kit$manualStorageUse");
        assertTrue(use.visibleAnnotations.stream().anyMatch(a->a.desc.endsWith("/WrapOperation;")
            && a.values.toString().contains("handleKeybinds")));
        assertTrue(calls("mixin/MinecraftTickMixin","kit$manualStorageUse").contains("manualStorageUse"));
        assertFalse(calls("automation/BuildSupplyTask","tick").contains("noteStorageClick"));
        assertTrue(calls("mixin/BucketInventoryUpdatesMixin","kit$bucketContent").contains("storageServerContents"));
        var open=calls("storage/ContainerAssistant","serverContents");
        assertTrue(open.containsAll(List.of("getMenu","isSupported","canonicalPos","recordSnapshot")));
        assertTrue(calls("storage/ContainerAssistant","recordSnapshot").contains("capture"));
        assertTrue(calls("storage/ContainerAssistant","resetOpenContainer").contains("recordSnapshot"));
    }
    @Test void cachedChunksCannotSupplyContainerAbsenceEvidence()throws Exception{
        var worldCalls=calls("storage/StorageLifecycle","world");
        assertTrue(worldCalls.containsAll(List.of("getChunk","isServerChunk","getBlockState")));
        assertFalse(worldCalls.contains("hasChunkAt"),"Client cache presence is weaker than live server evidence");
        assertTrue(worldCalls.indexOf("isServerChunk")<worldCalls.indexOf("getBlockState"),
            "Reject cached or unloaded chunks before interpreting AIR as a missing container");
    }
    @Test void supplyPermissionCandidateAndExplicitCollectionAllCheckVerifiedScope()throws Exception{
        for(String name:List.of("sourceEnabled","sources","approvedSource"))assertTrue(calls("automation/BuildSupplyTask",name).contains("usable"),name);
        assertTrue(calls("automation/BuildSupplyTask","toggleSource").contains("setSource"));
        var supply=new ClassNode();try(var in=getClass().getResourceAsStream("/dev/twob2tkit/automation/BuildSupplyTask.class")){new ClassReader(in).accept(supply,0);}
        var setter=supply.methods.stream().filter(m->m.name.equals("setSource")&&m.desc.contains("KitConfig$StorageSnapshot;")).findFirst().orElseThrow();
        assertTrue(java.util.stream.StreamSupport.stream(setter.instructions.spliterator(),false)
            .anyMatch(i->i instanceof MethodInsnNode call&&call.name.equals("usable")));
        assertTrue(calls("automation/AutomationBridge","supplySourceReply").containsAll(List.of("parse","requireScope","setSource")));
        assertTrue(calls("storage/StorageLifecycle","usable").containsAll(List.of("sameScope","observe")));
    }
    @Test void legacyPruneNoLongerDeletesAndRecordReplacementKeepsHistory()throws Exception{
        assertFalse(calls("KitConfig","pruneMissingStorage").contains("removeIf"));assertTrue(calls("KitConfig","pruneMissingStorage").contains("refresh"));
        assertTrue(calls("KitConfig","upsertStorageSnapshot").containsAll(List.of("scopedKey","inherit")));
        assertTrue(calls("KitConfig","patchStorageLabels").contains("scopedKey"));
        assertTrue(calls("KitConfig","upsertStorageSnapshot").contains("trim"));
    }
    @Test void realWithdrawalFailureMarksCacheDirtyWhileActualTransferStillUsesServerSlots()throws Exception{
        assertTrue(calls("automation/BuildSupplyTask","fail").contains("markContentsDirty"));
        assertTrue(calls("automation/BuildSupplyTask","tick").containsAll(List.of("getSlot","confirmed","handleContainerInput")));
    }
    @Test void differentlyEnchantedBooksStaySeparateWhilePlainItemsAreSummedById(){
        assertEquals("minecraft:coal",ContainerAssistant.totalKey("minecraft:coal",Set.of()));
        var mending=ContainerAssistant.totalKey("minecraft:enchanted_book",new TreeSet<>(Set.of("mending","经验修补")));
        var sharp=ContainerAssistant.totalKey("minecraft:enchanted_book",new TreeSet<>(Set.of("sharpness","锋利 V")));
        assertNotEquals(mending,sharp);
        assertEquals(mending,ContainerAssistant.totalKey("minecraft:enchanted_book",new TreeSet<>(Set.of("经验修补","mending"))));
    }
    @Test void supplyCandidatesSumRepeatedItemRows()throws Exception{
        // Separate enchanted-book rows share an id; a candidate's recorded count must add them, not keep the last.
        var supply=calls("automation/BuildSupplyTask","candidates");
        assertTrue(supply.contains("has")&&supply.contains("getAsLong"));
    }
    @Test void openedContainersRecordShulkerContentsSeparatelyFromLooseStock()throws Exception{
        var record=calls("storage/ContainerAssistant","recordSnapshot");
        assertTrue(record.contains("nonEmptyItemCopyStream"),"Shulker boxes inside a container must expose what they hold");
        assertTrue(record.indexOf("capture")<record.lastIndexOf("upsertStorageSnapshot"));
    }
}
