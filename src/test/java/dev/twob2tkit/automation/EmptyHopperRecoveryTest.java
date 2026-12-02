package dev.twob2tkit.automation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

class EmptyHopperRecoveryTest {
    private static boolean allowed(boolean[] checks, boolean otherPlayer, long remaining) {
        return EmptyHopperRecovery.mayRecover(checks[0], checks[1], checks[2], checks[3], checks[4],
            checks[5], checks[6], checks[7], checks[8], checks[9], otherPlayer, remaining);
    }

    @Test void requiresServerEmptyLockedOneTargetAndRejectsEveryFailedPrecondition() {
        var checks = new boolean[]{true, true, true, true, true, true, true, true, true, true};
        assertTrue(allowed(checks, false, 1));
        assertTrue(allowed(checks, false, 30_000));
        assertFalse(allowed(checks, true, 1));
        assertFalse(allowed(checks, false, 0));
        assertFalse(allowed(checks, false, 30_001));
        for (int i = 0; i < checks.length; i++) {
            var denied = checks.clone();
            denied[i] = false;
            assertFalse(allowed(denied, false, 100), "precondition " + i);
        }
    }

    @Test void liveHostConnectsPacketEvidenceAndRevalidatesDuringMining() throws Exception {
        var node = new ClassNode();
        try (var stream = getClass().getResourceAsStream("AutomationBridge.class")) {
            assertNotNull(stream);
            new ClassReader(stream).accept(node, 0);
        }
        var pending = new HashSet<>(Set.of("serverFurnaceContent:content", "serverFurnaceSlot:slot",
            "dispatch:opening", "dispatch:prepare", "beforeInput:validateMining"));
        for (var method : node.methods) {
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.endsWith("/EmptyHopperRecovery")) {
                    pending.remove(method.name + ":" + call.name);
                    if (method.name.startsWith("lambda$dispatch$") && call.name.equals("opening")) {
                        pending.remove("dispatch:opening");
                    }
                }
            }
        }
        assertTrue(pending.isEmpty(), pending.toString());
    }
}
