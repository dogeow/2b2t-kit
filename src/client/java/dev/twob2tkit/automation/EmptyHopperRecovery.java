package dev.twob2tkit.automation;

import com.google.gson.JsonObject;
import dev.twob2tkit.builder.LitematicaAccess;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.phys.Vec3;

/** A one-use server inventory observation for a locked hopper in the current repair batch. */
final class EmptyHopperRecovery {
    private static final int SLOTS = 5;
    private static final long WINDOW_MS = 30_000;
    private static Object connection, level;
    private static BlockPos target;
    private static String task = "";
    private static HopperMenu menu;
    private static final int[] counts = new int[SLOTS];
    private static long expires, serial, inputSerial;
    private static boolean seen;

    private EmptyHopperRecovery() {}

    static boolean mayRecover(boolean owned, boolean exact, boolean serverSeen, boolean serverEmpty,
                              boolean clientEmpty, boolean cursorEmpty, boolean dryLockedTarget,
                              boolean healthy, boolean pickaxe, boolean pickupRoom, boolean otherPlayer,
                              long remaining) {
        return owned && exact && serverSeen && serverEmpty && clientEmpty && cursorEmpty && dryLockedTarget
            && healthy && pickaxe && pickupRoom && !otherPlayer && remaining > 0 && remaining <= WINDOW_MS;
    }

    static void clear() {
        connection = level = null;
        target = null;
        task = "";
        menu = null;
        expires = 0;
        seen = false;
    }

    static void opening(Minecraft client, String owner, BlockPos pos) {
        clear();
        if (owner.isEmpty() || client.player == null || client.level == null
                || client.player.containerMenu != client.player.inventoryMenu || !isolated(client, pos)) return;
        connection = client.getConnection();
        level = client.level;
        target = pos.immutable();
        task = owner;
        expires = System.currentTimeMillis() + WINDOW_MS;
        inputSerial = GameInteractionClock.serial();
    }

    private static boolean current(Minecraft client, Object sender, int id) {
        return target != null && client.player != null && client.level == level && sender == connection
            && client.getConnection() == connection && client.player.containerMenu instanceof HopperMenu opened
            && opened.containerId == id && System.currentTimeMillis() < expires
            && inputSerial == GameInteractionClock.serial();
    }

    static void content(Minecraft client, Object sender, int id, List<ItemStack> items) {
        if (!current(client, sender, id) || items.size() != SLOTS + 36) return;
        menu = (HopperMenu) client.player.containerMenu;
        for (int i = 0; i < SLOTS; i++) counts[i] = items.get(i).getCount();
        seen = true;
        serial++;
    }

    static void slot(Minecraft client, Object sender, int id, int slot, ItemStack item) {
        if (!current(client, sender, id) || !seen || menu != client.player.containerMenu || slot < 0 || slot >= SLOTS) return;
        counts[slot] = item.getCount();
        serial++;
    }

    static JsonObject snapshot(Minecraft client) {
        var info = new JsonObject();
        boolean exact = menu != null && current(client, client.getConnection(), menu.containerId)
            && menu == client.player.containerMenu;
        info.addProperty("server_content_seen", exact && seen);
        info.addProperty("server_slots_empty", exact && seen && serverEmpty());
        info.addProperty("content_serial", serial);
        info.addProperty("menu_id", exact ? menu.containerId : -1);
        if (target != null) info.addProperty("target", target.toShortString());
        return info;
    }

    private static boolean serverEmpty() {
        return Arrays.stream(counts).allMatch(count -> count == 0);
    }

    private static boolean isolated(Minecraft client, BlockPos pos) {
        var state = client.level.getBlockState(pos);
        if (!state.is(Blocks.HOPPER) || state.getValue(HopperBlock.ENABLED)) return false;
        for (Direction direction : Direction.values()) {
            var neighbor = pos.relative(direction);
            if (!client.level.hasChunkAt(neighbor) || !client.level.getFluidState(neighbor).isEmpty()) return false;
            var adjacent = client.level.getBlockState(neighbor);
            if (adjacent.is(Blocks.HOPPER) && adjacent.getValue(HopperBlock.FACING) == direction.getOpposite()
                    && adjacent.getValue(HopperBlock.ENABLED)) return false;
            if (adjacent.is(Blocks.DISPENSER) || adjacent.is(Blocks.DROPPER)) return false;
        }
        return true;
    }

    private static boolean matchingProjection(Minecraft client, JsonObject request, BlockPos pos) {
        var selection = LitematicaAccess.lockedBuildSelection();
        if (!request.has("placement_key") || !selection.key().equals(request.get("placement_key").getAsString())
                || !selection.contains(pos) || !LitematicaAccess.loadingReason(selection).isEmpty()) return false;
        var model = LitematicaAccess.schematicWorld();
        if (model == null || !model.getBlockState(pos).is(Blocks.HOPPER)) return false;
        return model.getBlockState(pos).getValue(HopperBlock.FACING)
            == client.level.getBlockState(pos).getValue(HopperBlock.FACING);
    }

    private static boolean survivalReady(Minecraft client) {
        return client.player.getHealth() >= 19 && client.player.getFoodData().getFoodLevel() >= 18;
    }

    private static boolean pickaxe(ItemStack stack) {
        return stack.is(net.minecraft.tags.ItemTags.PICKAXES) && stack.isDamageableItem()
            && stack.getMaxDamage() - stack.getDamageValue() >= 32;
    }

    private static boolean otherPlayer(Minecraft client, BlockPos pos) {
        return client.level.players().stream().anyMatch(player -> player != client.player && player.isAlive()
            && player.position().distanceToSqr(Vec3.atCenterOf(pos)) <= 64);
    }

    static void prepare(Minecraft client, JsonObject request, BlockPos pos, boolean owned) {
        int slot = request.get("tool_slot").getAsInt();
        if (slot < 0 || slot >= 9) throw new IllegalArgumentException("Hopper repair requires a hotbar pickaxe");
        var actualMenu = client.player.containerMenu;
        boolean exact = pos.equals(target) && task.equals(request.get("task_session").getAsString()) && menu == actualMenu
            && current(client, client.getConnection(), request.get("expected_menu_id").getAsInt())
            && serial == request.get("expected_content_serial").getAsLong()
            && GameInteractionClock.idleMillis(System.currentTimeMillis()) >= 5_000;
        boolean empty = actualMenu instanceof HopperMenu;
        for (int i = 0; i < SLOTS && empty; i++) empty = !actualMenu.getSlot(i).hasItem();
        boolean cursorEmpty = actualMenu.getCarried().isEmpty();
        for (int i = 0; i < 5 && cursorEmpty; i++) cursorEmpty = !client.player.inventoryMenu.getSlot(i).hasItem();
        if (!mayRecover(owned, exact, seen, serverEmpty(), empty, cursorEmpty,
                isolated(client, pos) && matchingProjection(client, request, pos), survivalReady(client),
                pickaxe(client.player.getInventory().getItem(slot)), client.player.getInventory().getFreeSlot() >= 0,
                otherPlayer(client, pos), expires - System.currentTimeMillis())) {
            throw new IllegalStateException("Hopper repair requires a locked, dry, server-empty hopper matching the current repair projection");
        }
        request.addProperty("hopper_recovery_input_serial", inputSerial);
        clear();
        client.player.closeContainer();
        client.player.getInventory().setSelectedSlot(slot);
    }

    static void validateMining(Minecraft client, JsonObject request, BlockPos pos, boolean stillOwned) {
        if (!stillOwned || GameInteractionClock.serial() != request.get("hopper_recovery_input_serial").getAsLong()
                || client.player.getInventory().getSelectedSlot() != request.get("tool_slot").getAsInt()
                || !pickaxe(client.player.getMainHandItem()) || client.player.getInventory().getFreeSlot() < 0
                || !survivalReady(client) || !isolated(client, pos)
                || !matchingProjection(client, request, pos) || otherPlayer(client, pos)) {
            throw new IllegalStateException("Empty locked hopper repair context changed");
        }
    }
}
