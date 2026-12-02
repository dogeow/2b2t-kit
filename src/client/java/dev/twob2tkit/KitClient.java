package dev.twob2tkit;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import dev.twob2tkit.adventure.AdventureMonitor;
import dev.twob2tkit.adventure.LocalAdvancementManager;
import dev.twob2tkit.borer.BorerAreaMarks;
import dev.twob2tkit.borer.TunnelBorer;
import dev.twob2tkit.builder.MachineBuilder;
import dev.twob2tkit.chopper.AutoChopper;
import dev.twob2tkit.combat.CombatWatch;
import dev.twob2tkit.feeder.AutoFeeder;
import dev.twob2tkit.fisher.AutoFisher;
import dev.twob2tkit.nether.NetherRoofAssist;
import dev.twob2tkit.piglin.PiglinBrawler;
import dev.twob2tkit.planter.AutoPlanter;
import dev.twob2tkit.recipe.LocalRecipeBookInjector;
import dev.twob2tkit.recipe.RecipeDiscoveryTracker;
import dev.twob2tkit.storage.ContainerAssistant;
import dev.twob2tkit.structure.SeedScout;
import dev.twob2tkit.structure.StructureGuide;
import dev.twob2tkit.surround.AutoSurround;
import dev.twob2tkit.survival.SurvivalAlertMonitor;
import dev.twob2tkit.villager.VillagerScanner;

/**
 * 客户端入口：加载配置、注册按键/指令、tick 分发与各模块开关编排。
 */
public final class KitClient implements ClientModInitializer {
	public static final String MOD_ID = "twob2tkit";
	public static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(MOD_ID);

	private KitConfig config;
	private KitController controller;
	private SurvivalAlertMonitor survivalAlertMonitor;
	private AdventureMonitor adventureMonitor;
	private CombatWatch combatWatch;
	private ContainerAssistant containerAssistant;
	private RecipeDiscoveryTracker recipeDiscoveryTracker;
	private MachineBuilder machineBuilder;
	private dev.twob2tkit.builder.ProjectionBuildJob projectionBuildJob;
	private TunnelBorer tunnelBorer;
	private AutoSurround autoSurround;
	private AutoFeeder autoFeeder;
	private AutoPlanter autoPlanter;
	private AutoChopper autoChopper;
	private AutoFisher autoFisher;
	private dev.twob2tkit.concrete.ConcreteMaker concreteMaker;
	private SeedScout seedScout;
	private NetherRoofAssist netherRoofAssist;
	private StructureGuide structureGuide;
	private PiglinBrawler piglinBrawler;
	private VillagerScanner villagerScanner;
	private boolean frozeForDeath;
	private static KitClient instance;
	private boolean emergencyWasDown;
	private static boolean forceSneakForPlacement;
	private int lastSurroundToggleTick = Integer.MIN_VALUE;
	private int lastFeederToggleTick = Integer.MIN_VALUE;
	private int lastPlanterToggleTick = Integer.MIN_VALUE;
	private int lastChopperToggleTick = Integer.MIN_VALUE;
	private int lastFisherToggleTick = Integer.MIN_VALUE;
	private int lastVillagerScanToggleTick = Integer.MIN_VALUE;
	/** 1=下一次左键为点A，2=点B。 */
	private int pickingAreaCorner;

	/** 初始化模块、按键、指令与 tick 回调。 */
	@Override
	public void onInitializeClient() {
		instance = this;
		config = KitConfig.load();
		controller = new KitController(config);
		survivalAlertMonitor = new SurvivalAlertMonitor(config);
		adventureMonitor = new AdventureMonitor(config);
		combatWatch = new CombatWatch(config);
		containerAssistant = new ContainerAssistant(config);
		recipeDiscoveryTracker = new RecipeDiscoveryTracker(config);
		machineBuilder = new MachineBuilder();
		projectionBuildJob = new dev.twob2tkit.builder.ProjectionBuildJob(config);
		tunnelBorer = new TunnelBorer(config);
		autoSurround = new AutoSurround(config);
		autoFeeder = new AutoFeeder(config);
		autoPlanter = new AutoPlanter(config);
		autoChopper = new AutoChopper(config);
		autoFisher = new AutoFisher(config);
		concreteMaker = new dev.twob2tkit.concrete.ConcreteMaker(config);
		seedScout = new SeedScout();
		seedScout.load();
		netherRoofAssist = new NetherRoofAssist();
		structureGuide = new StructureGuide();
		piglinBrawler = new PiglinBrawler(config);
		villagerScanner = new VillagerScanner(config);
		LocalRecipeBookInjector.initialize(config);
		LocalAdvancementManager.initialize(config);
		KitKeys.register();
		new dev.twob2tkit.chat.BilingualClient().onInitializeClient();
		dev.twob2tkit.chat.BilingualClient.setSettingsOpener(ChatTranslationPage::open);
		ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
		net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> dev.twob2tkit.automation.AutomationBridge.joined());
		net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			dev.twob2tkit.automation.AutomationBridge.disconnected(client);
			emergencyStop("离开世界");
			dev.twob2tkit.automation.AutomationBridge.afterDisconnectCleanup();
			// DISCONNECT may fire on the network thread; serialize the config on the client thread.
			if (client.isSameThread()) config.flushPending(); else client.execute(config::flushPending);
		});
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			emergencyStop("退出游戏");
			config.flushPending();
		});
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
			KitCommands.register(dispatcher, config, controller, machineBuilder));
		LOGGER.info("twob2tkit loaded. Use /twob2tkit help");
	}

	/** 帧尾：热键、监视器、围箱与观察类逻辑。 */
	private void onEndTick(Minecraft client) {
		config.flushSoon(System.currentTimeMillis());
		dev.twob2tkit.automation.AutomationBridge.tick(client);
		dev.twob2tkit.material.MaterialJobs.tick(client);
        dev.twob2tkit.automation.DecisionImageCapture.tick(client);
        dev.twob2tkit.material.CaretakerJobs.tick(client);
		boolean menuBeforeHeldKeys = client.gui.screen() instanceof KitHudScreen;
		handleHeldKeys(client);
		if (KitKeys.suppressHotkeys || menuBeforeHeldKeys || client.gui.screen() instanceof KitHudScreen) {
			while (KitKeys.EMERGENCY_STOP.consumeClick()) {
				if (!KitKeys.suppressHotkeys) emergencyStop("菜单内紧急停止");
			}
			while (KitKeys.OPEN_GUI.consumeClick()) {
			}
			while (KitKeys.START_STOP.consumeClick()) {
			}
			while (KitKeys.TOGGLE_BORER.consumeClick()) {
			}
			while (KitKeys.BORER_HOME.consumeClick()) {
			}
			while (KitKeys.PORTAL_HOME.consumeClick()) {
			}
			while (KitKeys.TOGGLE_SURROUND.consumeClick()) {
			}
			while (KitKeys.TOGGLE_FEEDER.consumeClick()) {
			}
			while (KitKeys.TOGGLE_PLANTER.consumeClick()) {
			}
			while (KitKeys.TOGGLE_CHOPPER.consumeClick()) {
			}
			while (KitKeys.TOGGLE_FISHER.consumeClick()) {
			}
			while (KitKeys.TOGGLE_VILLAGER_SCAN.consumeClick()) {
			}
		} else {
			while (KitKeys.EMERGENCY_STOP.consumeClick()) emergencyStop("按下紧急停止键");
			while (KitKeys.OPEN_GUI.consumeClick()) openGui(client);
			try {
				while (KitKeys.START_STOP.consumeClick()) toggleCruiseFromKey(client);
				while (KitKeys.TOGGLE_BORER.consumeClick()) toggleBorer(client);
				while (KitKeys.BORER_HOME.consumeClick()) goBorerHome(client);
				while (KitKeys.PORTAL_HOME.consumeClick()) goNetherPortal(client);
				while (KitKeys.TOGGLE_SURROUND.consumeClick()) toggleSurround(client);
				while (KitKeys.TOGGLE_FEEDER.consumeClick()) toggleFeeder(client);
				while (KitKeys.TOGGLE_PLANTER.consumeClick()) togglePlanter(client);
				while (KitKeys.TOGGLE_CHOPPER.consumeClick()) toggleChopper(client);
				while (KitKeys.TOGGLE_FISHER.consumeClick()) toggleFisher(client);
				while (KitKeys.TOGGLE_VILLAGER_SCAN.consumeClick()) toggleVillagerScan(client);
            } catch (dev.twob2tkit.automation.AutomationBridge.TaskStartBlocked blocked) {
                blocked.show(client);
            }
		}
		if (combatWatch != null) combatWatch.tick(client);
		if (client.player != null && client.player.isDeadOrDying()) {
			freezeForDeath(client);
			if (adventureMonitor != null) adventureMonitor.tick(client);
			return;
		}
		frozeForDeath = false;
		controller.flushPendingDisconnect(client);
        if(dev.twob2tkit.automation.AutomationBridge.interfacePaused(client))return;
		dev.twob2tkit.automation.GravelCollector.tick(client);
		survivalAlertMonitor.tick(client);
		adventureMonitor.tick(client);
		containerAssistant.tick(client);
		recipeDiscoveryTracker.tick(client);
		LocalAdvancementManager.tick(client);
		machineBuilder.tick(client);
		autoSurround.tick(client);
		if (seedScout != null) seedScout.tick(client);
		if (structureGuide != null) structureGuide.tick(client);
		if (villagerScanner != null) villagerScanner.tick(client);
		if (tunnelBorer != null) tunnelBorer.observeWorld(client);
		if (controller != null && controller.isActive()) controller.reapplyNavigationRotation(client);
	}

	/** 物理按住紧急停止（含界面内）。 */
	private boolean handleHeldKeys(Minecraft client) {
		boolean emergencyDown = KitKeys.isPhysicallyDown(client, KitKeys.EMERGENCY_STOP);
		boolean typingInOtherScreen = client.gui.screen() != null
			&& !(client.gui.screen() instanceof KitHudScreen)
			&& client.gui.screen().getFocused() instanceof EditBox box
			&& box.canConsumeInput();
		if (!KitKeys.suppressHotkeys && !typingInOtherScreen && emergencyDown && !emergencyWasDown) {
			emergencyStop("按下紧急停止键");
			if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
		}
		emergencyWasDown = emergencyDown;
		return !KitKeys.suppressHotkeys && !typingInOtherScreen && emergencyDown;
	}

	/** 建造对着容器潜行放置时由 MachineBuilder 置位。 */
	public static void setForceSneakForPlacement(boolean value) {
		forceSneakForPlacement = value;
	}

	/** 放漏斗/箱子时强制潜行，让 isShiftKeyDown 保持为真。 */
	public static boolean forceSneakForPlacement() {
		return forceSneakForPlacement || dev.twob2tkit.automation.ProfessionalPrinter.requiresSneak();
	}

	/** 停掉所有自动动作。 */
	public static void emergencyStop(String reason) {
        stopAll(reason,true);
    }

    private static void stopAll(String reason,boolean announce) {
        Minecraft client = Minecraft.getInstance();
        dev.twob2tkit.material.MaterialJobs.stop(reason);
        dev.twob2tkit.material.CaretakerJobs.stopImmediately(reason);
        dev.twob2tkit.combat.EmergencyExit.cancel(client);
        if(instance!=null&&instance.controller!=null)instance.controller.cancelPendingLogout();
        dev.twob2tkit.automation.AutomationBridge.cancel(client, reason);
        stopWork(reason);
        KitKeys.restorePhysicalMovement(client);
        LOGGER.info("[Control] stopped-all guard=false reason={}",reason);
        if(announce&&client.player!=null)client.player.sendSystemMessage(Component.literal("[twob2tkit] 任务与独立防护已停止，移动已交还").withColor(0xFFFF55));
    }

    /** Task handoff may retain an explicitly armed guard. It is not an emergency stop. */
    private static final dev.twob2tkit.automation.NearbyPickup NEARBY_PICKUP = new dev.twob2tkit.automation.NearbyPickup();

    public static dev.twob2tkit.automation.NearbyPickup nearbyPickup() { return NEARBY_PICKUP; }

    public static void toggleNearbyPickup(Minecraft client, boolean stringOnly) {
        if (NEARBY_PICKUP.isActive()) { NEARBY_PICKUP.stop(client, "已停止"); return; }
        if (anyAfkAuto() || instance == null || instance.machineBuilder.isPlacing()
                || instance.autoSurround.isActive() || instance.piglinBrawler != null && instance.piglinBrawler.isActive()) {
            if(client.player!=null) client.player.sendSystemMessage(Component.literal("[Kit] 请先停下其它移动任务，再开启自动拾取"));
            return;
        }
        if (NEARBY_PICKUP.start(client, stringOnly)) client.gui.setScreen(null);
    }

    public static void stopWork(String reason) {
        Minecraft client=Minecraft.getInstance();
        NEARBY_PICKUP.stop(client,reason);
        if(!dev.twob2tkit.automation.AutomationBridge.internalDispatch())
            dev.twob2tkit.automation.GravelCollector.cancel(client,reason);
        dev.twob2tkit.automation.AutomationBridge.cancelWork(client,reason);
        if (instance == null) return;
		instance.projectionBuildJob.stop(client,reason);
		instance.concreteMaker.stop(client, reason);
		instance.machineBuilder.cancel(client, reason);
		instance.tunnelBorer.stop(client, reason);
		instance.autoSurround.stop(client, reason);
		instance.autoFeeder.stop(client, reason);
		instance.autoPlanter.stop(client, reason);
		instance.autoChopper.stop(client, reason);
		instance.autoFisher.stop(client, reason);
		if (instance.netherRoofAssist != null) instance.netherRoofAssist.stop(client, reason);
		if (instance.piglinBrawler != null) instance.piglinBrawler.stop(client, reason);
		instance.controller.stop(client, reason);
		if (instance.structureGuide != null) instance.structureGuide.stop();
	}

    /** Only Bridge's exact idle lease may supply this scope; never stop other live modules. */
    public static void stopWork(String reason,java.util.Set<String> idleScope){
        if(idleScope==null){stopWork(reason);return;}
        Minecraft client=Minecraft.getInstance();
        if(idleScope.contains("native_request"))dev.twob2tkit.automation.AutomationBridge.cancelWork(client,reason);
        if(instance==null)return;
        if(idleScope.contains("fisher"))instance.autoFisher.stopKeepingMenu(client,reason);
        if(idleScope.contains("navigation")){instance.controller.cancelPendingLogout();instance.controller.stop(client,reason);}
        if(idleScope.contains("navigation_logout"))instance.controller.cancelPendingLogout();
        if(idleScope.contains("chopper"))instance.autoChopper.stop(client,reason);
        if(idleScope.contains("planter"))instance.autoPlanter.stop(client,reason);
        if(idleScope.contains("borer"))instance.tunnelBorer.stop(client,reason);
        if(idleScope.contains("machine_printer"))instance.machineBuilder.cancel(client,reason);
        if(idleScope.contains("concrete"))instance.concreteMaker.stop(client,reason);
    }

	/** 死亡时停动作并提示关掉 Auto Respawn。 */
	private static void freezeForDeath(Minecraft client) {
		if (instance == null || instance.frozeForDeath) return;
		instance.frozeForDeath = true;
		emergencyStop("已死亡");
		if (client.player != null) {
			client.player.sendSystemMessage(Component.literal(
				"[twob2tkit] 已死亡，所有自动动作已停，停在死亡界面。请自己点重生去捡物。如果没点就活了，关掉 Meteor 的 Auto Respawn，否则掉落物会在出生点刷新"
			).withColor(0xFF5555));
		}
	}

	/** 结构指引实例。 */
	public static StructureGuide structureGuide() {
		return instance == null ? null : instance.structureGuide;
	}

	/** 世界每帧收集 gizmo 时调用，指引箭头跟镜头走，不会叠两拍。 */
	public static void emitFrameGizmos(Minecraft client) {
		if (instance == null) return;
		try {
			if (instance.structureGuide != null) instance.structureGuide.render(client);
		} catch (IllegalStateException ignored) {
		}
		try {
			if (instance.tunnelBorer != null) instance.tunnelBorer.emitFrameGizmos(client);
		} catch (IllegalStateException ignored) {
		}
	}

	/** 盾构实例。 */
	public static TunnelBorer borer() {
		return instance == null ? null : instance.tunnelBorer;
	}

	/** 盾构正在挖且非回家。 */
	public static boolean borerIsBreaking() {
		TunnelBorer borer = borer();
		return borer != null && borer.isActive() && !borer.isGoingHome() && !borer.isSceneryActive();
	}

	public static void manualStorageUse(Runnable use) {
		if (instance != null && instance.containerAssistant != null) instance.containerAssistant.manualUse(use);
		else use.run();
	}

	public static void storageServerContents(Minecraft client, int containerId) {
		if (instance != null && instance.containerAssistant != null) instance.containerAssistant.serverContents(client, containerId);
	}

	/** 记住刚点的容器坐标。 */
	public static void noteStorageClick(BlockPos pos) {
		if (instance != null && instance.containerAssistant != null) {
			instance.containerAssistant.rememberClickedStorage(pos);
		}
	}

	/** 围箱实例。 */
	public static AutoSurround surround() {
		return instance == null ? null : instance.autoSurround;
	}

	/** 喂养实例。 */
	public static AutoFeeder feeder() {
		return instance == null ? null : instance.autoFeeder;
	}

	/** 种田实例。 */
	public static AutoPlanter planter() {
		return instance == null ? null : instance.autoPlanter;
	}

	/** 挖树实例。 */
	public static AutoChopper chopper() {
		return instance == null ? null : instance.autoChopper;
	}

	/** 钓鱼实例。 */
	public static AutoFisher fisher() {
		return instance == null ? null : instance.autoFisher;
	}

	/** 打猪人实例。 */
	public static PiglinBrawler brawler() {
		return instance == null ? null : instance.piglinBrawler;
	}

	/** 种子侦察实例。 */
	public static SeedScout seedScout() {
		return instance == null ? null : instance.seedScout;
	}

	/** 村民扫描实例。 */
	public static VillagerScanner villagerScanner() {
		return instance == null ? null : instance.villagerScanner;
	}

	/** 画屏幕层 HUD（村庄、建造等）。 */
	public static void renderScreenHud(Minecraft client, net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
		if (instance == null) return;
		dev.twob2tkit.cruise.CruiseScreenHud.render(client, graphics);
		if (instance.structureGuide != null) instance.structureGuide.renderHud(client, graphics);
		if (instance.villagerScanner != null) instance.villagerScanner.renderHud(client, graphics);
		if (instance.machineBuilder != null) instance.machineBuilder.renderHud(client, graphics);
	}

	/** 停下冲突模块后开始上基岩顶。 */
	public static void startNetherRoof(Minecraft client, boolean thenCruise, double x, double z, double y) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null || instance.netherRoofAssist == null) return;
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "上基岩顶");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "上基岩顶");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "上基岩顶");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "上基岩顶");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "上基岩顶");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "上基岩顶");
		if (instance.piglinBrawler.isActive()) instance.piglinBrawler.stop(client, "上基岩顶");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "上基岩顶");
		}
		instance.netherRoofAssist.start(client, thenCruise, x, z, y);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}

	/** 登录时捕获种子哈希。 */
	public static void captureSpawnSeed(CommonPlayerSpawnInfo info) {
		if (info != null) dev.twob2tkit.storage.StorageLifecycle.worldMark(info.seed(), info.isFlat());
		if (instance != null && instance.seedScout != null) instance.seedScout.captureSpawnInfo(info);
	}

	public static dev.twob2tkit.builder.ProjectionBuildJob buildJob(){return instance==null?null:instance.projectionBuildJob;}
	public static void toggleProjectionBuild(Minecraft client){
        dev.twob2tkit.automation.AutomationBridge.userTaskStarting(client);
        boolean yieldedIdle=dev.twob2tkit.automation.AutomationBridge.idleHandoffThisTick(client);
		if(instance==null)return;
		if(buildJob().isActive()){buildJob().stop(client,"手动停止");return;}
        if(yieldedIdle)stopWork("开始投影建造");else stopAll("开始投影建造",false);
		if(buildJob().start(client)) {
			if(config().autoProtectOnHit)dev.twob2tkit.automation.AutomationBridge.armPveGuard(client);
			if(client.player!=null)client.player.sendSystemMessage(Component.literal("[投影建造] 已启动，正在检查图纸和材料"+(config().autoProtectOnHit?"；防护已开启":"")));
		}
	}

    /** Explicit scoped automation handoff retains its existing watchdog instead of silently discarding it. */
    public static boolean startProjectionForMaterialGoal(Minecraft client){
        if(instance==null||buildJob().isActive())return false;
        stopWork("材料任务转入投影建造");
        if(!buildJob().start(client))return false;
        dev.twob2tkit.automation.AutomationBridge.armPveGuard(client);return true;
    }

	/** 投影建造实例。 */
	public static MachineBuilder machines() {
		return instance == null ? null : instance.machineBuilder;
	}

	public static dev.twob2tkit.concrete.ConcreteMaker concrete() { return instance == null ? null : instance.concreteMaker; }
	public static void toggleConcrete(Minecraft client) {
        boolean yieldedIdle=dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_CONCRETE_INPUT");
		if(instance == null) return;
		if(instance.concreteMaker.isActive()) { instance.concreteMaker.stop(client,"手动停止"); return; }
        if(yieldedIdle)stopWork("开始混凝土制作");else emergencyStop("开始混凝土制作");
		if(instance.concreteMaker.start(client) && instance.config.autoProtectOnHit)
			dev.twob2tkit.automation.AutomationBridge.armCurrentGuard(client);
	}

	/** 配置实例。 */
	public static KitConfig config() {
		return instance == null ? null : instance.config;
	}

	/** 巡航控制器。 */
	public static KitController controller() {
		return instance == null ? null : instance.controller;
	}

	public static boolean startScenery(Minecraft client, int radius, boolean resume) {
		if (instance == null || client.player == null) return false;
        if(dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_SCENERY_INPUT"))stopWork("开始风景预加载");
        else emergencyStop("开始风景预加载，停下其它自动动作");
		return instance.tunnelBorer.startScenery(client, radius, resume);
	}

	public static void openMapArea(Minecraft client, net.minecraft.client.gui.screens.Screen parent,
			dev.twob2tkit.map.MapAreaSelection.Point a, dev.twob2tkit.map.MapAreaSelection.Point b) {
		if (instance==null || client.level==null || client.player==null || client.player.isDeadOrDying()) return;
		var config=config();
		var draft=dev.twob2tkit.borer.AreaDrafts.open(config,dev.twob2tkit.borer.AreaDrafts.context(client));
		int y=Math.max(client.level.getMinY()+1,Math.min(client.player.blockPosition().getY(),client.level.getMaxY()-1));
		var selected=dev.twob2tkit.map.MapAreaSelection.fill(draft,a,b,y,y-1);
		if (!dev.twob2tkit.borer.AreaDrafts.store(config,draft,selected)) return;
		config.save();
		client.gui.setScreen(new dev.twob2tkit.borer.AreaSetupScreen(parent,config));
	}

	public static void openMapScenery(Minecraft client, net.minecraft.client.gui.screens.Screen parent, int x, int z) {
		if (instance == null || client.player == null || client.level == null) return;
		TravelPages.scenery(parent, config(), new TravelPages.MapCentre(client.level,x+.5,z+.5));
	}

	static boolean expandScenery(Minecraft client, int radius) {
		if (instance == null || client.player == null || client.player.isDeadOrDying()
				|| instance.tunnelBorer.isActive()) return false;
		if (dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_SCENERY_INPUT"))
			stopWork("扩圈预加载风景");
		else emergencyStop("扩圈预加载风景，停下其它自动动作");
		return instance.tunnelBorer.expandScenery(client,radius);
	}

	static boolean startMapScenery(Minecraft client, int radius, TravelPages.MapCentre center) {
		if (instance == null || client.player == null || client.player.isDeadOrDying()
				|| client.level != center.level() || instance.tunnelBorer.isActive()) return false;
		if (dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_SCENERY_INPUT"))
			stopWork("开始地图风景预加载");
		else emergencyStop("开始地图风景预加载，停下其它自动动作");
		return instance.tunnelBorer.startSceneryAt(client,radius,center.x(),center.z());
	}

	/** 是否有挂机类自动在跑（巡航/盾构/钓等）。 */
	public static boolean anyAfkAuto() {
		if (instance == null) return false;
		return NEARBY_PICKUP.isActive() || instance.projectionBuildJob != null && instance.projectionBuildJob.isActive()
			|| dev.twob2tkit.automation.GravelCollector.isActive()
			|| instance.concreteMaker != null && instance.concreteMaker.isActive()
			|| instance.controller != null && instance.controller.isActive()
			|| instance.tunnelBorer != null && instance.tunnelBorer.isActive()
			|| instance.autoFisher != null && instance.autoFisher.isActive()
			|| instance.autoChopper != null && instance.autoChopper.isActive()
			|| instance.autoPlanter != null && instance.autoPlanter.isActive()
			|| instance.autoFeeder != null && instance.autoFeeder.isActive()
			|| instance.netherRoofAssist != null && instance.netherRoofAssist.isActive();
	}

    /** Live input/view/inventory controllers, including helpers absent from older status fields. */
    public static java.util.Map<String,Boolean> idleActivities(Minecraft c){
        var result=new java.util.LinkedHashMap<String,Boolean>();
        if(instance==null){result.put("kit_unavailable",true);return result;}
        result.put("navigation",instance.controller!=null&&instance.controller.isActive());
        result.put("navigation_logout",instance.controller!=null&&instance.controller.hasPendingLogout());
        result.put("borer",instance.tunnelBorer!=null&&instance.tunnelBorer.isActive());
        result.put("surround",instance.autoSurround!=null&&instance.autoSurround.isActive());
        result.put("feeder",instance.autoFeeder!=null&&instance.autoFeeder.isActive());
        result.put("planter",instance.autoPlanter!=null&&instance.autoPlanter.isActive());
        result.put("chopper",instance.autoChopper!=null&&instance.autoChopper.isActive());
        result.put("nearby_pickup",NEARBY_PICKUP.isActive());
        result.put("fisher",instance.autoFisher!=null&&instance.autoFisher.isActive());
        result.put("nether_roof",instance.netherRoofAssist!=null&&instance.netherRoofAssist.isActive());
        result.put("brawler",instance.piglinBrawler!=null&&instance.piglinBrawler.isActive());
        result.put("brawler_view",instance.piglinBrawler!=null&&instance.piglinBrawler.hasLook());
        result.put("guard_view",borerCombatLook(c)!=null);
        result.put("machine_printer",instance.machineBuilder!=null&&instance.machineBuilder.isPlacing());
        result.put("projection_build",instance.projectionBuildJob!=null&&instance.projectionBuildJob.isActive());
        result.put("concrete",instance.concreteMaker!=null&&instance.concreteMaker.isActive());
        result.put("structure_guide",instance.structureGuide!=null&&instance.structureGuide.isActive());
        result.put("area_pick",instance.pickingAreaCorner!=0);
        result.put("material_task",dev.twob2tkit.material.MaterialJobs.snapshot().get("occupied").getAsBoolean());
        result.put("caretaker_task",dev.twob2tkit.material.CaretakerJobs.occupied());
        result.put("container_restock",instance.config.autoRestockFromOpenedContainers&&c.player!=null
            &&c.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>
            &&(c.player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu
                ||c.player.containerMenu instanceof net.minecraft.world.inventory.ShulkerBoxMenu
                ||c.player.containerMenu instanceof net.minecraft.world.inventory.HopperMenu)
            &&(instance.autoFisher==null||!instance.autoFisher.isDepositing()));
        return result;
    }

	/** 紧急停止并排队离线。 */
	public static void safeLogout(Minecraft client, String reason) {
		if (instance == null || client == null) return;
        if(dev.twob2tkit.combat.EmergencyExit.active())return;
        if(client.player!=null&&client.player.getHealth()<14){dev.twob2tkit.combat.EmergencyExit.begin(client,reason);return;}
		emergencyStop(reason);
		instance.controller.requestLogout(reason);
		if (client.player != null) {
			client.player.sendSystemMessage(Component.literal("[twob2tkit] " + reason).withColor(0xFF5555));
		}
	}

	/** 热加载或恢复内置盾构引擎。 */
	public static TunnelBorer.ReloadResult reloadBorerRuntime(Minecraft client, boolean installBundled) {
		if (instance == null || instance.tunnelBorer == null) {
			return new TunnelBorer.ReloadResult(false, "twob2tkit 尚未初始化");
		}
        if(dev.twob2tkit.combat.EmergencyExit.held(client)||dev.twob2tkit.automation.AutomationBridge.guardBusy())
            return new TunnelBorer.ReloadResult(false,"防护或安全离线锁生效中，稍后再热更新");
        if(client.player!=null&&(client.player.getHealth()<19||KitKeys.manualMovementDown(client)||client.player.isUsingItem()
            ||client.player.containerMenu!=client.player.inventoryMenu))return new TunnelBorer.ReloadResult(false,"请在满血附近、停止手动操作并关闭容器后热更新");
        var job=buildJob();
        try {
            if(job!=null)job.prepareRuntimeReload(client);
            var result=installBundled?instance.tunnelBorer.installBundledUpdate(client):instance.tunnelBorer.reload(client);
            if(job!=null)job.runtimeReloaded();
            return result;
        }catch(Exception e){return new TunnelBorer.ReloadResult(false,"热更新暂缓："+e.getMessage());}
	}

	/** 开始巡航前停冲突模块。 */
	public static void prepareForCruise(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.userTaskStarting(client);
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null) return;
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始巡航");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始巡航");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始巡航");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始巡航");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始巡航");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始巡航");
		if (instance.netherRoofAssist != null && instance.netherRoofAssist.isActive()) {
			instance.netherRoofAssist.stop(client, "开始巡航");
		}
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始巡航");
		}
	}

	/** 开始投影建造前停冲突模块。 */
	public static void prepareForMachine(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.userTaskStarting(client);
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始投影建造");
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始投影建造");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始投影建造");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始投影建造");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始投影建造");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始投影建造");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始投影建造");
	}

	/** 开始盾构前停冲突模块。 */
	public static void prepareForBorer(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.userTaskStarting(client);
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始盾构");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始盾构");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始盾构");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始盾构");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始盾构");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始盾构");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始盾构");
		}
	}

	/** 打开或关闭主界面（模块栏或分页）。 */
	public static void openGui(Minecraft client) {
		if (client.player == null) return;
		if (client.gui.screen() instanceof KitHudScreen) {
			client.gui.setScreen(null);
			return;
		}
		if (client.gui.screen() == null) {
			client.gui.setScreen(new KitWorkspaceScreen(instance.config, instance.controller));
		}
	}

	/** 热键开关盾构。 */
	public static void toggleBorer(Minecraft client) {
		if (instance == null || client.player == null) return;
		if (!instance.tunnelBorer.isActive() && TunnelBorer.reportManualStartBlocked(client)) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始盾构，已停巡航");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始盾构，已停围箱");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始盾构，已停喂养");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始盾构，已停种田");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始盾构，已停挖树");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始盾构，已停钓鱼");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始盾构，已停建造");
		}
		instance.tunnelBorer.toggle(client);
	}

	/** 沿挖矿原路返回起点。 */
	public static void goBorerHome(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if (instance == null || client.player == null || instance.tunnelBorer == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "盾构回家，已停巡航");
		instance.tunnelBorer.goHome(client);
	}

	/** 沿走过的路飞回记下的地狱门。 */
	public static void goNetherPortal(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if (instance == null || client.player == null || instance.tunnelBorer == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "回地狱门，已停巡航");
		if (instance.netherRoofAssist != null && instance.netherRoofAssist.isActive()) {
			instance.netherRoofAssist.stop(client, "回地狱门");
		}
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "回地狱门");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "回地狱门");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "回地狱门");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "回地狱门");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "回地狱门");
		}
		instance.tunnelBorer.goToPortal(client);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}

	/** 热键开关围箱（同 tick 去重）。 */
	public static void toggleSurround(Minecraft client) {
		if (instance == null || client.player == null) return;
		int tick = client.player.tickCount;
		if (instance.lastSurroundToggleTick == tick) return;
		instance.lastSurroundToggleTick = tick;
		if (instance.autoSurround.isActive()) {
			instance.autoSurround.stop(client, "按键停止");
			return;
		}
		startSurround(client, AutoSurround.Mode.fromConfig(instance.config.surroundMode));
	}

	/** 按模式开始围箱（可停盾构）。 */
	public static void startSurround(Minecraft client, AutoSurround.Mode mode) {
		startSurround(client, mode, true);
	}

	/** 盾构遇苦力怕时跟脚围箱，不停盾构。 */
	public static void startSurroundFromBorer(Minecraft client) {
		startSurround(client, AutoSurround.Mode.PLUS, false);
	}

	/** 开始围箱；stopBorer 控制是否停盾构。 */
	public static void startSurround(Minecraft client, AutoSurround.Mode mode, boolean stopBorer) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null || client.player == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始围箱，已停巡航");
		if (stopBorer && instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始围箱，已停盾构");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始围箱，已停喂养");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始围箱，已停种田");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始围箱，已停挖树");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始围箱，已停钓鱼");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始围箱，已停建造");
		}
		instance.autoSurround.start(client, mode);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}

	/** 热键开关喂养。 */
	public static void toggleFeeder(Minecraft client) {
		if (instance == null || client.player == null) return;
		int tick = client.player.tickCount;
		if (instance.lastFeederToggleTick == tick) return;
		instance.lastFeederToggleTick = tick;
		if (instance.autoFeeder.isActive()) {
			instance.autoFeeder.stop(client, "按键停止");
			return;
		}
		startFeeder(client);
	}

	/** 停下冲突后开始喂养。 */
	public static void startFeeder(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null || client.player == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始喂养，已停巡航");
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始喂养，已停盾构");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始喂养，已停围箱");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始喂养，已停种田");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始喂养，已停挖树");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始喂养，已停钓鱼");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始喂养，已停建造");
		}
		instance.autoFeeder.start(client);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}

	/** 热键开关种田。 */
	public static void togglePlanter(Minecraft client) {
		if (instance == null || client.player == null) return;
		int tick = client.player.tickCount;
		if (instance.lastPlanterToggleTick == tick) return;
		instance.lastPlanterToggleTick = tick;
		if (instance.autoPlanter.isActive()) {
			instance.autoPlanter.stop(client, "按键停止");
			return;
		}
		startPlanter(client);
	}

	/** 停下冲突后开始种田。 */
	public static void startPlanter(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null || client.player == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始种田，已停巡航");
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始种田，已停盾构");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始种田，已停围箱");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始种田，已停喂养");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始种田，已停挖树");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始种田，已停钓鱼");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始种田，已停建造");
		}
		instance.autoPlanter.start(client);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}

	/** 热键开关挖树。 */
	public static void toggleChopper(Minecraft client) {
		if (instance == null || client.player == null) return;
		int tick = client.player.tickCount;
		if (instance.lastChopperToggleTick == tick) return;
		instance.lastChopperToggleTick = tick;
		if (instance.autoChopper.isActive()) {
			instance.autoChopper.stop(client, "按键停止");
			return;
		}
		startChopper(client);
	}

	/** 停下冲突后开始挖树。 */
	public static void startChopper(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null || client.player == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始挖树，已停巡航");
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始挖树，已停盾构");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始挖树，已停围箱");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始挖树，已停喂养");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始挖树，已停种田");
		if (instance.autoFisher.isActive()) instance.autoFisher.stop(client, "开始挖树，已停钓鱼");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始挖树，已停建造");
		}
		instance.autoChopper.start(client);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}

	/** 热键开关钓鱼。 */
	public static void toggleFisher(Minecraft client) {
		if (instance == null || client.player == null) return;
		int tick = client.player.tickCount;
		if (instance.lastFisherToggleTick == tick) return;
		instance.lastFisherToggleTick = tick;
		if (instance.autoFisher.isActive()) {
            if(dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_FISHER_TOGGLE"))return;
			instance.autoFisher.stop(client, "按键停止");
			return;
		}
		startFisher(client);
	}

	/** 停下冲突后开始钓鱼。 */
	public static void startFisher(Minecraft client) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if(buildJob()!=null) buildJob().stop(client,"切换自动功能");
		if(concrete()!=null) concrete().stop(client,"切换自动功能");
		if (instance == null || client.player == null) return;
		if (instance.controller.isActive()) instance.controller.stop(client, "开始钓鱼，已停巡航");
		if (instance.tunnelBorer.isActive()) instance.tunnelBorer.stop(client, "开始钓鱼，已停盾构");
		if (instance.autoSurround.isActive()) instance.autoSurround.stop(client, "开始钓鱼，已停围箱");
		if (instance.autoFeeder.isActive()) instance.autoFeeder.stop(client, "开始钓鱼，已停喂养");
		if (instance.autoPlanter.isActive()) instance.autoPlanter.stop(client, "开始钓鱼，已停种田");
		if (instance.autoChopper.isActive()) instance.autoChopper.stop(client, "开始钓鱼，已停挖树");
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "开始钓鱼，已停建造");
		}
		instance.autoFisher.start(client);
		if (client.gui.screen() instanceof KitHudScreen) client.gui.setScreen(null);
	}
    /** Bridge verifies the exact idle lease before this narrow no-deposit activation. */
    public static void startIdleFisher(Minecraft client){
        if(instance!=null&&client.player!=null)instance.autoFisher.startIdleNoDeposit(client);
    }

	/** 热键开关村民扫描。 */
	public static void toggleVillagerScan(Minecraft client) {
		if (instance == null || instance.villagerScanner == null) return;
		if (client.player != null) {
			int tick = client.player.tickCount;
			if (instance.lastVillagerScanToggleTick == tick) return;
			instance.lastVillagerScanToggleTick = tick;
		}
		instance.villagerScanner.toggle(client);
	}

	/** 开始/停止键：优先停当前自动，否则恢复巡航。 */
	public static void toggleCruiseFromKey(Minecraft client) {
		if (instance == null || client.player == null) return;
        if(dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_START_STOP_KEY"))return;
		if (instance.netherRoofAssist != null && instance.netherRoofAssist.isActive()) {
			instance.netherRoofAssist.stop(client, "按键停止上顶");
			return;
		}
		if (instance.autoChopper.isActive()) {
			instance.autoChopper.stop(client, "按键停止挖树");
			return;
		}
		if (instance.autoFisher.isActive()) {
			instance.autoFisher.stop(client, "按键停止钓鱼");
			return;
		}
		if (instance.autoPlanter.isActive()) {
			instance.autoPlanter.stop(client, "按键停止种田");
			return;
		}
		if (instance.autoFeeder.isActive()) {
			instance.autoFeeder.stop(client, "按键停止喂养");
			return;
		}
		if (instance.autoSurround.isActive()) {
			instance.autoSurround.stop(client, "按键停止围箱");
			return;
		}
		if (instance.machineBuilder.isPlacing()) {
			instance.machineBuilder.cancel(client, "按键停止建造");
			return;
		}
		if (instance.controller.isActive()) {
			instance.controller.stop(client, "按键停止巡航");
			return;
		}
		if (NetherRoofAssist.inNether(client) && !NetherRoofAssist.onRoof(client.player)) {
			if (!instance.controller.resume(client)) {
				instance.controller.start(client, client.player.getX(), client.player.getZ(), NetherRoofAssist.underRoofCruiseY());
			}
			return;
		}
		if (instance.tunnelBorer.isActive()) {
			instance.tunnelBorer.stop(client, "按键停止盾构");
			return;
		}
		if (!instance.controller.resume(client)) {
			if (client.player != null) {
				client.player.sendSystemMessage(Component.literal("[twob2tkit] 还没有保存过目标，请先在界面填写坐标或按 "
					+ KitKeys.boundLabel(KitKeys.OPEN_GUI) + " 打开设置"));
			}
		}
	}

	/** 全息预览滚轮钩子（当前恒 false）。 */
	public static boolean handlePreviewScroll(double yoffset) {
		return false;
	}

	/** 由 Minecraft.tick HEAD mixin 调用：在玩家采样按键之前写入导航输入。 */
	public static void tickNavigation(Minecraft client) {
        if (instance == null || instance.controller == null) return;
        NEARBY_PICKUP.release(client);
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForManual(client);
        if(instance.handleHeldKeys(client))return;
        if(dev.twob2tkit.combat.EmergencyExit.tick(client))return;
        if(dev.twob2tkit.automation.AutomationBridge.yieldGuardToManualInput(client))return;
        dev.twob2tkit.automation.ProfessionalPrinter.recoverOwnedContainer(client);
		if (dev.twob2tkit.automation.AutomationBridge.beforeGuard(client)) {
            if(instance.projectionBuildJob.isActive()) instance.projectionBuildJob.pauseForDefense(client);
            if(instance.concreteMaker.isActive()) instance.concreteMaker.pause(client);
            return;
        }
        if (dev.twob2tkit.automation.AutomationBridge.beforeInput(client)) return;
        if(instance.projectionBuildJob.isActive()) { instance.projectionBuildJob.tick(client); return; }
        if(instance.concreteMaker.isActive()) { instance.concreteMaker.tick(client); return; }
		handleAreaPick(client);
		if (client.player != null && client.player.isDeadOrDying()) {
			freezeForDeath(client);
			return;
		}
		if (instance.machineBuilder.isPlacing()) return;
		if (instance.piglinBrawler != null && instance.piglinBrawler.isActive()) {
			instance.piglinBrawler.tick(client);
			return;
		}
		boolean otherAuto = dev.twob2tkit.automation.GravelCollector.isActive()
			|| instance.tunnelBorer.isActive()
			|| instance.autoSurround.isActive()
			|| instance.autoFeeder.isActive()
			|| instance.autoPlanter.isActive()
			|| instance.autoChopper.isActive()
			|| instance.autoFisher.isActive()
			|| instance.netherRoofAssist != null && instance.netherRoofAssist.isActive()
			|| instance.controller.isActive();
		if (instance.piglinBrawler != null && instance.piglinBrawler.tickGhastGuard(client, !otherAuto)) return;
        if (NEARBY_PICKUP.isActive()) {
            if (otherAuto) NEARBY_PICKUP.stop(client,"其它移动任务接管");
            else if (client.gui.screen()==null) { NEARBY_PICKUP.tick(client); return; }
        }
		if (instance.tunnelBorer.isActive()) {
			instance.tunnelBorer.tick(client);
			return;
		}
		if (instance.autoSurround.isActive()) return;
		if (instance.autoFeeder.isActive()) {
			instance.autoFeeder.tick(client);
			return;
		}
		if (instance.autoPlanter.isActive()) {
			instance.autoPlanter.tick(client);
			return;
		}
		if (instance.autoChopper.isActive()) {
			instance.autoChopper.tick(client);
			return;
		}
		if (instance.autoFisher.isActive()) {
			instance.autoFisher.tick(client);
			return;
		}
		if (instance.netherRoofAssist != null && instance.netherRoofAssist.isActive()) {
			instance.netherRoofAssist.tick(client);
			return;
		}
		instance.controller.tick(client);
	}

	/** 按优先级把当前模块的朝向再写回。 */
	public static void reapplyNavigationRotation(Minecraft client) {
        if(dev.twob2tkit.combat.EmergencyExit.reapply(client))return;
		if (instance == null || instance.controller == null) return;
		if (client.player != null && client.player.isDeadOrDying()) return;
        if(dev.twob2tkit.automation.AutomationBridge.idleManualHolding(client))return;
		if (borerCombatLook(client) != null) { instance.tunnelBorer.reapplyLook(client); return; }
        if(dev.twob2tkit.automation.AutomationBridge.reapplySupplyLook(client))return;
		if(instance.projectionBuildJob.isActive()){instance.projectionBuildJob.reapply(client);return;}
		if (instance.piglinBrawler != null && instance.piglinBrawler.hasLook()) {
			instance.piglinBrawler.reapplyLook(client);
			return;
		}
		if (instance.machineBuilder.isPlacing()) return;
		if (instance.tunnelBorer.isActive()) {
			instance.tunnelBorer.reapplyLook(client);
			return;
		}
		if (instance.autoSurround.isActive()) return;
		if (instance.autoFeeder != null && instance.autoFeeder.isActive()) {
			instance.autoFeeder.reapplyLook(client);
			return;
		}
		if (instance.autoPlanter != null && instance.autoPlanter.isActive()) {
			instance.autoPlanter.reapplyLook(client);
			return;
		}
		if (instance.autoChopper != null && instance.autoChopper.isActive()) {
			instance.autoChopper.reapplyLook(client);
			return;
		}
		if (instance.autoFisher != null && instance.autoFisher.isActive()) {
			instance.autoFisher.reapplyLook(client);
			return;
		}
		if (instance.netherRoofAssist != null && instance.netherRoofAssist.isActive()) {
			instance.netherRoofAssist.reapplyLook(client);
			return;
		}
		if (instance.piglinBrawler != null && instance.piglinBrawler.isActive()) {
			instance.piglinBrawler.reapplyLook(client);
			return;
		}
		instance.controller.reapplyNavigationRotation(client);
	}
	public static dev.twob2tkit.runtime.api.RotationAim.Look borerCombatLook(Minecraft client) {
		if (instance == null || instance.tunnelBorer == null || client.player == null || client.player.isDeadOrDying() || client.gui.screen() != null) return null;
		return instance.tunnelBorer.combatLook(client);
	}
	public static void combatViewRendered(Minecraft client, dev.twob2tkit.runtime.api.RotationAim.Look view) {
		if (instance != null && instance.tunnelBorer != null) instance.tunnelBorer.combatViewRendered(client, view);
	}
	public static boolean prepareBowRelease(Minecraft client, net.minecraft.world.entity.player.Player player) {
		if (instance == null || instance.tunnelBorer == null || player != client.player || !player.getUseItem().is(net.minecraft.world.item.Items.BOW)) return true;
		return instance.tunnelBorer.prepareBowRelease(client);
	}

	/** 关掉区域预览框。 */
	public static void dismissAreaPreview() {
		if (instance != null && instance.tunnelBorer != null) {
			instance.tunnelBorer.dismissAreaPreview();
		}
	}

	/** 进入下次左键标点 A/B。 */
	public static void beginPickingArea(Minecraft client, int corner) {
        dev.twob2tkit.automation.AutomationBridge.preemptIdleForPlayer(client,"FORMAL_KIT_INPUT");
		if (instance == null) return;
		instance.pickingAreaCorner = corner == 2 ? 2 : 1;
		BorerAreaMarks.tell(client, corner == 2
			? "看向目标方块后点左键，设为区域点B（最远 " + BorerAreaMarks.PICK_RANGE + " 格）"
			: "看向目标方块后点左键，设为区域点A（最远 " + BorerAreaMarks.PICK_RANGE + " 格）");
	}

	/** 正在标的角：0 无，1=A，2=B。 */
	public static int pickingAreaCorner() {
		return instance == null ? 0 : instance.pickingAreaCorner;
	}

	/** 消费左键把准星方块写入点 A/B。 */
	private static void handleAreaPick(Minecraft client) {
		if (instance == null || instance.pickingAreaCorner == 0 || client == null) return;
		if (client.gui.screen() != null || client.player == null || client.options == null) return;
		if (!client.options.keyAttack.consumeClick()) return;
		BlockPos hit = BorerAreaMarks.lookBlock(client);
		if (hit == null) {
			BorerAreaMarks.tell(client, "准星没有方块，再看远一点或输入坐标");
			return;
		}
		int corner = instance.pickingAreaCorner;
		instance.pickingAreaCorner = 0;
		if (corner == 2) BorerAreaMarks.setB(instance.config, hit);
		else BorerAreaMarks.setA(instance.config, hit);
		client.options.keyAttack.setDown(false);
		BorerAreaMarks.tell(client, (corner == 2 ? "点B " : "点A ") + hit.getX() + " " + hit.getY() + " " + hit.getZ()
			+ "  " + BorerAreaMarks.sizeLabel(instance.config));
	}
}
