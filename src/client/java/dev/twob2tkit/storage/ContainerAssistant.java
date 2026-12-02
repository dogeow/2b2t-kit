package dev.twob2tkit.storage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.player.LocalPlayer;
import java.util.concurrent.TimeUnit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dev.twob2tkit.KitClient;
import dev.twob2tkit.KitConfig;
import dev.twob2tkit.adventure.ActivityRequirements;

/** 开箱记录快照，并按标签自动补货。 */
public final class ContainerAssistant {
	private static final long OPEN_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(3);

	private final KitConfig config;
	private BlockPos openedPosition;
	private String openedDimension = "";
	private String lastFingerprint = "";
	private AbstractContainerMenu openedMenu;
	private ClientLevel openedLevel;
	private LocalPlayer openedPlayer;
	private String openedTitle = "";
	private int ticksInContainer;
	private int takeCooldown;
	private boolean restockReported;
	private ActivityRequirements.Requirement pendingRequirement;
	private int pendingBeforeCount;
	private String pendingItemName = "";
	private record PendingOpen(ClientLevel level, LocalPlayer player, BlockPos pos, long clickedAt) {}
	private PendingOpen pendingOpen;
	private boolean manualUse;

	public ContainerAssistant(KitConfig config) {
		this.config = config;
	}

	/** Only vanilla input dispatch for the use binding carries manual provenance. */
	public void manualUse(Runnable use) {
		boolean previous = manualUse;
		manualUse = true;
		try {
			use.run();
		} finally {
			manualUse = previous;
		}
	}

	public void rememberClickedStorage(BlockPos pos) {
		Minecraft client = Minecraft.getInstance();
		if (!manualUse) {
			if (pendingOpen != null && StorageLabels.isStorageBlock(client.level, pos)) pendingOpen = null;
			return;
		}
		pendingOpen = client.player != null && client.gui.screen() == null
			&& StorageLabels.isStorageBlock(client.level, pos)
			? new PendingOpen(client.level, client.player, pos.immutable(), System.nanoTime())
			: null;
	}

	/** Bind a manual click to the first authoritative contents packet for its actual menu. */
	public void serverContents(Minecraft client, int containerId) {
		if (pendingOpen == null || containerId <= 0 || client.player == null
			|| !(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) return;
		AbstractContainerMenu menu = screen.getMenu();
		if (client.player.containerMenu != menu || menu.containerId != containerId || menu == openedMenu) return;
		PendingOpen click = pendingOpen;
		pendingOpen = null;
		if (!currentClick(client, click)
			|| dev.twob2tkit.automation.AutomationBridge.idleSupplyMenuPending()
			|| !isSupported(menu) || !StorageLabels.isStorageBlock(client.level, click.pos)) return;

		resetOpenContainer();
		openedLevel = client.level;
		openedPlayer = client.player;
		openedPosition = StorageLabels.canonicalPos(client.level, click.pos);
		openedDimension = KitConfig.normalizeDimension(client.level.dimension().identifier().toString());
		lastFingerprint = "\u0000";
		openedMenu = menu;
		openedTitle = screen.getTitle().getString();
		recordSnapshot(client, openedTitle, menu);
	}

	private static boolean currentClick(Minecraft client, PendingOpen click) {
		return client.level == click.level && client.player == click.player
			&& System.nanoTime() - click.clickedAt <= OPEN_TIMEOUT_NANOS;
	}

	/** Refresh the contents of the already confirmed manual opening, including slot changes. */
	public void tick(Minecraft client) {
		if (pendingOpen != null && !currentClick(client, pendingOpen)) pendingOpen = null;
		if (openedMenu == null) return;
		if (client.player != openedPlayer || client.level != openedLevel || client.player.containerMenu != openedMenu
			|| !(client.gui.screen() instanceof AbstractContainerScreen<?> screen) || screen.getMenu() != openedMenu) {
			resetOpenContainer();
			return;
		}

		ticksInContainer++;
		if (takeCooldown > 0) takeCooldown--;
		if (ticksInContainer % 10 == 0) recordSnapshot(client, openedTitle, openedMenu);
		if (config.autoRestockFromOpenedContainers && takeCooldown == 0 && ticksInContainer >= 10
			&& (KitClient.borer() == null || !KitClient.borer().isManagingInventory())
			&& (KitClient.fisher() == null || !KitClient.fisher().isDepositing())) {
			attemptAutoRestock(client, openedMenu);
		}
	}

	private boolean isSupported(AbstractContainerMenu menu) {
		return menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu || menu instanceof HopperMenu;
	}

	/** 把箱内物品记进仓库记录。 */
	private void recordSnapshot(Minecraft client, String title, AbstractContainerMenu menu) {
		Map<String, ItemTotal> totals = new LinkedHashMap<>();
		Map<String, ItemTotal> packed = new java.util.TreeMap<>();
		for (Slot slot : menu.slots) {
			if (slot.container == client.player.getInventory() || !slot.hasItem()) continue;
			ItemStack stack = slot.getItem();
			String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
			var terms = enchantments(stack);
			ItemTotal total = totals.computeIfAbsent(totalKey(id, terms), ignored -> new ItemTotal(id, stack.getHoverName().getString()));
            total.searchTerms.addAll(terms);
            total.count += stack.getCount();
            var contents = stack.get(net.minecraft.core.component.DataComponents.CONTAINER);
            if (contents != null) contents.nonEmptyItemCopyStream().limit(27).forEach(child -> {
                String childId = BuiltInRegistries.ITEM.getKey(child.getItem()).toString();
                var childTerms = enchantments(child);
                ItemTotal inside = packed.computeIfAbsent(totalKey(childId, childTerms), ignored -> new ItemTotal(childId, child.getHoverName().getString()));
                inside.searchTerms.addAll(childTerms);
                inside.count += child.getCount();
            });
		}

		List<ItemTotal> ordered = new ArrayList<>(totals.values());
		ordered.sort(Comparator.<ItemTotal, String>comparing(total -> total.id).thenComparing(total -> total.searchTerms.toString()));
		StringBuilder fingerprint = new StringBuilder();
		for (ItemTotal total : ordered) fingerprint.append(total.id).append('/').append(total.name).append('=').append(total.count).append(total.searchTerms).append(';');
		// Swapping one shulker for another of the same colour changes only the packed contents.
		fingerprint.append('|');
		for (ItemTotal total : packed.values()) fingerprint.append(total.id).append('=').append(total.count).append(total.searchTerms).append(';');
		if (fingerprint.toString().equals(lastFingerprint)) {
			KitConfig.StorageSnapshot labels = new KitConfig.StorageSnapshot();
			labels.dimension = openedDimension;
			labels.x = openedPosition.getX();
			labels.y = openedPosition.getY();
			labels.z = openedPosition.getZ();
			labels.title = title;
			labels.lastSeenEpochMillis = System.currentTimeMillis();
			StorageLabels.apply(client.level, openedPosition, labels);
            if(!StorageLifecycle.capture(client,openedPosition,labels))return;
			config.patchStorageLabels(labels);
			return;
		}

		KitConfig.StorageSnapshot snapshot = new KitConfig.StorageSnapshot();
		snapshot.dimension = openedDimension;
		snapshot.x = openedPosition.getX();
		snapshot.y = openedPosition.getY();
		snapshot.z = openedPosition.getZ();
		snapshot.title = title;
		snapshot.lastSeenEpochMillis = System.currentTimeMillis();
		StorageLabels.apply(client.level, openedPosition, snapshot);
        if(!StorageLifecycle.capture(client,openedPosition,snapshot))return;
		for (ItemTotal total : ordered) {
			var item = new KitConfig.StoredItem(total.id, total.name, total.count);
            item.searchTerms = String.join(" ",total.searchTerms);
            snapshot.items.add(item);
		}
		for (ItemTotal total : packed.values()) {
			var item = new KitConfig.StoredItem(total.id, total.name, total.count);
			item.searchTerms = String.join(" ", total.searchTerms);
			snapshot.packedItems.add(item);
		}
		snapshot.packedKnown = true;
		config.upsertStorageSnapshot(snapshot);
		lastFingerprint = fingerprint.toString();
	}

	/** Enchanted-book names and ids, so a search for "mending" finds the right book. */
	private static java.util.Set<String> enchantments(ItemStack stack) {
		var terms = new java.util.TreeSet<String>();
		var stored = stack.get(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS);
		if (stored == null) return terms;
		for (var enchantment : stored.entrySet()) {
			terms.add(net.minecraft.world.item.enchantment.Enchantment.getFullname(
				enchantment.getKey(), enchantment.getIntValue()).getString());
			enchantment.getKey().unwrapKey().ifPresent(key -> terms.add(key.identifier().getPath()));
		}
		return terms;
	}

	/** Books with different enchantments stay separate rows; everything else is summed by item id. */
	static String totalKey(String id, java.util.Set<String> enchantments) {
		return enchantments.isEmpty() ? id : id + "|" + String.join(" ", enchantments);
	}

	/** 按标签从箱补到背包。 */
	private void attemptAutoRestock(Minecraft client, AbstractContainerMenu menu) {
		if (!ActivityRequirements.isActive(config)) return;
		if (pendingRequirement != null) {
			int after = ActivityRequirements.count(client.player, pendingRequirement);
			if (after > pendingBeforeCount) {
				client.gui.hud.setOverlayMessage(Component.literal("[自动补货] 已取出 " + pendingItemName).withColor(0x55FFFF), false);
				restockReported = false;
			} else {
				client.gui.hud.setOverlayMessage(Component.literal("[自动补货] 未能取出 " + pendingItemName + "，背包可能已满或服务器拒绝了操作").withColor(0xFF5555), false);
				takeCooldown = 20;
			}
			pendingRequirement = null;
			pendingItemName = "";
			return;
		}

		List<String> unavailable = new ArrayList<>();
		for (ActivityRequirements.Requirement requirement : ActivityRequirements.requirements(config)) {
			int current = ActivityRequirements.count(client.player, requirement);
			if (current >= requirement.target()) continue;
			Slot matchingSlot = findContainerSlot(client, menu, requirement);
			if (matchingSlot == null) {
				unavailable.add(requirement.label());
				continue;
			}

			pendingItemName = matchingSlot.getItem().getHoverName().getString();
			pendingRequirement = requirement;
			pendingBeforeCount = current;
			int menuSlotId = menu.slots.indexOf(matchingSlot);
			client.gameMode.handleContainerInput(menu.containerId, menuSlotId, 0, ContainerInput.QUICK_MOVE, client.player);
			takeCooldown = 10;
			return;
		}

		if (restockReported) return;
		restockReported = true;
		if (unavailable.isEmpty()) {
			client.player.sendSystemMessage(Component.literal("[自动补货] " + ActivityRequirements.selectedLabel(config) + "的物资已达到清单数量").withColor(0x55FF55));
		} else {
			client.player.sendSystemMessage(Component.literal("[自动补货] 当前箱子缺少：" + String.join("、", unavailable)).withColor(0xFFFF55));
		}
	}

	/** 找箱内匹配槽。 */
	private Slot findContainerSlot(Minecraft client, AbstractContainerMenu menu, ActivityRequirements.Requirement requirement) {
		for (Slot slot : menu.slots) {
			if (slot.container == client.player.getInventory() || !slot.hasItem()) continue;
			if (requirement.matches(slot.getItem())) return slot;
		}
		return null;
	}

	/** 清当前开箱跟踪。 */
	private void resetOpenContainer() {
		if (openedMenu != null && openedPosition != null) {
			// 快照每 10 tick 才记一次；关箱前最后几 tick 的取放在这里补记。
			Minecraft client = Minecraft.getInstance();
			if (client.player == openedPlayer && client.level == openedLevel) {
				recordSnapshot(client, openedTitle, openedMenu);
			}
			config.save();
		}
		openedMenu = null;
		openedLevel = null;
		openedPlayer = null;
		openedTitle = "";
		openedPosition = null;
		openedDimension = "";
		lastFingerprint = "";
		ticksInContainer = 0;
		takeCooldown = 0;
		restockReported = false;
		pendingRequirement = null;
		pendingBeforeCount = 0;
		pendingItemName = "";
	}

	private static final class ItemTotal {
		final String id;
		final String name;
        final java.util.Set<String> searchTerms = new java.util.TreeSet<>();
		int count;

		ItemTotal(String id, String name) {
			this.id = id;
			this.name = name;
		}
	}
}
