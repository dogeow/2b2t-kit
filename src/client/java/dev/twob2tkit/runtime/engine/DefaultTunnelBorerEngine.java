package dev.twob2tkit.runtime.engine;

import com.mojang.blaze3d.platform.InputConstants;
import dev.twob2tkit.runtime.api.BorerEngine;
import dev.twob2tkit.runtime.api.BorerHost;
import dev.twob2tkit.runtime.api.RotationAim;

import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 热加载盾构机：找矿、挖通道、封液体、拾取勾选矿种掉落物。 */
public final class DefaultTunnelBorerEngine implements BorerEngine {
	private static final Logger LOGGER = LoggerFactory.getLogger("twob2tkit/Borer");
	private static final String RUNTIME_VERSION = EngineBuildVersion.VALUE;
	private final BorerHudFrameLimiter hudFrames = new BorerHudFrameLimiter();
    private final LoadedSquidSurvey loadedSquidSurvey=new LoadedSquidSurvey();
    private final LoadedVehicleSurvey loadedVehicleSurvey=new LoadedVehicleSurvey();
    private final LoadedHostileSurvey loadedHostileSurvey=new LoadedHostileSurvey();
    private final LoadedSpawnerSurvey loadedSpawnerSurvey=new LoadedSpawnerSurvey();
    private final LoadedVillagerEvents loadedVillagerEvents=new LoadedVillagerEvents();
    private final LocalFarmMelee localFarmMelee=new LocalFarmMelee();
    private final MeteorFarmAssist meteorFarmAssist=new MeteorFarmAssist();
    private final ResidentPotionTreatment residentPotionTreatment=new ResidentPotionTreatment();
    final BorerSurroundWait surroundWait = new BorerSurroundWait();
	final BorerMiningConfirmation miningConfirmation = new BorerMiningConfirmation();
	final BorerStepCycle stepCycle = new BorerStepCycle();
	final BorerMiningModules miningModules = new BorerMiningModules();
	boolean areaInstantRebreakRequested() { return mode == Mode.AREA && miningModules.instantRebreakRequested(); }
    private final RecoveryAscent recoveryAscent = new RecoveryAscent();
    private final IdleThermalAscent idleThermalAscent = new IdleThermalAscent();
	private static final int CLEAR_CONFIRM_TICKS = 3;
	private static final int MOVEMENT_RECOVERY_TICKS = 40;
	private static final int MOVEMENT_TIMEOUT_TICKS = 120;
	static final int ROUTE_TIMEOUT_TICKS = 80;
	private static final int MINING_RETRY_TICKS = 40;
	private static final int MINING_STALL_TICKS = 200;
	private static final int DIAGNOSTIC_INTERVAL_TICKS = 40;
	static final int LAVA_TURN_COOLDOWN_TICKS = 20;
	static final int LAVA_LOOK_BLOCKS = 16;
	static final int LAVA_CONTACT_ESCAPE_TICKS = 80;
	private static final int SIDE_WALL_SUPPRESS_TICKS = 20;
	private static final int STALLED_BLOCK_SUPPRESS_TICKS = 60;

	/** 盾构运行模式：向前挖 / 向下挖 / 找矿 / 区域挖。 */
	public enum Mode {
		FORWARD("向前挖"),
		DOWN("向下挖"),
		ORE("自动找矿"),
		AREA("区域挖");

		final String label;

		Mode(String label) {
			this.label = label;
		}

		/** 从配置字符串解析；非法则用默认。 */
		static Mode fromConfig(String value) {
			try {
				return value == null ? FORWARD : valueOf(value);
			} catch (IllegalArgumentException ignored) {
				return FORWARD;
			}
		}
	}

	/** 垂直接近阶段：准备、前进、上爬、下挖。 */
	public enum VerticalMove {
		NONE,
		PREPARE,
		ADVANCE,
		UP,
		DOWN
	}

	final BorerHost host;
	final CaptureTargetProtection captureProtection = new CaptureTargetProtection();
    final EmptyBoatRecovery emptyBoatRecovery=new EmptyBoatRecovery();
    final ShulkerCartUnload shulkerCartUnload=new ShulkerCartUnload();
    final ChannelWaterPlacement channelWaterPlacement=new ChannelWaterPlacement();
    final GuardMagmaSneak guardMagmaSneak=new GuardMagmaSneak();
	private final SceneryExplorer scenery = new SceneryExplorer(this);
	final BorerLoot loot = new BorerLoot(this);
	final BorerWalkRoute walkRoute = new BorerWalkRoute(this);
	private RotationAim.Look oreMoveLook;
	private final BorerOreCenteringFlight oreCenteringFlight = new BorerOreCenteringFlight(
		BorerFlight::readFlightSpeed, BorerFlight::writeFlightSpeed);
	private boolean oreCenteringThisTick;
	private boolean oreCenteringSpeedUnavailable;
	private final BorerLavaPotion lavaPotion = new BorerLavaPotion();
	final BorerOreTunnel oreTunnel = new BorerOreTunnel(this);
	final BorerHome home = new BorerHome(this);
	final BorerHomeFlight pocketFlight = new BorerHomeFlight(this);
	final BorerMobs mobs = new BorerMobs(this);
	final BorerEngagement engagement = new BorerEngagement();
	final BorerOreScan ores = new BorerOreScan(this);
	final BorerArea area = new BorerArea(this);
	final BorerAreaRunner areaRunner = new BorerAreaRunner(this);
	boolean standaloneGuard;
    private boolean standaloneGuardEnabled;
	final BorerRangedCombat rangedCombat = new BorerRangedCombat(this);
	private final BorerMeteorAutomation meteorAutomation = new BorerMeteorAutomation();
	private final BorerMealPolicy mealPause = new BorerMealPolicy();
	BorerToolPolicy toolPolicy = BorerToolPolicy.DEFAULT;
	final BorerLiquids liquids = new BorerLiquids(this);
	final BorerVertical vertical = new BorerVertical(this);
	final BorerPreview preview = new BorerPreview(this);
	final BorerPlace place = new BorerPlace(this);
	final BorerCorridor corridor = new BorerCorridor(this);
	boolean active;
	Mode mode = Mode.FORWARD;
	Direction forward = Direction.SOUTH;
	/** 选出当前挖块时的通道朝向。找矿每 tick 拧向矿之后仍用这个数判断侧壁。 */
	private Direction corridorHeading;
	/** 选出当前挖块时的身体所在列。贴坑沿或跨格后仍用它判断这块是否属于通道。 */
	private BlockPos corridorOrigin;
	int turnCooldown;
	boolean lastTurnClockwise = true;
	boolean turnedThisTick;
	String status = "";
	private int statusColor = 0xFFFF55;
	private String lastHudAction = "";
	private String lastHudDetail = "";
	BlockPos currentTarget;
	int clearConfirmTicks;
	private int pauseTicks;
	int dropWait;
	boolean holdingShield;
	boolean retreating;
	boolean combatApproaching;
	private int combatPauseTicks;
	BlockPos oreTargetPos;
	BlockPos sideOreTargetPos;
	int oreScanCooldown;
	BlockPos oreScanCenter;
	String oreScanWantedKey;
	int oreScanLayerCursor;
	int oreScanCheckedBlocks;
	int liquidSettleTicks;
	int liquidSealFails;
	BlockPos liquidSealFailPos;
	int lavaBypassTicks;
	int lavaContactTicks;
	BlockPos sealTarget;
	final Map<BlockPos, Block> protectedSealBlocks = new HashMap<>();
	boolean frontOccluded;
	int occludedTicks;
	int areaStallTicks;
	final Map<BlockPos, Long> blockedOreTargets = new HashMap<>();
	/** 普通挡路短期失败记忆；保留矿点，但不在下一 tick 原样重选同一块。 */
	private final Map<BlockPos, Long> suppressedMiningTargets = new HashMap<>();
	private final BorerReappearance reappearance = new BorerReappearance();
	/** 真实准星连续未命中的目标；跨 clear/reselect 保留，避免矿石永远达不到超时。 */
	private BlockPos aimMissTarget;
	private int aimMissTicks;
	Vec3 lastForwardPosition;
	boolean attemptedForward;
	int noMovementTicks;
	BlockPos lastMiningTarget;
	int miningTargetTicks;
	int miningRetryCount;
	int lastDestroyStage = -1;
	boolean lastClickWasInsta;
	private final BorerMineTimings mineTimings = new BorerMineTimings();
	private String timingKey;
	private int timingTicks;
	private boolean timingHeld;
	private boolean timingActive;
	private boolean timingVanillaInsta;
	private float timingProgress;
	boolean miningSelectedOre;
	private boolean lastMinedWasCoal;
	private boolean lastMinedWasQuartz;
	String pendingLogoutReason;
	OreTarget lastMinedOre;
	VerticalMove verticalMove = VerticalMove.NONE;
	/** 卡住后补出的前方落脚列；短时间优先走上去，避免下一拍规划又抢走 W。 */
	BlockPos descentBridgeTarget;
	int descentBridgeAdvanceTicks;
	String routeIssue = "";
	BlockPos jumpOrigin;
	int jumpPressTicks;
	int jumpRetryCooldownTicks;
	int jumpAttempts;
	int flyToggleCooldown;
	boolean meteorFlightHeldByEngine;
	private boolean disconnecting;
	BlockPos escapeShaft;
	int shaftScanTicks;
	BlockPos forcedTallObstacleLower;
	/** 找矿时前方液体的绕行点；有值时朝向跟着它，而不是直指矿脉。 */
	BlockPos liquidDetourPos;
	private int diagnosticTicks;
	int discardCooldown;
	/** 刚朝后扔过废石，这几拍不前进，免得踩进掉落物。 */
	int discardPauseTicks;
	private double prevSteerAlong = Double.NaN;
	private double prevSteerSide = Double.NaN;
	private double prevSteerDist = Double.NaN;
	final BorerTrail trail = new BorerTrail();
	String stopSafetyNote="";
	boolean goingHome;
	boolean showingHomeRoute;
	boolean showingShaftPreview;
	/** 预览确认后再开挖时沿用第一次按 B 的朝向，不跟当前视角。 */
	boolean keepPreviewHeading;
	boolean showingAreaPreview;
	/** Session-only visibility; persisted area/project data must not resurrect an idle outline. */
	boolean areaOutlineVisible;
	BlockPos areaMin;
	BlockPos areaMax;
	boolean areaBoundedDown;
	Direction areaStripAxis;
	BlockPos areaWalkTarget;
	BlockPos areaShaftColumn;
	boolean areaRelocating;
	boolean returningToPortal;
	private boolean wasInNether;
	private boolean netherObserverReady;
	private int portalScanTicks;
	int portalReturnLogTicks;
	BlockPos lastLoggedHomeDest;
	boolean lastLoggedHomeMoving;

	/** 绑定稳定宿主提供的设置与围箱接口。 */
	public DefaultTunnelBorerEngine(BorerHost host) {
		this.host = host;
	}

	/** 当前热加载引擎版本号。 */
	private final dev.twob2tkit.runtime.api.BuildNavigation navigation=new DefaultBuildNavigation();
	public dev.twob2tkit.runtime.api.BuildNavigation buildNavigation(){return navigation;}
	@Override
	public String runtimeVersion() {
		return RUNTIME_VERSION;
	}

	/** 新增 BuildNavigation 类型（宿主 API 3）；旧核心需要一次完整更新。 */
	@Override
	public int requiredHostApiVersion() {
		return 3;
	}

	/** 盾构机是否正在运行。 */
	@Override
	public boolean isActive() {
		return active || scenery.active();
	}
	@Override public boolean ownsMining() { return active && (mode==Mode.AREA ? areaRunner.ownsMining() : mode==Mode.ORE && oreTunnel.ownsMining()); }
	@Override public boolean isSceneryActive() { return scenery.active(); }
	@Override public String sceneryStatus() { return scenery.status(); }
	@Override public boolean startScenery(Minecraft client, int radius, boolean resume) {
		if (active) stop(client, "开始风景预加载");
		return client.player!=null && scenery.start(client,radius,resume,client.player.getX(),client.player.getZ(),false);
	}
	@Override public boolean startSceneryAt(Minecraft client, int radius, double x, double z) {
		if (active || scenery.active()) return false;
		return scenery.start(client,radius,false,x,z,false);
	}
	@Override public boolean expandScenery(Minecraft client, int radius) {
		if (active || scenery.active()) return false;
		return scenery.start(client,radius,false,0,0,true);
	}

	@Override public boolean isManagingInventory() { return active && mode == Mode.AREA && areaRunner.managingInventory(); }

	/** 当前模式内部名：FORWARD / DOWN / ORE。 */
	@Override
	public String modeName() {
		return scenery.active() ? "SCENERY" : mode.name();
	}

	/** 最近一条给玩家看的状态说明。 */
	@Override
	public String status() {
		return idleThermalAscent.active() ? "待机烫伤：正在升离热源" : scenery.active() ? scenery.status() : status;
	}

	/** 按指定模式启动，并重置挖矿、找矿和拾取状态。 */
	@Override
	public void start(Minecraft client, String modeName) {
		if (client.player == null || client.level == null) return;
		restorePersistentState(client);
		if (!trail.matchesWorld(client)) { message(client, "当前世界的挖矿路线读取失败，未启动"); return; }
		if (scenery.active()) scenery.stop(client, "开始挖掘，停止风景预加载");
		surroundWait.reset();
		disconnecting = false; // Minecraft may have discarded an old world's queued tasks during disconnect.
		standaloneGuard = false;
		mealPause.reset();
		engagement.clear();
		walkRoute.clear(); oreMoveLook = null;
		rangedCombat.handoff(client);
		Mode mode = Mode.fromConfig(modeName);
		if (mode == Mode.AREA && !prepareArea(client)) return;
		boolean preserveSpeedMine = false;
		try { preserveSpeedMine = mode == Mode.AREA && host.supportsDirectAreaMining(); } catch (LinkageError oldHost) { /* Legacy click path stays exclusive. */ }
		try { fileLog(client, "mining-module-lease paused=" + miningModules.acquire(preserveSpeedMine)
			+ " areaSpeedMine=" + preserveSpeedMine); }
		catch (IllegalStateException error) { message(client, error.getMessage()); return; }
		miningConfirmation.reset();
		stepCycle.reset();
		host.prepareForBorer(client);
		this.mode = mode;
		host.setBorerLastMode(mode.name());
		host.saveSettings();
		if (keepPreviewHeading) {
			forward = BorerShaftPolicy.headingForPreview(forward, headingFromConfig(client.player));
		} else if (mode == Mode.AREA && areaStripAxis != null) {
			forward = areaStripAxis;
		} else {
			forward = headingFromConfig(client.player);
		}
		keepPreviewHeading = false;
		turnCooldown = 0;
		lastTurnClockwise = true;
		active = true;
		pauseTicks = 4;
		dropWait = 0;
		holdingShield = false;
		combatPauseTicks = 0;
		lavaContactTicks = 0;
		currentTarget = null;
		corridorHeading = null;
		corridorOrigin = null;
		clearConfirmTicks = 0;
		oreTargetPos = null;
		sideOreTargetPos = null;
		ores.resetState();
		ores.resetBlockedRouteSkips();
		liquidSettleTicks = 0;
		liquidSealFails = 0;
		liquidSealFailPos = null;
		lavaBypassTicks = 0;
		sealTarget = null;
		frontOccluded = false;
		occludedTicks = 0;
		blockedOreTargets.clear();
		suppressedMiningTargets.clear();
		reappearance.clear();
		fallingDodgeTicks = 0;
		vertical.resetAscent();
		aimMissTarget = null;
		aimMissTicks = 0;
		lastForwardPosition = client.player.position();
		attemptedForward = false;
		noMovementTicks = 0;
		lastMiningTarget = null;
		miningTargetTicks = 0;
		miningRetryCount = 0;
		lastDestroyStage = -1;
		lastClickWasInsta = false;
		miningSelectedOre = false;
		lastMinedOre = null;
		lastMinedWasCoal = false;
		lastMinedWasQuartz = false;
		loot.clearIgnored();
		verticalMove = VerticalMove.NONE;
		descentBridgeTarget = null;
		descentBridgeAdvanceTicks = 0;
		routeIssue = "";
		resetJumpControl();
		forcedTallObstacleLower = null;
		liquidDetourPos = null;
		flyToggleCooldown = 0;
		meteorFlightHeldByEngine = false;
		diagnosticTicks = 0;
		discardCooldown = 0;
		discardPauseTicks = 0;
		goingHome = false;
		showingHomeRoute = false;
		showingShaftPreview = false;
		showingAreaPreview = false;
		areaOutlineVisible = mode == Mode.AREA;
		areaWalkTarget = null;
		areaShaftColumn = null;
		areaRelocating = false;
		returningToPortal = false;
		pendingLogoutReason = null;
		escapeShaft = null;
		trail.loadPortalIfMissing(client);
		if (inNether(client) && trail.portal() != null) trail.ensureFirst(trail.portal());
		trail.beginMiningSession(client, client.player, inNether(client));
		status = "盾构机：" + mode.label;
		message(client, BorerChatPolicy.started(mode.label));
		mineTimings.load(client);
		resetMineTimingSample();
		area.reset();
		fileLog(client, "start mode=" + mode + " player=" + precisePosition(client.player)
			+ " forward=" + forward + " ore=" + host.borerOreTarget()
			+ (mode == Mode.AREA && areaMin != null && areaMax != null
				? " area=" + format(areaMin) + ".." + format(areaMax) + " bounded=" + areaBoundedDown
				: ""));
	}

	/** 停止盾构并松开所有按键。 */
	@Override
	public void stop(Minecraft client, String reason) {
		oreTunnel.clearClicks();
		lavaPotion.reset(client);
		oreCenteringFlight.release();
		vertical.releaseScaffold();
        guardMagmaSneak.close(client);
        idleThermalAscent.cancel(client,"stopped",false);
		hudFrames.clear();
		captureProtection.close();
		loadedVillagerEvents.workStopped(reason);
        localFarmMelee.close(host);
        meteorFarmAssist.close(Minecraft.getInstance(),true);
		stopSafetyNote="";
		home.reset();
		pocketFlight.close();
		oreTunnel.reset();
		ores.resetBlockedRouteSkips();
		stepCycle.reset();
		try { miningModules.release(); }
		catch (RuntimeException error) { fileLog(client, "mining-module-restore-failed " + error); }
		miningConfirmation.reset();
        recoveryAscent.cancel(client,"stopped");
        boolean wasStandaloneGuard=standaloneGuard;
        standaloneGuard=false;
		if (scenery.active()) { scenery.stop(client, reason); return; }
		mealPause.reset();
		engagement.clear();
		walkRoute.clear(); oreMoveLook = null;
		rangedCombat.handoff(client);
		areaRunner.stopInventory(client);
		if (mode == Mode.AREA) areaRunner.releaseFlight(client);
		mineTimings.save(client);
		resetMineTimingSample();
		trail.save(client);
		showingShaftPreview = false;
		showingAreaPreview = false;
		areaOutlineVisible = false;
		keepPreviewHeading = false;
		areaWalkTarget = null;
		areaShaftColumn = null;
		areaRelocating = false;
		area.reset();
		BorerScreenHudBridge.hide(host);
		if (mode != Mode.AREA) BorerFlight.restoreSpeed(client);
		resetSteer();
		if (!active) {
            if(wasStandaloneGuard){status="独立防护已停止："+reason;fileLog(client,"guard-stop reason="+reason);}
			releaseAll(client);
			restoreManualAttack(client);
			return;
		}
		active = false;
		currentTarget = null;
		corridorHeading = null;
		corridorOrigin = null;
		clearConfirmTicks = 0;
		dropWait = 0;
		oreTargetPos = null;
		sideOreTargetPos = null;
		ores.resetState();
		liquidSettleTicks = 0;
		liquidSealFails = 0;
		liquidSealFailPos = null;
		lavaBypassTicks = 0;
		sealTarget = null;
		frontOccluded = false;
		occludedTicks = 0;
		blockedOreTargets.clear();
		suppressedMiningTargets.clear();
		reappearance.clear();
		fallingDodgeTicks = 0;
		vertical.resetAscent();
		aimMissTarget = null;
		aimMissTicks = 0;
		lastForwardPosition = null;
		attemptedForward = false;
		noMovementTicks = 0;
		lastMiningTarget = null;
		miningTargetTicks = 0;
		miningRetryCount = 0;
		lastDestroyStage = -1;
		lastClickWasInsta = false;
		miningSelectedOre = false;
		lastMinedOre = null;
		lastMinedWasCoal = false;
		lastMinedWasQuartz = false;
		loot.clearIgnored();
		verticalMove = VerticalMove.NONE;
		descentBridgeTarget = null;
		descentBridgeAdvanceTicks = 0;
		routeIssue = "";
		resetJumpControl();
		forcedTallObstacleLower = null;
		liquidDetourPos = null;
		if (returningToPortal) meteorFlightHeldByEngine = false;
		else releaseMeteorFlightIfHeld(client);
		flyToggleCooldown = 0;
		diagnosticTicks = 0;
		discardCooldown = 0;
		discardPauseTicks = 0;
		goingHome = false;
		returningToPortal = false;
		pendingLogoutReason = null;
		escapeShaft = null;
		trail.save(client);
		if ("离开世界".equals(reason)) protectedSealBlocks.clear();
		releaseAll(client);
		restoreManualAttack(client);
		status = "已停止：" + reason;
		fileLog(client, "stop reason=" + reason);
		String chat=BorerChatPolicy.stopped(reason,stopSafetyNote);
		if(chat!=null)message(client,chat);
	}

	/** No usable reserve pickaxe: do not try mining a return route with a protected tool. */
	private boolean logoutIfToolsWorn(Minecraft client, LocalPlayer player) {
		if (!place.pickaxesExhausted(player)) return false;
		String reason = "所有镐均已达到防破门槛或被自动工具排除，没有可用备用镐，已停止挖矿并离线";
		fileLog(client, "tools-protected-logout " + toolPolicy.describe());
		stop(client, reason);
		disconnectFromServer(client, reason);
		return true;
	}

	/** Yield before any area/combat/navigation code can release Use or reselect a pick. */
	private boolean pauseForMeteorFood(Minecraft client, LocalPlayer player) {
		try {
			BorerMeteorAutomation.Meal meal = meteorAutomation.meal();
			boolean usingFood = player.isUsingItem() && player.getUseItem().has(DataComponents.FOOD);
			boolean entering = !mealPause.paused();
			boolean manualFood=player.getMainHandItem().has(DataComponents.FOOD)
				&&dev.twob2tkit.KitKeys.isPhysicallyDown(client,client.options.keyUse);
			BorerMealPolicy.Action action = mealPause.tick(meal.requested()||manualFood, meal.eating(), usingFood,
				player.getFoodData().getFoodLevel(), player.getHealth());
			if (action == BorerMealPolicy.Action.WORK) return false;
			if (action == BorerMealPolicy.Action.RESUME) {
				// Food ending does not confirm the death of an engaged hostile.
				fileLog(client, "meteor-eat-resume health=" + player.getHealth() + " hunger=" + player.getFoodData().getFoodLevel());
				return false;
			}
			if (entering) {
				rangedCombat.pauseForEating(client);
				// Stop only our shield use; an already-started food/AutoGap use must survive this tick.
				if (holdingShield && !usingFood) mobs.lowerShield(client);
				holdingShield = false;
				fileLog(client, "meteor-eat-pause " + meal.settings() + " nativeEating=" + meal.eating()
					+ " health=" + player.getHealth() + " hunger=" + player.getFoodData().getFoodLevel());
			}
			releaseMine(client); // Deliberately does NOT release Use or touch food/hotbar.
			client.options.keyShift.setDown(false);
			client.options.keySprint.setDown(false);
			player.setSprinting(false);
			attemptedForward = false; lastForwardPosition = player.position(); noMovementTicks = 0;
			miningTargetTicks = miningRetryCount = 0; lastDestroyStage = -1;
			resetMineTimingSample(); resetAimMissProgress();
			if (mode == Mode.AREA && !goingHome) areaRunner.suspendForEating(client, entering);
			else if (player.isInWater() || player.isInLava()) client.options.keyJump.setDown(true);
			status = "暂停挖矿，等待 Meteor 自动吃完成后继续";
			statusColor = 0x55FFFF;
			if (action == BorerMealPolicy.Action.BLOCKED) {
				fileLog(client, "meteor-eat-blocked " + meal.settings() + " nativeEating=" + meal.eating() + " usingFood=" + usingFood);
				stop(client, "Meteor 自动吃连续 10 秒未补充血量或饱食度，请检查食物、快捷栏空位或网络；已保留进度");
			}
			return true;
		} catch (IllegalStateException error) {
			fileLog(client, "meteor-eat-error " + error);
			stop(client, error.getMessage());
			return true;
		}
	}

	/** 挖满或镐坏了：优先沿路回家/飞回地狱门，到家后再下线。 */
	boolean finishSession(Minecraft client, LocalPlayer player, String reason, boolean logoutAfterHome) {
		if (goingHome) return false;
		if (!homeOnDone()) {
			stop(client, reason);
			if (logoutAfterHome) disconnectFromServer(client, reason);
			return true;
		}
		if (player != null) trail.record(client, player);
		restorePersistentState(client);
		if (inNether(client) && trail.portal() != null) trail.ensureFirst(trail.portal());
		boolean canReturn = trail.size() >= 2;
		if (!canReturn) {
			stop(client, reason + "，没有回家路线");
			if (logoutAfterHome) disconnectFromServer(client, reason);
			return true;
		}
		pendingLogoutReason = logoutAfterHome ? reason : null;
		boolean fly = inNether(client) && trail.portal() != null;
		if (fly) {
			if (!beginReturn(client, true)) { stop(client, reason + "，返程准备失败"); if (logoutAfterHome) disconnectFromServer(client, reason); return true; }
			enableMeteorFlight(player);
			status = reason + "，沿路飞回地狱门（" + trail.size() + " 个路点）";
		} else {
			if (!beginReturn(client, false)) { stop(client, reason + "，返程准备失败"); if (logoutAfterHome) disconnectFromServer(client, reason); return true; }
			status = reason + "，沿原路回家（" + trail.size() + " 个路点）";
		}
		message(client, status);
		fileLog(client, "finish-session fly=" + fly + " points=" + trail.size()
			+ " logout=" + logoutAfterHome + " reason=" + reason);
		return true;
	}

	/** 断开服务器连接（镐坏下线等）。 */
	void disconnectFromServer(Minecraft client, String reason) {
		if (disconnecting) return;
		var expectedLevel = client.level;
		var expectedConnection = client.getConnection();
		if (expectedLevel == null || expectedConnection == null) return;
		disconnecting = true;
		client.schedule(() -> {
			try {
				// A stale queued logout must not disconnect a newly joined world/session.
				if (client.level != expectedLevel || client.getConnection() != expectedConnection) return;
				Component title = Component.literal("twob2tkit 已安全离线");
				Component detail = Component.literal(reason);
				JoinMultiplayerScreen parent = new JoinMultiplayerScreen(new TitleScreen());
				DisconnectedScreen resultScreen = new DisconnectedScreen(parent, title, detail);
				if (client.level != null) {
					client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
					client.gui.setScreen(resultScreen);
				} else {
					client.disconnect(resultScreen, false);
				}
			} finally {
				disconnecting = false;
			}
		});
	}

	/** 运行中则停止。向下挖第一次只预览范围，再按一次才开挖。 */
	@Override
	public void toggle(Minecraft client) {
		if (isActive()) {
			stop(client, "按键停止");
			return;
		}
		Mode last = Mode.FORWARD;
		try {
			last = Mode.valueOf(host.borerLastMode());
		} catch (IllegalArgumentException ignored) {
		}
		if (last == Mode.DOWN && !showingShaftPreview) {
			preview.beginShaft(client);
			return;
		}
		if (last == Mode.AREA && !showingAreaPreview) {
			if (areaRunner.canResumeHere(client)) { start(client, last.name()); return; }
			preview.beginArea(client);
			return;
		}
		keepPreviewHeading = showingShaftPreview && last == Mode.DOWN;
		showingShaftPreview = false;
		showingAreaPreview = false;
		start(client, host.borerLastMode());
	}

	/** 区域挖启动前准备；失败返回 false。 */
	boolean prepareArea(Minecraft client) {
		if (!host.borerAreaSet()) {
			message(client, "先点两个角或输入两点坐标，再开始区域挖");
			return false;
		}
		if (BorerAreaPolicy.tooLarge(host.borerAreaAx(), host.borerAreaAz(), host.borerAreaBx(), host.borerAreaBz())) {
			message(client, "区域太大，最大 " + BorerAreaPolicy.MAX_SPAN + "×" + BorerAreaPolicy.MAX_SPAN);
			return false;
		}
		loadAreaFromHost(client.player != null ? headingFromConfig(client.player) : Direction.EAST);
		return true;
	}

	/** 从宿主读入区域两点。 */
	void loadAreaFromHost() {
		loadAreaFromHost(areaStripAxis != null ? areaStripAxis : Direction.EAST);
	}

	/** 从宿主读入区域两点。 */
	void loadAreaFromHost(Direction heading) {
		int ax = host.borerAreaAx();
		int ay = host.borerAreaAy();
		int az = host.borerAreaAz();
		int bx = host.borerAreaBx();
		int by = host.borerAreaBy();
		int bz = host.borerAreaBz();
		areaMin = new BlockPos(Math.min(ax, bx), Math.min(ay, by), Math.min(az, bz));
		areaMax = new BlockPos(Math.max(ax, bx), Math.max(ay, by), Math.max(az, bz));
		areaBoundedDown = BorerAreaPolicy.boundedDown(ay, by);
		areaStripAxis = BorerAreaPolicy.stripAxis(
			areaMin.getX(), areaMin.getZ(), areaMax.getX(), areaMax.getZ(), heading);
		areaWalkTarget = null;
		areaShaftColumn = null;
		areaRelocating = false;
		area.reset();
	}

	@Override
	/** 关掉区域黄框预览。 */
	public void dismissAreaPreview() {
		showingAreaPreview = false;
		areaOutlineVisible = false;
	}
	@Override public void previewArea(Minecraft client) {
		if (active && mode == Mode.AREA) { areaOutlineVisible = true; return; }
		if (!isActive()) preview.beginArea(client);
	}

	/** 下界一律飞行沿原路回去，不挖方块（镐坏了也能走已挖的巷道）。 */
	@Override
	public void goHome(Minecraft client) {
		if (client.player == null || client.level == null) return;
		if (inNether(client)) {
			goToPortal(client);
			return;
		}
		restorePersistentState(client);
		if (!trail.matchesWorld(client)) { status = "路线读取失败，未开始返回"; message(client, status); return; }
		if (!inNether(client)) trail.detachPortalAnchor();
		if (trail.size() < 2) {
			status = "没有可返回的挖矿路线（路点 " + trail.size() + "）";
			message(client, status);
			return;
		}
		if (!beginReturn(client, false)) return;
		status = "沿挖矿原路返回（" + trail.size() + " 个路点）";
		message(client, status);
		fileLog(client, "go-home points=" + trail.size());
	}

	@Override
	/** 开关回家路线显示。 */
	public void toggleHomeRoute(Minecraft client) {
		if (client.player == null || client.level == null) return;
		restorePersistentState(client);
		if (!trail.matchesWorld(client)) { status = "路线读取失败，未开始返回"; message(client, status); return; }
		if (!inNether(client)) trail.detachPortalAnchor();
		if (showingHomeRoute) {
			showingHomeRoute = false;
			status = "已关闭回家路线";
			message(client, status);
			return;
		}
		if (trail.size() < 2) {
			status = "没有挖矿路线可显示（路点 " + trail.size() + "）";
			message(client, status);
			return;
		}
		if (active) stop(client, "改为自己沿箭头回家");
		showingHomeRoute = true;
		status = "回家路线已打开，跟着金色箭头走，不自动走（" + trail.size() + " 个路点）";
		message(client, status);
	}

	@Override
	/** 是否正在显示回家路线。 */
	public boolean isShowingHomeRoute() {
		return showingHomeRoute;
	}

	/** 沿走过的巷道飞回记下的地狱门；没路线时只要有门也会直线飞并躲开岩浆。不挖方块。 */
	@Override
	public void goToPortal(Minecraft client) {
		if (client.player == null || client.level == null) return;
		observeWorld(client);
		restorePersistentState(client);
		if (trail.portal() == null) {
			BlockPos found = findNearbyPortal(client, client.player);
			if (found != null) trail.setPortal(client, found);
		}
		if (!inNether(client)) {
			status = "现在不在下界，没法飞回地狱门";
			message(client, status);
			return;
		}
		if (trail.portal() != null) trail.ensureFirst(trail.portal());
		trail.record(client, client.player);
		if (trail.portal() != null
			&& client.player.position().distanceToSqr(Vec3.atCenterOf(trail.portal())) <= 2.4 * 2.4) {
			status = "已经在地狱门旁";
			message(client, status);
			return;
		}
		if (trail.portal() == null && trail.size() < 2) {
			status = "还没有记下地狱门，也没有挖矿路线。穿过传送门后再挖，才会记路";
			message(client, status);
			return;
		}
		if (!beginReturn(client, true)) return;
		enableMeteorFlight(client.player);
		escapeShaft = BorerHazards.nearestSafeAscent(client, client.player, 12, 16);
		String dest = trail.portal() != null ? "地狱门 " + format(trail.portal()) : "挖矿起点";
		status = "飞行沿原路回" + dest + "（" + trail.size() + " 个路点），不挖方块。青色=路，绿色=无岩浆天井";
		message(client, status);
		fileLog(client, "go-portal points=" + trail.size()
			+ " portal=" + trail.portal()
			+ " first=" + trail.first()
			+ " last=" + trail.last()
			+ " shaft=" + escapeShaft
			+ " flying=" + isFlying(client.player)
			+ " meteor=" + BorerFlight.meteorFlightActive()
			+ " player=" + precisePosition(client.player));
	}

	/** 开始沿路回家或飞回门。 */
	private boolean beginReturn(Minecraft client, boolean flyToPortal) {
		stepCycle.reset();
		try { fileLog(client, "mining-module-lease paused=" + miningModules.acquire()); }
		catch (IllegalStateException error) { message(client, error.getMessage()); return false; }
		miningConfirmation.reset();
		if (scenery.active()) scenery.stop(client, "改为沿挖矿路线返回");
		rangedCombat.handoff(client);
		if (mode == Mode.AREA) { areaRunner.suspend(client); areaRunner.releaseFlight(client); areaRunner.reset(); }
		if (!active) {
			host.prepareForBorer(client);
			mode = Mode.fromConfig(host.borerLastMode());
			forward = headingFromConfig(client.player);
			active = true;
			pauseTicks = 2;
		}
		goingHome = true;
		returningToPortal = flyToPortal;
		trail.resetFollow();
		home.reset();
		pocketFlight.close();
		oreTunnel.reset();
		ores.resetBlockedRouteSkips();
		clearMiningTarget(client, "begin-return-home");
		loot.clear();
		oreTargetPos = null;
		sideOreTargetPos = null;
		portalReturnLogTicks = 0;
		lastLoggedHomeDest = null;
		noMovementTicks = 0;
		releaseMine(client);
		return true;
	}

	@Override
	/** 是否正在回家。 */
    public dev.twob2tkit.runtime.api.MapTaskView.Route mapReturnRoute(Minecraft client) {
        if (!trail.matchesWorld(client)) return null;
        return new dev.twob2tkit.runtime.api.MapTaskView.Route(trail.mapSegments(),
            isGoingHome() || isReturningToPortal() ? home.mapNext() : java.util.List.of());
    }

    @Override public dev.twob2tkit.runtime.api.MapTaskView.Scenery mapScenery(Minecraft client, dev.twob2tkit.runtime.api.MapTaskView.Area viewport) {
        return scenery.mapView(client, viewport);
    }

    @Override
	public boolean isGoingHome() {
		return active && goingHome;
	}

	@Override
	/** 是否正在回地狱门。 */
	public boolean isReturningToPortal() {
		return active && returningToPortal;
	}

	@Override
	/** 是否已记地狱门。 */
	public boolean hasNetherPortal() {
		return trail.portal() != null;
	}

	@Override
	/** 路点数量。 */
	public int trailLength() {
		return trail.size();
	}

	@Override public String journeyOrigin() { return trail.first() == null ? "" : format(trail.first()); }

	@Override
	/** 清路点但留门。 */
	public void clearTrailKeepPortal() {
		Minecraft client = Minecraft.getInstance();
		if (active) { status = "请先停止当前任务再开始新行程"; return; }
		if (client.player == null || client.level == null) { status = "请先进入世界"; return; }
		restorePersistentState(client);
		if (!trail.matchesWorld(client)) { status = "路线读取失败，原行程未更改"; return; }
		try {
			var backup = trail.startNewJourney(client.player.blockPosition());
			status = "旧行程已备份，新起点 " + format(trail.first());
			fileLog(client, "new-journey origin=" + format(trail.first()) + " backup=" + backup);
		} catch (java.io.IOException error) { status = "备份或保存失败，原行程未更改"; fileLog(client, "new-journey-failed " + error); }
		message(client, status);
	}

	@Override
	/** 导出路点快照字符串。 */
	public String exportTrailSnapshot() {
		return trail.snapshot();
	}

	@Override
	/** 导入路点快照。 */
	public void importTrailSnapshot(String snapshot) {
		trail.restore(snapshot);
	}

	@Override
	/** 从磁盘恢复路点/门。 */
	public void restorePersistentState(Minecraft client) {
		trail.loadIfEmpty(client);
	}

	@Override
	public boolean suspendStandaloneCombatForAirReturn(Minecraft c) {
		if (active || c.player == null || c.level == null) return false;
		// This owned ascent supersedes an older local recovery-ascent command.
		// Do not call tickStandaloneGuard(false): that method may run the old
		// recovery controller and block the new material navigator again.
		recoveryAscent.cancel(c,"superseded_by_owned_air_return");
		rangedCombat.handoff(c);
		if (standaloneGuard) { mobs.lowerShield(c); engagement.clear(); }
		standaloneGuard = false;
		return true;
	}

	@Override
	public boolean tickStandaloneGuard(Minecraft c, boolean enabled) {
        // The host explicitly sends false when emergency/manual control disarms
        // the guard. Do this before the active-miner early return, without reason-text heuristics.
        if(standaloneGuardEnabled&&!enabled){rangedCombat.end(c);idleThermalAscent.cancel(c,"guard_disabled",c.player!=null&&c.player.getHealth()<14);}
        LeafShearBatch.tick(c,enabled,active);
        guardMagmaSneak.tick(c,enabled&&!active);
        emptyBoatRecovery.tick(c,enabled&&!active);
        channelWaterPlacement.tick(c,enabled&&!active);
        captureProtection.tick(c,enabled&&!active);
        shulkerCartUnload.tick(c,enabled&&!active,captureProtection);
        standaloneGuardEnabled=enabled;
        if(!active && !enabled && recoveryAscent.tick(c))return true;
		if (active) { idleThermalAscent.cancel(c,"active_mining",false); return false; } // The running mining engine already owns this same combat object.
		if (!enabled || c.player == null || c.level == null || c.player.isDeadOrDying()) {
            idleThermalAscent.cancel(c,"guard_disabled",c.player!=null&&c.player.getHealth()<14);
			rangedCombat.end(c);
			if (standaloneGuard) { mobs.lowerShield(c); engagement.clear(); }
			standaloneGuard = false; return false;
		}
		if (c.gui.screen() != null) {
            idleThermalAscent.cancel(c,"interface",false);
			rangedCombat.pause(c);
			if (standaloneGuard) mobs.lowerShield(c);
			standaloneGuard = false; return false;
		}
        // Only the strictly scoped, grounded loopback trial owns this fixed melee station.
        // Health/manual/projectile failures release that lease before normal defense resumes.
        if(localFarmMelee.active()||meteorFarmAssist.active()){idleThermalAscent.cancel(c,"local_farm_station",false);if(meteorFarmAssist.active())status=meteorFarmAssist.status();standaloneGuard=false;return false;}
		engagement.update(c);
        if(rangedCombat.hasCreeperEmergency(c))idleThermalAscent.cancel(c,"creeper_emergency",true);
        else if(idleThermalAscent.tick(c)){standaloneGuard=true;return true;}
		var meal = meteorAutomation.meal();
		boolean usingFood=c.player.isUsingItem()&&c.player.getUseItem().has(DataComponents.FOOD);
		boolean manualFood=c.player.getMainHandItem().has(DataComponents.FOOD)
			&&dev.twob2tkit.KitKeys.isPhysicallyDown(c,c.options.keyUse);
		if (BorerMealPolicy.guardPause(meal.requested(),meal.eating(),usingFood,manualFood,
			rangedCombat.hasCreeperEmergency(c),rangedCombat.hasImmediateHostileThreat(c),
			c.player.getHealth(),c.player.getMaxHealth())) {
			rangedCombat.pauseForEating(c);
			standaloneGuard = true; pauseGuardMovement(c); return true;
		}
		standaloneGuard = true;
		boolean busy = rangedCombat.tick(c);
		if (!busy) { mobs.lowerShield(c); standaloneGuard = false; }
		return busy;
	}
	void pauseGuardMovement(Minecraft c) {
        // Preserve actual movement even if used with an older host lacking manual-takeover handling.
        for(var key: new net.minecraft.client.KeyMapping[]{c.options.keyUp,c.options.keyDown,c.options.keyLeft,c.options.keyRight,c.options.keyJump,c.options.keyShift,c.options.keySprint}){
            var bound=net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.getBoundKeyOf(key);
            boolean held=c.gui.screen()==null && c.isWindowActive() && bound.getType()==com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM
                && com.mojang.blaze3d.platform.InputConstants.isKeyDown(c.getWindow(),bound.getValue());
            key.setDown(held);
        }
        c.options.keyAttack.setDown(false);
		c.gameMode.stopDestroyBlock();
	}

	@Override
	/** Meteor 改朝向后再写回。 */
	public void reapplyLook(Minecraft client) {
		if (scenery.active()) { scenery.reapply(client); return; }
		if ((!active && !standaloneGuard) || client.player == null) return;
		if (mealPause.paused()) return;
		if (rangedCombat.reapply(client)) return;
		if (mode == Mode.ORE && !goingHome && oreMoveLook != null && client.gui.screen() == null && !client.options.keyAttack.isDown()) {
			RotationAim.apply(client.player, oreMoveLook); return;
		}
		if (goingHome) {
			home.reapplyLook(client);
			return;
		}
		if (mode == Mode.AREA) areaRunner.reapplyLook(client);
	}
	@Override public RotationAim.Look combatLook(Minecraft client) {
		return (!active && !standaloneGuard) || mealPause.paused() ? null : rangedCombat.visibleLook(client);
	}
	@Override public void combatViewRendered(Minecraft client, RotationAim.Look view) {
		if ((active || standaloneGuard) && !mealPause.paused()) rangedCombat.viewRendered(client, view);
	}
	@Override public boolean prepareBowRelease(Minecraft client) { return (!active && !standaloneGuard) || rangedCombat.prepareRelease(client); }

	/** 过门后立刻找附近地狱门，下界走动时持续记路。 */
	@Override
	public void observeWorld(Minecraft client) {
		loadedSquidSurvey.tick(client);
		loadedVehicleSurvey.tick(client);
		loadedHostileSurvey.tick(client);
		loadedSpawnerSurvey.tick(client);
		loadedVillagerEvents.tick(client);
        localFarmMelee.tick(client,host,()->rangedCombat.end(client));
        meteorFarmAssist.tick(client,host,()->rangedCombat.pause(client));
        residentPotionTreatment.tick(client);
		if (scenery.active()) return; // Do not let idle mining recovery rewrite the active scenery flight lease.
		if (client.player == null || client.level == null) {
			wasInNether = false;
			netherObserverReady = false;
			portalScanTicks = 0;
			return;
		}
		boolean nether = inNether(client);
		if (!trail.matchesWorld(client)) {
			showingHomeRoute = false;
			if (active) stop(client, "切换世界，已保存原挖矿行程");
			restorePersistentState(client);
			if (!trail.matchesWorld(client)) return;
			netherObserverReady = false;
		}
		if (!netherObserverReady) {
			netherObserverReady = true;
			wasInNether = nether;
			if (!active && BorerFlight.meteorFlightActive() != null) {
				recoverOreCenteringFlight(client);
				try { home.prepareFlight(client); areaRunner.prepareFlight(client); }
				catch (IllegalStateException e) { fileLog(client, "area-flight-recover-failed " + e.getMessage()); }
			}
			restorePersistentState(client);
			if (nether) {
				if (trail.portal() != null) trail.ensureFirst(trail.portal());
				portalScanTicks = 80;
				BlockPos found = findNearbyPortal(client, client.player);
				if (found != null) {
					boolean fresh = trail.portal() == null || trail.portal().distSqr(found) > 64.0;
					trail.setPortal(client, found);
					if (fresh) message(client, "已记下地狱门 " + format(found));
					portalScanTicks = 0;
				}
			}
			if (nether && !goingHome && !active && !showingHomeRoute) trail.recordIdle(client, client.player);
			presentHomeRouteIfNeeded(client);
			preview.presentShaftIfNeeded(client);
			preview.presentAreaIfNeeded(client);
			return;
		}
		if (!nether) {
			wasInNether = false;
			portalScanTicks = 0;
			if (!goingHome && !active && !showingHomeRoute) trail.recordIdle(client, client.player);
			presentHomeRouteIfNeeded(client);
			preview.presentShaftIfNeeded(client);
			preview.presentAreaIfNeeded(client);
			return;
		}
		boolean entered = !wasInNether;
		wasInNether = true;
		if (entered) {
			portalScanTicks = 80;
			BlockPos found = findNearbyPortal(client, client.player);
			if (found != null) {
				trail.setPortal(client, found);
				trail.record(client, client.player);
				status = "已记下地狱门 " + format(found);
				message(client, status);
				portalScanTicks = 0;
			}
		} else if (portalScanTicks > 0) {
			portalScanTicks--;
			if (portalScanTicks % 4 == 0) {
				BlockPos found = findNearbyPortal(client, client.player);
				if (found != null) {
					trail.setPortal(client, found);
					trail.record(client, client.player);
					status = "已记下地狱门 " + format(found);
					message(client, status);
					portalScanTicks = 0;
				}
			}
			if (portalScanTicks == 0 && trail.portal() == null) {
				trail.loadPortalIfMissing(client);
				if (trail.portal() != null) {
					trail.ensureFirst(trail.portal());
					message(client, "附近没找到新门，沿用上次地狱门 " + format(trail.portal()));
				}
			}
		}
		if (!goingHome && !active && !showingHomeRoute) trail.recordIdle(client, client.player);
		presentHomeRouteIfNeeded(client);
		preview.presentShaftIfNeeded(client);
		preview.presentAreaIfNeeded(client);
	}

	boolean waitForMiningConfirmation(Minecraft client) {
		int unconfirmed = miningConfirmation.count(client.level);
		int confirmationWait = miningConfirmation.update(unconfirmed);
		if (unconfirmed > 0) {
			releaseMine(client);
			client.options.keyShift.setDown(false);
			if (miningConfirmation.expired()) { stop(client, "服务器5秒未确认方块，已停挖避免幽灵方块和位置回退"); return true; }
			if (confirmationWait == 1 || confirmationWait % 20 == 0) fileLog(client, "mining-await-server pending=" + unconfirmed + " ticks=" + confirmationWait);
			status = "等待服务器确认通道，暂不前进";
			overlay(client, status, 0xFFFF55);
			return true;
		}
		return false;
	}

    /** Reuse existing contact escape, preserving crouch/escape movement after combat pauses. */
    private boolean handleMiningContactRescue(Minecraft client, LocalPlayer player) {
        boolean lavaContact = BorerHazards.playerTouchedLava(client, player);
        if (!lavaContact) lavaContactTicks = 0;
        if (sneakOnMagma(client, player)) {
            client.options.keyShift.setDown(true);
            return false;
        }
        boolean contact = lavaContact || player.isInWater() || BorerHazards.playerOnMagma(client, player);
        if (!contact) return false;
        rangedCombat.pause(client);
        if (!BorerLiquidPolicy.keepMagmaExitDig(BorerHazards.playerOnMagma(client, player), lavaContact, player.isInWater(),
                currentTarget != null && BorerHazards.isMagma(client, currentTarget))) releaseMine(client);
        if (liquids.handleLavaContact(client, player)) return true;
        if (liquids.handleWaterContact(client, player)) return true;
        if (BorerHazards.playerOnMagma(client, player)) {
            if (!liquids.handleMagmaBurn(client, player)
                    && currentTarget != null && BorerHazards.isMagma(client, currentTarget)) {
                // This is the existing emergency exit selected by handleMagmaBurn,
                // never an ore/loot/tunnel task while an encounter is unresolved.
                keepMiningInReach(client, player, currentTarget);
                client.options.keyShift.setDown(true);
            }
            return true;
        }
        return false;
    }

	private boolean handleMiningTimeout(Minecraft client, LocalPlayer player) {
		if (mode == Mode.ORE && miningTargetTicks >= MINING_STALL_TICKS) {
			logDiagnostic(client, player, "mining-timeout");
			if (miningSelectedOre) {
				ores.skipActive(client, "遮挡 " + format(currentTarget) + " 重试 " + miningRetryCount + " 次后连续 10 秒没有破坏进度");
			} else {
				releaseMine(client);
				fileLog(client, "abandon-block target=" + format(currentTarget)
					+ " block=" + blockLabel(client, currentTarget)
					+ " reason=10s-no-progress keep-ore=" + goalLabel());
				BlockPos stalledBlock = currentTarget;
				if (BorerMiningPolicy.shouldSuppressRetry(false, true)) {
					suppressMiningTarget(client, stalledBlock, STALLED_BLOCK_SUPPRESS_TICKS, "10s-no-progress");
				}
				clearMiningTarget(client, "non-ore-timeout-replan");
			}
			return true;
		}
		return false;
	}

	/** 每客户端 tick：避岩浆、封液体、挖挡路、走近矿石并拾取勾选掉落物。 */
	@Override
	public void tick(Minecraft client) {
		beginOreCenteringTick();
		if (scenery.active()) { scenery.tick(client); return; }
		oreMoveLook = null;
		if (!active) return;
		if (client.player == null || client.level == null || client.gameMode == null) {
			stop(client, "离开世界");
			return;
		}
		engagement.update(client);
		if (client.gui.screen() != null && !(mode == Mode.AREA && areaRunner.ownsInventoryScreen(client))) {
			vertical.releaseScaffold();
			if (mealPause.paused()) releaseMine(client);
			else {
				rangedCombat.pause(client);
				if (mode == Mode.AREA) areaRunner.suspend(client);
				releaseAll(client);
			}
			status = "先关掉界面再挖";
			statusColor = 0xFFFF55;
			presentStatusHud(client);
			return;
		}

		LocalPlayer player = client.player;
		vertical.expireScaffold(player.tickCount);
		try {
        if(surroundWait.shouldAbort(host.surroundActive(),player.tickCount,player.getHealth())) {
            host.prepareForBorer(client); // Stops our unfinished emergency shelter without stopping this miner.
            releaseMine(client);mobs.releaseCombatMove(client);client.options.keyDown.setDown(false);
            if(!player.isUsingItem())BorerItems.selectWeapon(client,player);
            fileLog(client,"surround-abort health="+player.getHealth()+" reason=damaged-or-timeout; shelter suppressed for this mining session");
        }
        if (flyToggleCooldown > 0) flyToggleCooldown--;
        if (lavaPotion.tick(client, player, this)) return;
        if (mode == Mode.AREA && player.isInLava() && liquids.handleLavaContact(client, player)) return;
        // Physical contact escape has priority over food and combat; its escape
        // jump/crouch is applied after combat releases input and survives this tick.
        if (mode != Mode.AREA && handleMiningContactRescue(client, player)) return;
        boolean imminentMiningCreeper = mode != Mode.AREA && mobs.findImminentCreeper(client, player) != null;
		if (!(mode == Mode.AREA && rangedCombat.hasCreeperEmergency(client)) && !imminentMiningCreeper
                && pauseForMeteorFood(client, player)) return;
        // Combat owns this tick before any target update, loot movement, liquid work
        // or tunnel input. Keep the mining goal while unresolved enemies remain.
        if (mode != Mode.AREA && rangedCombat.tick(client)) {
            attemptedForward = false;
            lastForwardPosition = player.position();
            noMovementTicks = 0;
            resetMineTimingSample();
            resetAimMissProgress();
            overlay(client, status, 0xFF5555);
            return;
        }
		try {
			if (miningModules.autoToolConflict()) {
				stop(client, "Meteor 自动工具已重新开启，已停挖保护时运选镐");
				return;
			}
			toolPolicy = meteorAutomation.tools(miningModules.usePausedAutoToolRules());
		}
		catch (IllegalStateException error) {
			fileLog(client, "meteor-tool-error " + error); stop(client, error.getMessage()); return;
		}
		if (logoutIfToolsWorn(client, player)) return;
		if (mode == Mode.AREA && !goingHome) {
			tickArea(client, player);
			return;
		}
		// 上一拍躲苦力怕按下的后退键，本拍先松开；苦力怕还在的话下面会重新按上。
		// 不松的话它会和前进键相互抵消，表现成「按着前进却不动」。
		if (retreating) {
			retreating = false;
			client.options.keyDown.setDown(false);
		}
		client.options.keyLeft.setDown(false);
		client.options.keyRight.setDown(false);
		pruneSuppressedMiningTargets(client);
		diagnosticTicks++;
		if (diagnosticTicks >= DIAGNOSTIC_INTERVAL_TICKS) {
			diagnosticTicks = 0;
			logDiagnostic(client, player, "periodic");
		}
		if (!goingHome) trail.record(client, player);
		if (returningToPortal) {
			if (pauseTicks > 0) pauseTicks--;
			home.handle(client, player);
			return;
		}
		if (handleFallingSand(client, player)) return;
		if (updateForwardProgress(client, player)) return;
		if (pauseTicks > 0) {
			pauseTicks--;
			releaseMine(client);
			return;
		}
		if (!loot.active() && !goingHome && !pocketFlight.isFollowing() && !oreTunnel.active()) {
			ores.updateTarget(client, player);
			ores.updateSideTarget(client, player);
		}
		boolean hasMiningObjective = goingHome || mode != Mode.ORE || loot.active() || oreTargetPos != null || sideOreTargetPos != null;

		if (host.surroundActive()) {
			releaseMine(client);mobs.releaseCombatMove(client);client.options.keyDown.setDown(false);
			status = "苦力怕围箱中，围好继续挖";
			overlay(client, status, 0xFFFF55);
			return;
		}

        if (mode == Mode.AREA) {
		    if (liquids.handleLavaContact(client, player)) return;
		    if (liquids.handleWaterContact(client, player)) return;
		    if (liquids.handleMagmaBurn(client, player)) return;
        }
		if (turnCooldown > 0) turnCooldown--;
		turnedThisTick = false;
		boolean turnedFromLava = mode == Mode.FORWARD && !goingHome && !loot.active()
			&& tryTurnAroundLava(client, player);
		if (liquidSettleTicks > 0) liquidSettleTicks--;
		BlockPos liquid = !turnedFromLava && !loot.active() && hasMiningObjective && host.borerSealLiquids()
			? liquids.findHazard(client, player) : null;
		if (liquid != null) {
			liquids.handle(client, player, liquid);
			if (mode != Mode.AREA || !area.think.active() || currentTarget == null) return;
		}
		sealTarget = null;


		Creeper creeper = mobs.findCreeper(client, player);
		if (mobs.creeperImminent(player, creeper)) {
			mobs.handleCreeper(client, player, creeper);
			return;
		}

		String combat = BorerThreats.combatPauseReason(player);
		if (combat != null) combatPauseTicks = 40;
		if (combatPauseTicks > 0) {
			combatPauseTicks--;
			releaseMine(client);
			Entity attacker = mobs.closestCombat(client, player, 12.0);
			if (attacker != null) {
				status = mobs.engageNearbyHostile(client, player, attacker);
				if (combat != null) status = combat + "；" + status;
			} else {
				mobs.raiseShield(client, player);
				boolean sword = BorerItems.selectWeapon(client, player);
				status = (combat != null ? combat : "刚被打过")
					+ (sword ? "，已切剑停手，交给你的自动攻击" : "，已停手，交给你的自动攻击");
			}
			overlay(client, status, 0xFF5555);
			return;
		}

		if (host.borerPauseOnMob()) {
			boolean turnedFromMob = mode == Mode.FORWARD && !goingHome && !loot.active()
				&& mobs.tryTurnAround(client, player);
			if (mode == Mode.ORE && !goingHome && !loot.active()) {
				BlockPos ore = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
				if (ore != null && mobs.nearPos(client, player, ore, 6.0)
					&& ores.skipActive(client, "怪物靠近矿脉 " + format(ore) + "，不围墙，改挖别处")) {
					return;
				}
			}
			double radius = BorerMobPolicy.pauseRadius(host.borerMobRadius());
			Entity close = mobs.closestCombat(client, player, radius);
			if (BorerMobPolicy.pauseMiningForNearby(true, close != null) && !turnedFromMob) {
				releaseMine(client);
				status = mobs.engageNearbyHostile(client, player, close);
				overlay(client, status, 0xFF5555);
				fileLog(client, "mob-engage name=" + close.getName().getString()
					+ " dist=" + String.format(Locale.ROOT, "%.2f", player.distanceTo(close))
					+ " radius=" + radius
					+ " player=" + precisePosition(player));
				return;
			}
		}

		mobs.lowerShield(client);
		mobs.releaseCombatMove(client);
		if (pocketFlight.tickPocketEscape(client)) {
			oreMoveLook = null;
			return;
		}
		// A confirmed clearance is real progress even before this tick's normal
		// mining completion branch runs; do not classify its landing as a loop.
		if (currentTarget != null && client.level.getBlockState(currentTarget).isAir()
			&& !miningConfirmation.pending(client.level, currentTarget)) stepCycle.madeProgress();
		if (loot.hasInventoryProgress(player)) stepCycle.madeProgress();
		if (stepCycle.observe(player.getX(), player.getY(), player.getZ())) {
			stop(client, "同一台阶连续两次升高又回退，已停挖保留进度");
			return;
		}
		if (oreTunnel.awaitClicks(client)) return;
		boolean mineAhead = mode == Mode.ORE && !goingHome && !loot.active() && oreTunnel.mineAhead(client);
		if (!active) return;
		if (mineAhead) miningConfirmation.reset();
		else if (waitForMiningConfirmation(client)) return;
		if (!goingHome && !loot.active() && place.continueDescentBridgeAdvance(client, player)) return;
		if (goingHome) {
			if (home.handle(client, player)) return;
		} else {
			if (mode == Mode.ORE) place.discardExcessStone(client, player);
			if (!loot.active() && mode == Mode.ORE) {
				loot.tryBeginSelected(client, player);
			}
			if (loot.active() && handleLootCollection(client, player)) return;
			if (mode == Mode.ORE && !loot.active()) {
				BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
				// Allow the original confirmed ore break to finish and credit its drops.
				boolean awaitingOreReceipt = currentTarget != null && miningSelectedOre
					&& isReplaceable(client, currentTarget);
				if (!awaitingOreReceipt && oreTunnel.tick(client, goal)) return;
			}
			if (mode == Mode.ORE && !loot.active() && oreTargetPos == null && sideOreTargetPos == null
				&& !(currentTarget != null && miningSelectedOre && isReplaceable(client, currentTarget))) {
				clearMiningTarget(client, "no-ore-goal");
				frontOccluded = false;
				occludedTicks = 0;
				releaseMine(client);
				client.options.keyShift.setDown(false);
				status = ores.status(client) + "；附近也没有可顺路采集的勾选矿石，不会盲目前进";
				overlay(client, status, 0xFFFF55);
				return;
			}
		}

		if (dropWait > 0 && (mode == Mode.DOWN || mode == Mode.AREA)) {
			if (mode == Mode.AREA && BorerAreaPolicy.abortFallWait(player.onGround())) {
				dropWait = 0;
			} else {
				dropWait--;
				fallDown(client, player, "下落，接着挖脚底");
				return;
			}
		}

		if (mode != Mode.DOWN && mode != Mode.AREA && !isFlying(player) && !player.onGround()
			&& verticalMove != VerticalMove.UP && verticalMove != VerticalMove.ADVANCE) {
			releaseMine(client);
			client.options.keyUp.setDown(false);
			client.options.keyJump.setDown(false);
			clearMiningTarget(client, "airborne-wait");
			status = "离地，停步等落稳，不挖立足点、不走进空气";
			overlay(client, status, 0xFFFF55);
			return;
		}

		if (currentTarget != null && isUnsafeFloorMine(client, player, currentTarget)) {
			recoverFromUnsafeFloor(client, player);
		}

		// Refuse digging into lava/water before any "server cleared" path.
		// shouldMine() already returns false for wouldOpenLava, so the old
		// shouldMine&&openedLava gate was dead and the !shouldMine branch
		// wrongly treated lava-adjacent solid blocks as cleared, then walked in.
		if (currentTarget != null) {
			BlockPos openedLava = BorerHazards.lavaOpenedByMining(client, currentTarget);
			BlockPos openedWater = BorerHazards.waterOpenedByMining(client, currentTarget);
			if (BorerMiningPolicy.refuseOpenedHazard(openedLava != null, openedWater != null)) {
				releaseMine(client);
				client.options.keyUp.setDown(false);
				if (openedLava != null && handleOpenedLava(client, player, openedLava)) return;
				if (openedWater != null && handleOpenedWater(client, player, openedWater)) return;
				clearMiningTarget(client, "hazard-refuse");
				return;
			}
		}
		if (currentTarget != null && !shouldMine(client, currentTarget)) {
			boolean gone = isReplaceable(client, currentTarget);
			if (!BorerMiningPolicy.treatAsServerCleared(gone)) {
				releaseMine(client);
				client.options.keyUp.setDown(false);
				suppressMiningTarget(client, currentTarget, SIDE_WALL_SUPPRESS_TICKS, "unmineable-replan");
				clearMiningTarget(client, "unmineable-replan");
				status = "当前目标不可挖，停步改规划，不前进踩险";
				overlay(client, status, 0xFFFF55);
				return;
			}
			recordMineTiming(client);
			BlockPos adjacentOre = mode == Mode.ORE ? corridor.adjacentOreToMine(client, player) : null;
			boolean dropsVisible = mode == Mode.ORE && miningSelectedOre && !skipExperienceLoot()
				&& lastMinedOre != null
				&& loot.hasNearby(client, player, currentTarget, lastMinedOre);
			if (adjacentOre != null && !BorerLootPolicy.collectVisibleBeforeAdjacent(dropsVisible)) {
				setMiningTarget(client, player, adjacentOre, "adjacent-ore-after-clear");
			} else {
				int need = BorerInstaPolicy.clearConfirmTicks(lastClickWasInsta, CLEAR_CONFIRM_TICKS);
				if (need > 0 && clearConfirmTicks < need) {
					clearConfirmTicks++;
					releaseMine(client);
					client.options.keyShift.setDown(false);
					status = "确认服务器已挖掉 " + format(currentTarget);
					overlay(client, status, 0xFFFF55);
					return;
				}
				releaseMine(client);
				client.options.keyShift.setDown(false);
				BlockPos clearedTarget = currentTarget.immutable();
				boolean clearedSelectedOre = miningSelectedOre;
				resetAimMissProgress();
				clearMiningTarget(client, "server-cleared-block");
				reappearance.confirmedClear(clearedTarget, client.level.getGameTime());
				if (clearedSelectedOre) {
					if (skipExperienceLoot()) {
						status = lastMinedWasQuartz ? "石英已挖，经验模式不捡石英" : "煤矿已挖，经验模式不捡煤";
						overlay(client, status, 0x55FFFF);
					} else {
						beginLootCollection(player, clearedTarget);
						if (handleLootCollection(client, player)) return;
					}
				}
			}
		}
		if (currentTarget != null && (isProtectedSealBlock(client, currentTarget) || !inMiningReach(player, currentTarget))) {
			releaseMine(client);
			clearMiningTarget(client, "protected-or-out-of-reach");
		}

		if (currentTarget == null) {
			if (mode == Mode.ORE && !goingHome && !loot.active()) {
				releaseMine(client);
				return; // Let the full planner select the next approach before issuing another dig.
			}
			frontOccluded = false;
			if (mode == Mode.FORWARD) tryTurnAroundLava(client, player);
			BlockPos planned = nextTarget(client, player);
			if (mode==Mode.FORWARD && !goingHome && effectiveWidth()==1 && effectiveHeight()==2
					&& oreTunnel.tryStraightPair(client,planned)) return;
			if (planned != null) setMiningTarget(client, player, planned, "planner");
			if (currentTarget == null && mode == Mode.ORE && !goingHome && !loot.active()
				&& player.onGround() && !isFlying(player) && liquidDetourPos == null) {
				BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
				if (goal != null && (goal.equals(standingColumn(client, player).below()) || walkRoute.hasSupportRoute(goal))) {
					if (!walkRoute.walkBesideSupport(client, goal)) {
						client.options.keyUp.setDown(false);
						ores.skipActive(client, "目标矿块是当前立足点，未找到安全的侧面站位");
					}
					return;
				}
			}
		}
		boolean offCorridor = currentTarget != null && isOffCorridorWall(client, player, currentTarget);
		BlockPos projectedBlocker = offCorridor ? findMovementBlocker(client, player) : null;
		boolean blocksProjectedMovement = currentTarget != null && currentTarget.equals(projectedBlocker);
		if (currentTarget != null && BorerMiningPolicy.rejectAsSideWall(offCorridor, blocksProjectedMovement)) {
			fileLog(client, "skip-side-wall target=" + format(currentTarget)
				+ " origin=" + (corridorOrigin == null ? "-" : format(corridorOrigin))
				+ " heading=" + (corridorHeading == null ? "-" : directionLabel(corridorHeading))
				+ " standCol=" + format(standingColumn(client, player))
				+ " player=" + precisePosition(player));
			BlockPos rejected = currentTarget;
			suppressMiningTarget(client, rejected, SIDE_WALL_SUPPRESS_TICKS, "side-wall");
			releaseMine(client);
			clearMiningTarget(client, "side-wall-replan");
			routeIssue = "已排除误选侧墙 " + format(rejected) + "，下一拍重新规划通道";
			frontOccluded = true;
			status = routeIssue;
			overlay(client, status, 0xFFFF55);
			return;
		}
		if (currentTarget != null && offCorridor && blocksProjectedMovement) {
			fileLog(client, "keep-side-wall-movement-blocker target=" + format(currentTarget)
				+ " origin=" + (corridorOrigin == null ? "-" : format(corridorOrigin))
				+ " heading=" + (corridorHeading == null ? "-" : directionLabel(corridorHeading))
				+ " player=" + precisePosition(player));
		}
		if (currentTarget != null && isUnsafeFloorMine(client, player, currentTarget)) {
			recoverFromUnsafeFloor(client, player);
		}
		if (mode == Mode.AREA && area.allowThink() && !area.simpleShaftDown(client, player)) {
			area.think.note(client, player);
			if (area.think.handle(client, player)) return;
		}
		if (currentTarget != null) {
			BlockPos lifted = liftFallingStack(client, player, currentTarget);
			if (lifted != null) replaceMiningTarget(client, lifted, "falling-stack-top");
		}
		if (currentTarget == null && mode == Mode.ORE && oreTargetPos == null && sideOreTargetPos == null) {
			releaseMine(client);
			client.options.keyShift.setDown(false);
			status = "等待 Meteor Xray 中的" + wantedLabel() + "；附近没有可顺路采集的勾选矿石，不会盲目前进";
			overlay(client, status, 0xFFFF55);
			return;
		}
		if (currentTarget != null) {
			BlockPos openedLava = BorerHazards.lavaOpenedByMining(client, currentTarget);
			if (openedLava != null) {
				if (handleOpenedLava(client, player, openedLava)) return;
				clearMiningTarget(client, "lava-replan");
				BlockPos planned = nextTarget(client, player);
				if (planned != null) setMiningTarget(client, player, planned, "after-lava");
			}
		}
		if (currentTarget != null) {
			BlockPos openedWater = BorerHazards.waterOpenedByMining(client, currentTarget);
			if (openedWater != null) {
				if (handleOpenedWater(client, player, openedWater)) return;
				clearMiningTarget(client, "water-replan");
				BlockPos planned = nextTarget(client, player);
				if (planned != null) setMiningTarget(client, player, planned, "after-water");
			}
		}
		if (currentTarget != null) {
			BlockHitResult hit = resolveMiningHit(client, player, currentTarget);
			if (!miningAxisAim()
				&& client.hitResult instanceof BlockHitResult pick
				&& pick.getType() == HitResult.Type.BLOCK
				&& canPlanMine(client, pick.getBlockPos())
				&& BorerAim.hitInReach(player, pick)
				&& !pick.getBlockPos().equals(currentTarget)
				&& !isUnsafeFloorMine(client, player, pick.getBlockPos())
				&& !isBelowFeetNonOre(client, player, pick.getBlockPos())
				&& !isOffCorridorWall(client, player, pick.getBlockPos())
				&& BorerAim.nearestDistanceSqr(player.getEyePosition(), pick.getBlockPos()) + 0.04
					< BorerAim.nearestDistanceSqr(player.getEyePosition(), currentTarget)) {
				replaceMiningTarget(client, pick.getBlockPos(), "closer-crosshair-hit");
				hit = visibleHitResult(client, player, currentTarget);
				if (hit == null) hit = pick;
			}
			if (hit != null && !hit.getBlockPos().equals(currentTarget)
				&& canPlanMine(client, hit.getBlockPos()) && BorerAim.hitInReach(player, hit)
				&& !isUnsafeFloorMine(client, player, hit.getBlockPos())
				&& !isBelowFeetNonOre(client, player, hit.getBlockPos())
				&& (BorerMiningPolicy.mineRealHitTowardInReachOre(
					wantedBlock(client.level.getBlockState(currentTarget)) && BorerAim.inReach(player, currentTarget),
					false,
					true)
					|| !isOffCorridorWall(client, player, hit.getBlockPos()))) {
				replaceMiningTarget(client, hit.getBlockPos(), "real-obstruction-hit");
			}
			boolean newMiningTarget = !currentTarget.equals(lastMiningTarget);
			if (newMiningTarget) {
				lastMiningTarget = currentTarget;
				miningTargetTicks = 0;
				miningRetryCount = 0;
				lastDestroyStage = -1;
				lastMinedOre = mode == Mode.ORE
					? OreTarget.firstMatching(oreConfig(), client.level.getBlockState(currentTarget))
					: null;
				lastMinedWasCoal = mode == Mode.ORE
					&& OreTarget.COAL.matches(client.level.getBlockState(currentTarget));
				lastMinedWasQuartz = mode == Mode.ORE
					&& OreTarget.QUARTZ.matches(client.level.getBlockState(currentTarget));
				miningSelectedOre = lastMinedOre != null;
				fileLog(client, "mining-target target=" + format(currentTarget)
					+ " block=" + blockLabel(client, currentTarget)
					+ " goal=" + goalLabel() + " player=" + precisePosition(player));
			} else {
				int destroyStage = client.gameMode.getDestroyStage();
				if (destroyStage > 0 && destroyStage > lastDestroyStage) {
					lastDestroyStage = destroyStage;
					miningTargetTicks = 0;
					miningRetryCount = 0;
				} else {
					miningTargetTicks++;
				}
			}
			if (handleMiningTimeout(client, player)) return;
			occludedTicks = 0;
			clearConfirmTicks = 0;
			dropWait = 0;
			boolean hitInReach = hit != null && BorerAim.hitInReach(player, hit);
			boolean canBreak = BorerMiningPolicy.allowAttack(
				currentTarget, hit == null ? null : hit.getBlockPos(), hitInReach);
			if (!canBreak) {
				BlockPos blocked = currentTarget;
				boolean inRange = BorerAim.inReach(player, blocked);
				releaseMine(client);
				BlockPos closer = corridor.mineableInFront(client, player);
				if (closer != null && !closer.equals(blocked) && inMiningReach(player, closer)) {
					replaceMiningTarget(client, closer, "aim-miss-visible-blocker");
					status = "改挖眼前挡路 " + format(closer) + BorerAim.reachInfo(player, closer);
					fileLog(client, "cannot-break-closer from=" + format(blocked)
						+ " to=" + format(closer) + " " + BorerAim.reachInfo(player, blocked));
					overlay(client, status, 0xFFFF55);
					return;
				}
				BlockPos realHit = corridor.mineableRealHit(client, player, blocked);
				if (realHit != null && !realHit.equals(blocked)) {
					replaceMiningTarget(client, realHit, "aim-miss-real-hit");
					status = "改挖准星挡路 " + format(realHit) + BorerAim.reachInfo(player, realHit);
					fileLog(client, "cannot-break-real-hit from=" + format(blocked)
						+ " to=" + format(realHit) + " " + BorerAim.reachInfo(player, blocked));
					overlay(client, status, 0xFFFF55);
					return;
				}
				if (mode != Mode.AREA && walkIntoSafeDrop(client, player)) return;
				if (BorerStairPolicy.keepAimingInsteadOfWalking(inRange, aimHitsTarget(client, player, blocked))
					&& keepMiningInReach(client, player, blocked)) {
					status = "对准再挖 " + format(blocked) + BorerAim.reachInfo(player, blocked);
					fileLog(client, "keep-aiming target=" + format(blocked)
						+ " player=" + precisePosition(player) + " " + BorerAim.reachInfo(player, blocked));
					overlay(client, status, 0xFFFF55);
					return;
				}
				if (mode != Mode.AREA
					&& BorerMiningPolicy.shouldWalkAfterAimMiss(!unsafeToWalk(client, player))) {
					if (!inRange && holdForNearbyVerticalOre(client, player)) {
						clearMiningTarget(client, "hold-nearby-vertical-ore");
						return;
					}
					if (BorerApproachPolicy.approachTargetInsteadOfCorridor(inRange)) {
						approachMiningBlock(client, player, blocked);
						status = "目标超出可挖距离，飞近再挖 "
							+ format(blocked) + BorerAim.reachInfo(player, blocked);
						if (miningTargetTicks % 20 == 0) {
							fileLog(client, "cannot-break-approach target=" + format(blocked)
								+ " player=" + precisePosition(player)
								+ " " + BorerAim.reachInfo(player, blocked)
								+ " heading=" + directionLabel(forward));
						}
						overlay(client, status, 0xFFFF55);
						return;
					}
					walkForwardCentered(client, player);
					clearMiningTarget(client, "aim-miss-walk");
					status = "准星未命中，安全走近换角度再挖 "
						+ format(blocked) + BorerAim.reachInfo(player, blocked);
					fileLog(client, "cannot-break-walk target=" + format(blocked) + " inRange=" + inRange
						+ " player=" + precisePosition(player) + " " + BorerAim.reachInfo(player, blocked));
					overlay(client, status, 0xFFFF55);
					return;
				}
				if (recordAimMiss(client, blocked, "aim-miss-unsafe")) return;
				clearMiningTarget(client, "aim-miss-unsafe-replan");
				routeIssue = "准星未命中且前方不安全，已换通道挡路";
				status = (inRange ? "准星打不到且前方不安全，重新规划 " : "目标超出距离且前方不安全，重新规划 ")
					+ format(blocked) + BorerAim.reachInfo(player, blocked);
				fileLog(client, "cannot-break target=" + format(blocked)
					+ " inRange=" + inRange + " standCol=" + format(standingColumn(client, player))
					+ " player=" + precisePosition(player) + " " + BorerAim.reachInfo(player, blocked));
				overlay(client, status, 0xFFFF55);
				return;
			} else {
				boolean tooFar = !BorerAim.inReach(player, currentTarget)
					|| player.getEyePosition().distanceTo(hit.getLocation()) > BorerAim.breakReach(player);
				boolean stalled = !newMiningTarget && miningRetryCount >= 1
					&& client.gameMode.getDestroyStage() < 0;
				if (tooFar) {
					releaseMine(client);
					BlockPos closer = corridor.mineableInFront(client, player);
					if (closer != null && !closer.equals(currentTarget) && inMiningReach(player, closer)) {
						replaceMiningTarget(client, closer, "stalled-visible-blocker");
						status = "改挖眼前挡路 " + format(closer) + BorerAim.reachInfo(player, closer);
						overlay(client, status, 0xFFFF55);
						return;
					}
					if (walkIntoSafeDrop(client, player)) return;
					if (BorerStairPolicy.keepAimingInsteadOfWalking(
						BorerAim.inReach(player, currentTarget), aimHitsTarget(client, player, currentTarget))
						&& keepMiningInReach(client, player, currentTarget)) {
						status = "对准再挖 " + format(currentTarget) + BorerAim.reachInfo(player, currentTarget);
						overlay(client, status, 0xFFFF55);
						return;
					}
					if (!unsafeToWalk(client, player)) {
						if (holdForNearbyVerticalOre(client, player)) return;
						if (!BorerApproachPolicy.walkCorridorWhenTooFar(mode == Mode.AREA)
							|| !BorerAim.inReach(player, currentTarget)) {
							approachMiningBlock(client, player, currentTarget);
							status = "目标偏远，飞近再挖 "
								+ format(currentTarget) + BorerAim.reachInfo(player, currentTarget);
							overlay(client, status, 0xFFFF55);
							return;
						}
						walkForwardCentered(client, player);
						status = (stalled ? "挖不动，走近再挖 " : "目标偏远，走近再挖 ")
							+ format(currentTarget) + BorerAim.reachInfo(player, currentTarget);
						overlay(client, status, 0xFFFF55);
						return;
					}
					client.options.keyUp.setDown(false);
					BlockPos blockedFar = currentTarget;
					clearMiningTarget(client, "too-far-unsafe-replan");
					status = "目标偏远且前方不能走，改挖通道 " + format(blockedFar) + BorerAim.reachInfo(player, blockedFar);
					fileLog(client, "too-far-unsafe from=" + format(blockedFar)
						+ " player=" + precisePosition(player) + " " + BorerAim.reachInfo(player, blockedFar));
					overlay(client, status, 0xFFFF55);
					return;
				}
				if (!place.selectMiningTool(client, player, currentTarget)) return;
				lookAtMiningHit(client, player, hit);
				BlockHitResult freshHit = BorerAim.clipView(client, player);
				boolean freshInReach = freshHit != null && BorerAim.hitInReach(player, freshHit);
				if (!BorerMiningPolicy.allowAttack(
					currentTarget, freshHit == null ? null : freshHit.getBlockPos(), freshInReach)) {
					BlockPos missed = currentTarget;
					releaseMine(client);
					fileLog(client, "aim-miss-before-attack target=" + format(missed)
						+ " actual=" + (freshHit == null ? "-" : format(freshHit.getBlockPos()))
						+ " player=" + precisePosition(player));
					BlockPos realHit = corridor.mineableRealHit(client, player, missed);
					if (realHit == null && mode == Mode.AREA && freshHit != null
						&& BorerAim.hitInReach(player, freshHit)
						&& canPlanMine(client, freshHit.getBlockPos())) {
						BlockPos cand = freshHit.getBlockPos();
						boolean sameShaft = areaShaftColumn != null
							&& cand.getX() == areaShaftColumn.getX()
							&& cand.getZ() == areaShaftColumn.getZ();
						if (BorerAreaPolicy.allowAimMissRetarget(sameShaft)) {
							realHit = cand.immutable();
						}
					}
					if (realHit != null && !realHit.equals(missed)) {
						replaceMiningTarget(client, realHit, "aim-miss-before-attack-real-hit");
						status = "改挖准星挡路 " + format(realHit) + BorerAim.reachInfo(player, realHit);
						overlay(client, status, 0xFFFF55);
						return;
					}
					if (recordAimMiss(client, missed, "aim-changed-before-attack")) return;
					boolean safeWalk = mode != Mode.AREA
						&& BorerMiningPolicy.shouldWalkAfterAimMiss(!unsafeToWalk(client, player));
					if (mode == Mode.AREA) {
						client.options.keyUp.setDown(false);
						client.options.keyDown.setDown(false);
						client.options.keyLeft.setDown(false);
						client.options.keyRight.setDown(false);
						client.options.keyJump.setDown(false);
					} else if (safeWalk) {
						walkForwardCentered(client, player);
					}
					clearMiningTarget(client, "aim-changed-before-attack");
					status = safeWalk
						? "准星没有真正命中，已松开攻击并走近换角度 " + format(missed)
						: "准星没有真正命中，已松开攻击并重新规划 " + format(missed);
					overlay(client, status, 0xFFFF55);
					return;
				}
				hit = freshHit;
				client.hitResult = hit;
				client.crosshairPickEntity = null;
				boolean retryMining = !newMiningTarget && miningTargetTicks > 0
					&& miningTargetTicks % MINING_RETRY_TICKS == 0;
				applyMineCadence(client, player, currentTarget, newMiningTarget, retryMining);
				if (retryMining) {
					miningRetryCount++;
					fileLog(client, "mining-retry count=" + miningRetryCount
						+ " target=" + format(currentTarget)
						+ " block=" + blockLabel(client, currentTarget)
						+ " stage=" + client.gameMode.getDestroyStage()
						+ " hitFace=" + hit.getDirection()
						+ " player=" + precisePosition(player));
				}
				resetAimMissProgress();
				client.options.keyUp.setDown(false);
				client.options.keyJump.setDown(false);
				client.options.keyShift.setDown(mode == Mode.DOWN && isFlying(player));
				if (mode == Mode.AREA) {
					client.options.keyDown.setDown(false);
					client.options.keyLeft.setDown(false);
					client.options.keyRight.setDown(false);
				}
				String retryNote = miningRetryCount > 0 ? "，已重试 " + miningRetryCount + " 次" : "";
				status = mode.label + "  " + format(currentTarget) + reachInfo(player, currentTarget) + retryNote;
				if (mode == Mode.ORE && sideOreTargetPos != null && !sideOreTargetPos.equals(currentTarget)) {
					status = "顺路" + blockOreLabel(client, sideOreTargetPos) + " · " + status;
				}
				if (turnedThisTick) status = "拐弯 " + directionLabel(forward) + " · " + status;
				overlay(client, status, 0x55FFFF);
				return;
			}
		}
		lastMiningTarget = null;
		miningTargetTicks = 0;
		miningRetryCount = 0;
		lastDestroyStage = -1;
		miningSelectedOre = false;

		if (mode == Mode.ORE && ores.skipIfHeightOrBedrock(client, player)) return;

		client.options.keyAttack.setDown(false);
		client.gameMode.stopDestroyBlock();
		if (mode == Mode.ORE && verticalMove != VerticalMove.NONE) {
			boolean moving = verticalMove != VerticalMove.PREPARE;
			if (verticalMove == VerticalMove.DOWN) {
				BlockPos adjacent = corridor.adjacentOreToMine(client, player);
				if (adjacent != null) {
					setMiningTarget(client, player, adjacent, "adjacent-ore-instead-of-down");
					verticalMove = VerticalMove.NONE;
					status = "改挖身旁矿 " + format(adjacent) + reachInfo(player, adjacent);
					overlay(client, status, 0xFFFF55);
					return;
				}
				// Match route selection and side-wall validation at pit edges; the support
				// column can be beside the body and must not become the descent corridor.
				BlockPos front = navigationColumn(client, player).relative(forward);
				int drop = BorerHazards.safeFallDepth(client, front);
				if (!BorerStairPolicy.shouldWalkDown(drop)) {
					BlockPos stair = vertical.nextDownStairBlock(client, player, front);
					if (stair != null) {
						setMiningTarget(client, player, stair, "down-stair");
						verticalMove = VerticalMove.NONE;
						status = "向下挖台阶 " + format(stair) + reachInfo(player, stair);
						overlay(client, status, 0xFFFF55);
						return;
					}
				}
				if (drop == 0 && BorerStairPolicy.shouldWalkWhileDescending(drop)) {
					verticalMove = VerticalMove.NONE;
				} else {
					moving = canStepDownSafely(client, player);
				}
			}
			if (verticalMove == VerticalMove.UP && walkableOneBlockStepAhead(client, player)) {
				moving = true;
			}
			if (verticalMove != VerticalMove.NONE) {
				if (moving) {
					faceTowardPathCenter(player);
					nudgeToColumnCenter(client, player);
				}
				else faceForward(player);
				client.options.keyUp.setDown(moving);
				boolean stepping = verticalMove == VerticalMove.UP && walkableOneBlockStepAhead(client, player);
				boolean jumping = verticalMove == VerticalMove.UP && !stepping && vertical.pressJump(client, player);
				client.options.keyJump.setDown(jumping);
				boolean descend = false;
				if (verticalMove == VerticalMove.DOWN && isFlying(player) && moving) {
					int currentDrop = BorerHazards.safeFallDepth(client, player.blockPosition());
					int forwardDrop = BorerHazards.safeFallDepth(client, navigationColumn(client, player).relative(forward));
					boolean supported = !client.level.noCollision(player, player.getBoundingBox().move(0, -.6, 0));
					descend = BorerStairPolicy.pressFlightDescent(true, true, forwardDrop, currentDrop, supported);
				}
				client.options.keyShift.setDown(descend);
				attemptedForward = moving;
				BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
				if (verticalMove == VerticalMove.UP && vertical.ascentStalled(player, goal)) {
					client.options.keyUp.setDown(false);
					client.options.keyJump.setDown(false);
					attemptedForward = false;
					verticalMove = VerticalMove.NONE;
					BlockPos front = navigationColumn(client, player).relative(forward);
					BlockPos blocker = vertical.mineInsteadOfJump(client, player, front);
					if (blocker != null && !isMiningTargetSuppressed(client, blocker)) {
						setMiningTarget(client, player, blocker, "stalled-ascent-clearance");
						status = "起跳受阻，先清理挡路方块 " + format(blocker);
						overlay(client, status, 0xFFFF55);
					} else if (!ores.skipActive(client, "台阶无法安全通过")) {
						stop(client, "台阶无法安全通过");
					}
					return;
				}
				status = switch (verticalMove) {
					case PREPARE -> "临时台阶已放置，正在检查头顶空间";
					case ADVANCE -> "先向前清路，寻找可向上的阶梯位置";
					case UP -> stepping ? "Step 跨上 1 格"
						: jumping ? "短按跳跃，上台阶接近" : "对准台阶，等待安全起跳";
					case DOWN -> moving ? "前方落差，走下去接近" : "向下挖阶梯接近";
					case NONE -> "垂直寻路";
				};
				if (goal != null) status += " " + format(goal) + reachInfo(player, goal);
				overlay(client, status, 0x55FFFF);
				return;
			}
		}
		if (mode == Mode.AREA) {
			area.handleMove(client, player);
		} else if (mode != Mode.DOWN) {
			if (frontOccluded) {
				BlockPos sight = corridor.mineableInFront(client, player);
				if (sight == null) sight = corridor.adjacentOreToMine(client, player);
				if (sight != null) {
					setMiningTarget(client, player, sight, "occluded-visible-blocker");
					frontOccluded = false;
					occludedTicks = 0;
					status = "改挖眼前挡路 " + format(sight) + BorerAim.reachInfo(player, sight);
					overlay(client, status, 0xFFFF55);
					return;
				}
				if (walkIntoSafeDrop(client, player)) {
					frontOccluded = false;
					occludedTicks = 0;
					return;
				}
				if (walkableOneBlockStepAhead(client, player)) {
					frontOccluded = false;
					occludedTicks = 0;
					stepCycle.begin(standingColumn(client, player).relative(forward), player.getX(), player.getY(), player.getZ());
					walkForwardCentered(client, player);
					status = "前方 1 格台阶，走上去接近";
					overlay(client, status, 0x55FFFF);
					return;
				}
				if (mode == Mode.ORE && isPathBlockedReason(routeIssue)) {
					ores.skipActive(client, routeIssue);
					return;
				}
				faceForward(player);
				occludedTicks++;
				client.options.keyUp.setDown(false);
				client.options.keyShift.setDown(false);
				status = routeIssue.isBlank()
					? "最前层仍有方块，但当前没有可挖视线，已原地等待"
					: routeIssue + "，已原地等待";
				if (occludedTicks >= ROUTE_TIMEOUT_TICKS) {
					BlockPos ore = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
					if (mode == Mode.ORE && BorerVertical.NO_DESCENT.equals(routeIssue)
							&& liquids.tryWideBypass(client, ore, true)) {
						occludedTicks = 0;
						frontOccluded = false;
						return;
					}
					if (mode == Mode.ORE) ores.skipActive(client,
						routeIssue.isBlank() ? "目标路径连续 4 秒没有可挖视线" : routeIssue);
					else stop(client, "最前层被遮挡，已释放手动挖掘");
					return;
				}
			} else if (unsafeToWalk(client, player)) {
				client.options.keyAttack.setDown(false);
				if (mode == Mode.FORWARD && tryTurnAroundLava(client, player)) {
					client.options.keyUp.setDown(false);
					return;
				}
				BlockPos front = player.blockPosition().relative(forward);
				if (canPlanMine(client, front) && inMiningReach(player, front)
					&& (canSeeBlock(client, player, front) || hasCollision(client, front))) {
					setMiningTarget(client, player, front, "unsafe-walk-blocker");
					occludedTicks = 0;
					client.options.keyUp.setDown(false);
					status = "先挖眼前挡路，再过前方岩浆";
					overlay(client, status, 0xFFFF55);
					return;
				}
				client.options.keyUp.setDown(false);
				if (place.shouldBridgeDrops(player) && place.placeWalkingSupport(client, player)) {
					occludedTicks = 0;
				} else if (occludedTicks >= 8 && !(mode == Mode.FORWARD && turnAroundLava())
					&& place.startJumpOverLava(client, player)) {
					occludedTicks = 0;
					overlay(client, status, 0xFFFF55);
					return;
				} else if (place.shouldBridgeDrops(player)) {
					occludedTicks++;
					if (status.isBlank() || !status.contains("铺路") && !status.contains("岩浆") && !status.contains("跳过")) {
						status = "前方岩浆，正在铺路；铺不成再挖顶跳过";
					}
					if (mode == Mode.ORE && occludedTicks >= ROUTE_TIMEOUT_TICKS) {
						ores.skipActive(client, "目标路线前方地板连续 4 秒不安全，铺路和跳过都没成");
						return;
					}
				} else {
					BorerNoSupportRecovery.handle(this, client, player);
				}
			} else {
				BlockPos wall = corridor.nextClearableCorridorBlock(client, player);
				if (wall != null) {
					setMiningTarget(client, player, wall, "clear-corridor-before-walk");
					occludedTicks = 0;
					client.options.keyUp.setDown(false);
					status = "改挖眼前通道 " + format(wall) + BorerAim.reachInfo(player, wall);
					overlay(client, status, 0xFFFF55);
					return;
				}
				occludedTicks = 0;
				resetJumpControl();
				BlockPos floorOre = corridor.adjacentOreToMine(client, player);
				if (floorOre != null) {
					BlockPos stand = standingColumn(client, player);
					if (BorerOrePolicy.mineAdjacentInsteadOfHold(
						Math.abs(floorOre.getX() - stand.getX()) + Math.abs(floorOre.getZ() - stand.getZ()),
						floorOre.getY() - stand.getY(),
						true)) {
						setMiningTarget(client, player, floorOre, "adjacent-ore-instead-of-hold");
						client.options.keyUp.setDown(false);
						status = "改挖身旁矿 " + format(floorOre) + BorerAim.reachInfo(player, floorOre);
						overlay(client, status, 0xFFFF55);
						return;
					}
				}
				if (holdForNearbyVerticalOre(client, player)) return;
				int dropAhead = BorerHazards.safeFallDepth(client, player.blockPosition().relative(forward));
				if (BorerFallPolicy.shouldWalkIntoDrop(dropAhead, vertical.climbingToOre(client, player))) {
					walkForwardCentered(client, player);
				} else if (BorerFallPolicy.climbDropNeedsAscent(dropAhead, vertical.climbingToOre(client, player))) {
					if (vertical.handleClimbDropAscent(client, player, dropAhead)) return;
					walkForwardCentered(client, player);
				} else {
					walkForwardCentered(client, player);
				}
				client.options.keyShift.setDown(!isFlying(player) && BorerHazards.playerOnMagma(client, player));
				status = mode == Mode.ORE && noMovementTicks >= MOVEMENT_RECOVERY_TICKS
					? "前进受阻，正在重新对准通道中心" : oreTravelStatus(player);
				if (dropAhead > 0 && BorerFallPolicy.shouldWalkIntoDrop(dropAhead, vertical.climbingToOre(client, player))) {
					status = "前方 " + dropAhead + " 格落差，直接落下"
						+ (BorerFlight.meteorNoFallActive() ? "（NoFall）" : "")
						+ " · " + status;
				}
			}
		} else if (frontOccluded) {
			occludedTicks++;
			client.options.keyShift.setDown(false);
			status = "脚下前层仍有方块，但当前没有可挖视线，已原地等待";
			if (occludedTicks >= ROUTE_TIMEOUT_TICKS) {
				stop(client, "脚下前层被遮挡，已释放手动挖掘");
				return;
			}
		} else {
			occludedTicks = 0;
			dropWait = 8;
			fallDown(client, player, "脚下已通，下落继续挖");
		}
		if (turnedThisTick) status = "拐弯 " + directionLabel(forward) + (status.isBlank() ? "" : " · " + status);
		overlay(client, status, 0x55FFFF);
		} finally {
			if (discardPauseTicks > 0 && client.player != null && client.options != null) {
				client.options.keyUp.setDown(false);
				discardPauseTicks--;
			}
			// Many steps release crouch; re-hold it last so walking on magma never burns.
			if (active && client.player != null && client.options != null && sneakOnMagma(client, client.player)) {
				client.options.keyShift.setDown(true);
			}
			finishOreCenteringTick(client);
			presentStatusHud(client);
		}
	}

	/** AREA owns its navigation and mining; retain combat/tool protection before its controller. */
	private void tickArea(Minecraft client, LocalPlayer player) {
		trail.record(client, player);
		if (host.surroundActive()) {
			areaRunner.suspend(client);
			status = "围箱保护中，区域挖暂停";
			return;
		}
		if (player.isInWater() || player.isInLava()) { areaRunner.tick(client, player); return; }
		if (rangedCombat.tick(client)) return;
		Creeper creeper = mobs.findCreeper(client, player);
		if (mobs.creeperImminent(player, creeper)) {
			areaRunner.suspend(client);
			RotationAim.apply(player, RotationAim.lookAt(player, creeper.getEyePosition()));
			mobs.raiseShield(client, player);
			if (host.borerSurroundOnCreeper()) host.startEmergencySurround(client);
			status = "苦力怕保护中，区域挖暂停";
			return;
		}
		String combat = BorerThreats.combatPauseReason(player);
		if (combat != null) combatPauseTicks = 40;
		Entity close = host.borerPauseOnMob()
			? mobs.closestCombat(client, player, BorerMobPolicy.pauseRadius(host.borerMobRadius())) : null;
		if (combatPauseTicks > 0 || close != null) {
			combatPauseTicks = Math.max(0, combatPauseTicks - 1);
			areaRunner.suspend(client);
			if (close != null) RotationAim.apply(player, RotationAim.lookAt(player, close.getEyePosition()));
			BorerItems.selectWeapon(client, player);
			mobs.raiseShield(client, player);
			status = "战斗保护中，区域挖原地暂停，交给自动攻击";
			return;
		}
		mobs.lowerShield(client);
		mobs.releaseCombatMove(client);
		areaRunner.tick(client, player);
	}

	/** 向下模式：松开挖掘并下落到下一层。落点不安全（岩浆/水/太深）则停步。 */
	void fallDown(Minecraft client, LocalPlayer player, String why) {
		if (!isFlying(player) && !fallLandingSafe(client, player)) {
			dropWait = 0;
			releaseMine(client);
			client.options.keyUp.setDown(false);
			client.options.keyAttack.setDown(false);
			if (client.gameMode != null) client.gameMode.stopDestroyBlock();
			status = "下方落差不安全，已停步不下落";
			fileLog(client, "fall-abort-unsafe player=" + precisePosition(player)
				+ " standCol=" + format(standingColumn(client, player)));
			overlay(client, status, 0xFF5555);
			return;
		}
		lookAt(player, player.blockPosition().below(2));
		client.options.keyAttack.setDown(false);
		if (client.gameMode != null) client.gameMode.stopDestroyBlock();
		boolean centering = centerOnShaftColumn(client, player, mode == Mode.AREA);
		if (mode == Mode.AREA && centering) {
			client.options.keyShift.setDown(false);
			status = "先对准 1×1 格心，再垂直下潜";
			overlay(client, status, 0xFFFF55);
			return;
		}
		if (!centering) {
			client.options.keyUp.setDown(false);
			client.options.keyDown.setDown(false);
		}
		if (isFlying(player)) {
			client.options.keyShift.setDown(true);
			status = why + (centering ? " 边对准边下" : "（飞行下潜）");
		} else {
			client.options.keyShift.setDown(false);
			status = why;
		}
		overlay(client, status, 0x55FFFF);
	}

	/** 从当前身体格往下扫：3/48 格内要有安全落点，途中不能有水/岩浆。 */
	private boolean fallLandingSafe(Minecraft client, LocalPlayer player) {
		if (client.level == null || player == null) return false;
		BlockPos probe = player.blockPosition();
		for (int dy = 0; dy <= 2; dy++) {
			BlockPos pos = probe.below(dy);
			if (BorerHazards.isLavaFluid(client, pos) || BorerHazards.isWater(client, pos)) return false;
			if (BorerHazards.isMagma(client, pos) && dy <= 1) return false;
		}
		return BorerFallPolicy.canWalk(BorerHazards.safeFallDepth(client, probe));
	}

	/** 检测前进是否卡住；卡住则改挖贴身挡路。 */
	private boolean updateForwardProgress(Minecraft client, LocalPlayer player) {
		Vec3 position = player.position();
		if (attemptedForward && lastForwardPosition != null) {
			double dx = position.x - lastForwardPosition.x;
			double dz = position.z - lastForwardPosition.z;
			if (dx * dx + dz * dz < 0.0004) noMovementTicks++;
			else noMovementTicks = 0;
		} else {
			noMovementTicks = 0;
		}
		attemptedForward = false;
		lastForwardPosition = position;
		if (!goingHome && mode == Mode.ORE && noMovementTicks >= MOVEMENT_RECOVERY_TICKS) {
			int safeDrop = safeDropAhead(client, player);
			if (safeDrop > 0) {
				if (offColumnCenter(client, player)) {
					status = "落差前贴着侧墙，正在回到通道中心";
					overlay(client, status, 0xFFFF55);
					return false;
				}
				BlockPos blocker = findMovementBlocker(client, player);
				if (blocker != null) {
					logDiagnostic(client, player, "stalled-descent-blocker");
					setMiningTarget(client, player, blocker, "stalled-descent-blocker");
					noMovementTicks = 0;
					releaseMine(client);
					status = "落差前被侧角卡住，先挖挡路 " + format(blocker);
					overlay(client, status, 0xFFFF55);
					return false;
				}
				if (BorerFallPolicy.shouldRecoverStalledSafeDrop(safeDrop, noMovementTicks)) {
					logDiagnostic(client, player, "stalled-safe-drop");
					if (place.placeStalledDescentSupport(client, player, safeDrop)) {
						noMovementTicks = 0;
						return true;
					}
					if (enableMeteorFlight(player)) {
						client.options.keyJump.setDown(true);
						walkForwardCentered(client, player);
						status = "落差前垫块失败，已开飞行越过";
						fileLog(client, "stalled-drop-flight drop=" + safeDrop
							+ " player=" + precisePosition(player));
						overlay(client, status, 0xFFFF55);
						noMovementTicks = 0;
						return true;
					}
				}
				if (noMovementTicks >= MOVEMENT_TIMEOUT_TICKS) {
					logDiagnostic(client, player, "stalled-drop-timeout");
					return ores.skipActive(client, "安全落差前连续 6 秒仍无法居中、垫块或飞行通过");
				}
				return false;
			}
			if (offColumnCenter(client, player)) {
				return false;
			}
			BlockPos blocker = findMovementBlocker(client, player);
			if (blocker != null) {
				logDiagnostic(client, player, "movement-blocker");
				setMiningTarget(client, player, blocker, "movement-blocker");
				noMovementTicks = 0;
				releaseMine(client);
				status = "前进受阻，改为清理贴身方块 " + format(blocker);
				overlay(client, status, 0xFFFF55);
				return false;
			}
			if (noMovementTicks >= MOVEMENT_TIMEOUT_TICKS) {
				logDiagnostic(client, player, "movement-timeout");
				return ores.skipActive(client, "连续按前进 6 秒，重新对准通道中心后仍没有移动");
			}
		}
		return false;
	}

	/** 找出挡住碰撞箱、当前够得着的方块。贴脸碰撞不要求视线，避免站在台阶边缘对着头顶石头却判看不见。 */
	BlockPos findMovementBlocker(Minecraft client, LocalPlayer player) {
		BlockPos jammed = collidingHeadBlock(client, player);
		if (jammed != null) return jammed;
		AABB projected = player.getBoundingBox()
			.move(forward.getStepX() * 0.35, 0.0, forward.getStepZ() * 0.35)
			.inflate(0.01);
		return collidingMineable(client, player, projected, true);
	}

	/** 选出下一步该挖的方块：通道、挡路或垂直阶梯。 */
	private BlockPos nextTarget(Minecraft client, LocalPlayer player) {
		verticalMove = VerticalMove.NONE;
		routeIssue = "";
		BlockPos feet = player.blockPosition();
		int width = effectiveWidth();
		int height = effectiveHeight();
		int half = width / 2;
		if (mode == Mode.AREA) return area.nextTarget(client, player);
		if (mode == Mode.DOWN) {
			for (int depth = 0; depth <= 8; depth++) {
				List<BlockPos> layer = new ArrayList<>();
				boolean liquidBelow = false;
				for (BlockPos column : shaftColumns(feet)) {
					BlockPos pos = column.below(depth);
					if (BorerHazards.isWater(client, pos) || BorerHazards.isLavaFluid(client, pos)) liquidBelow = true;
					if ((depth > 0 || !pos.equals(feet)) && canPlanMine(client, pos)) layer.add(pos);
				}
				if (!layer.isEmpty()) {
					layer.sort(Comparator
						.comparingInt((BlockPos pos) -> Math.abs(pos.getX() - feet.getX()) + Math.abs(pos.getZ() - feet.getZ()))
						.thenComparingDouble(pos -> pos.distSqr(feet)));
					for (BlockPos pos : layer) {
						if (inMiningReach(player, pos) && canSeeBlock(client, player, pos)) return pos;
					}
					if (layer.stream().anyMatch(pos -> inMiningReach(player, pos))) frontOccluded = true;
					return null;
				}
				if (liquidBelow) {
					frontOccluded = true;
					routeIssue = "脚下是水，不往下掉，先封";
					return null;
				}
			}
			return null;
		}
		BlockPos oreGoal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
		BlockPos approach = liquidDetourPos != null ? liquidDetourPos : oreGoal;
		if (mode == Mode.ORE) {
			// A nearby ore may be reachable after removing one verified occluder.
			// Do that before trying to Step onto a temporary scaffold beside it.
			if (liquidDetourPos == null && oreGoal != null && wantedBlock(client.level.getBlockState(oreGoal))
				&& BorerAim.inReach(player, oreGoal)) {
				BlockHitResult hit = firstMineableHitToward(client, player, oreGoal);
				if (hit != null) {
					BlockPos candidate = hit.getBlockPos();
					if ((candidate.equals(oreGoal) || candidate.distManhattan(oreGoal) == 1)
						&& canPlanMine(client, candidate) && !isUnsafeFloorMine(client, player, candidate)
						&& !isBelowFeetNonOre(client, player, candidate)) return candidate.immutable();
				}
			}
			BlockPos adjacent = corridor.adjacentOreToMine(client, player);
			if (adjacent != null) return adjacent;
			BlockPos jammed = collidingHeadBlock(client, player);
			if (jammed != null) return jammed;
			BlockPos oreCorridor = corridor.nextOreBlock(client, player);
			if (oreCorridor != null) return oreCorridor;
			if (!axisAim()) {
				BlockPos aimed = corridor.aimedMineable(client, player);
				if (aimed != null) return aimed;
			}
		}
		if (mode == Mode.ORE && approach != null && needsVerticalRoute(feet, approach)) {
			BlockPos verticalTarget = vertical.nextRouteTarget(client, player, approach);
			if (verticalTarget != null) return verticalTarget;
			if (canMineDirectly(client, player, approach)) return approach.immutable();
			if (verticalMove != VerticalMove.NONE || frontOccluded) return null;
		}
		if (mode == Mode.ORE && sideOreTargetPos != null && liquidDetourPos == null) {
			if (!axisAim()) {
				BlockPos sideTarget = nextOreOrObstruction(client, player, sideOreTargetPos);
				if (sideTarget != null) return sideTarget;
			}
			int horizontalDistance = Math.abs(sideOreTargetPos.getX() - feet.getX()) + Math.abs(sideOreTargetPos.getZ() - feet.getZ());
			if (horizontalDistance > 1) lockHeadingToward(feet, sideOreTargetPos);
			else sideOreTargetPos = null;
		}
		if (mode == Mode.ORE && sideOreTargetPos == null && approach != null) {
			if (!axisAim()) {
				BlockPos target = nextOreOrObstruction(client, player, approach);
				if (target != null) return target;
			}
			BlockPos adjacent = corridor.adjacentOreToMine(client, player);
			if (adjacent != null) return adjacent;
			int horizontalDistance = Math.abs(approach.getX() - feet.getX()) + Math.abs(approach.getZ() - feet.getZ());
			if (liquidDetourPos == null && horizontalDistance <= 1) {
				BlockPos next = feet.relative(forward);
				if (!hasCollision(client, next) && !hasCollision(client, next.above())) return null;
				frontOccluded = true;
				return null;
			}
		}
		int ahead = effectiveLookAhead();
		for (int dist = 0; dist <= ahead; dist++) {
			List<BlockPos> layer = new ArrayList<>();
			BlockPos protectedBarrier = null;
			for (int dy = 0; dy < height; dy++) {
				for (int dx = -half; dx <= half; dx++) {
					BlockPos pos = offset(feet, dist, dx, dy);
					if (isProtectedSealBlock(client, pos)) {
						if (protectedBarrier == null) protectedBarrier = pos.immutable();
						continue;
					}
					if (canPlanMine(client, pos)) layer.add(pos);
				}
			}
			if (protectedBarrier != null) {
				for (BlockPos pos : layer) {
					if (corridor.canAttemptMine(client, player, pos, dist)) return pos;
				}
				frontOccluded = true;
				routeIssue = "前方封水方块 " + format(protectedBarrier) + " 正在阻止水流，已保留不再挖掉";
				return null;
			}
			if (layer.isEmpty()) continue;
			layer.sort(Comparator
				.comparingInt((BlockPos pos) -> Math.abs(lateralDistance(feet, pos)))
				.thenComparingInt(BlockPos::getY)
				.thenComparingDouble(pos -> pos.distSqr(feet)));
			for (BlockPos pos : layer) {
				if (corridor.canAttemptMine(client, player, pos, dist)) return pos;
			}
			boolean anyReachable = false;
			boolean onlyWalkableSteps = true;
			for (BlockPos pos : layer) {
				if (!inMiningReach(player, pos)) continue;
				anyReachable = true;
				if (!isWalkableOneBlockStep(client, player, pos)) onlyWalkableSteps = false;
			}
			if (BorerStairPolicy.occludeWhenFrontBlocked(anyReachable, onlyWalkableSteps)) {
				frontOccluded = true;
			}
			return null;
		}
		return null;
	}

	/** 沿朝向的轴向距离。 */
	private int alongDistance(BlockPos feet, BlockPos pos, Direction heading) {
		return (pos.getX() - feet.getX()) * heading.getStepX() + (pos.getZ() - feet.getZ()) * heading.getStepZ();
	}

	/** 相对朝向的侧向距离。 */
	int lateralDistance(BlockPos feet, BlockPos pos) {
		return lateralDistance(feet, pos, forward);
	}

	/** 相对朝向的侧向距离。 */
	int lateralDistance(BlockPos feet, BlockPos pos, Direction heading) {
		Direction right = heading.getClockWise();
		return (pos.getX() - feet.getX()) * right.getStepX() + (pos.getZ() - feet.getZ()) * right.getStepZ();
	}

	/** 竖井截面：宽度×高度的整层矩形（含斜角），以脚下为原点。偶数边长多出来的在右/前。 */
	List<BlockPos> shaftColumns(BlockPos feet) {
		int wide = effectiveWidth();
		int along = effectiveHeight();
		Direction right = forward.getClockWise();
		int startRight = BorerShaftPolicy.startOffset(wide);
		int startForward = BorerShaftPolicy.startOffset(along);
		List<BlockPos> columns = new ArrayList<>();
		for (int z = 0; z < along; z++) {
			for (int x = 0; x < wide; x++) {
				columns.add(feet.relative(right, startRight + x).relative(forward, startForward + z));
			}
		}
		return columns;
	}

	/** 从配置解析锁定朝向。 */
	Direction headingFromConfig(LocalPlayer player) {
		String configuredHeading = host.borerHeading();
		String heading = configuredHeading == null ? "LOOK" : configuredHeading.toUpperCase();
		if (!heading.equals("LOOK")) {
			try {
				Direction locked = Direction.valueOf(heading);
				if (locked.getAxis() != Direction.Axis.Y) return locked;
			} catch (IllegalArgumentException ignored) {
			}
		}
		Direction look = player.getDirection();
		return look.getAxis() == Direction.Axis.Y ? Direction.SOUTH : look;
	}

	/** 相对脚底按朝向偏移后的格。 */
	BlockPos offset(BlockPos feet, int dist, int dx, int dy) {
		return offset(feet, forward, dist, dx, dy);
	}

	/** 相对脚底按朝向偏移后的格。 */
	BlockPos offset(BlockPos feet, Direction dir, int dist, int dx, int dy) {
		Direction right = dir.getClockWise();
		return feet.offset(
			dir.getStepX() * dist + right.getStepX() * dx,
			dy,
			dir.getStepZ() * dist + right.getStepZ() * dx
		);
	}

	/** 该格是否可挖：不是空气、基岩、箱子或受保护封路块。 */
	boolean shouldMine(Minecraft client, BlockPos pos) {
		BlockState state = client.level.getBlockState(pos);
		if (isProtectedSealBlock(client, pos)) return false;
		if (state.isAir() || !state.getFluidState().isEmpty()) return false;
		if (state.getDestroySpeed(client.level, pos) < 0.0F) return false;
		if (state.is(Blocks.BEDROCK) || state.is(Blocks.BARRIER) || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_PORTAL_FRAME)
			|| state.is(Blocks.NETHER_PORTAL)) {
			return false;
		}
		if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST) || state.is(Blocks.SPAWNER)) return false;
		if (BorerHazards.wouldOpenLava(client, pos) || BorerHazards.wouldOpenWater(client, pos)) return false;
		return !client.player.blockActionRestricted(client.level, pos, client.gameMode.getPlayerMode());
	}

	/** 是否为受保护的封堵块。 */
	boolean isProtectedSealBlock(Minecraft client, BlockPos pos) {
		Block expected = protectedSealBlocks.get(pos);
		if (expected == null) return false;
		if (client.level.getBlockState(pos).is(expected)) return true;
		protectedSealBlocks.remove(pos);
		return false;
	}

	/** 指向目标的主轴朝向。 */
	Direction headingToward(BlockPos from, BlockPos dest) {
		if (from == null || dest == null) return null;
		return BorerCenterPolicy.stableAxisHeading(
			dest.getX() - from.getX(), dest.getZ() - from.getZ(), forward);
	}

	/** 把前进朝向锁向目标。 */
	void lockHeadingToward(BlockPos from, BlockPos target) {
		BlockPos dest = liquidDetourPos != null ? liquidDetourPos : target;
		Direction heading = headingToward(from, dest);
		if (heading != null) forward = heading;
	}

	/** 找矿行进状态短文。 */
	String oreTravelStatus(LocalPlayer player) {
		if (mode != Mode.ORE) return "通道已通，前进中";
		if (sideOreTargetPos != null) return "靠近顺路" + wantedLabel() + " " + format(sideOreTargetPos) + reachInfo(player, sideOreTargetPos);
		return oreTargetPos == null
			? "正在分批扫描完整纵向范围内的" + wantedLabel()
			: "发现" + wantedLabel() + " " + format(oreTargetPos) + "，正在开 1×2 最小通道接近";
	}


	/** 相对方位短文本。 */
	private static String compass(BlockPos from, BlockPos to) {
		return BorerText.compass(from, to);
	}

	/** 旧主机没有这个方法时不能直接调用，否则热加载会 NoSuchMethodError 崩游戏。 */
	boolean coalXpMode() {
		try {
			Object value = host.getClass().getMethod("borerCoalXpMode").invoke(host);
			return value instanceof Boolean flag && flag;
		} catch (ReflectiveOperationException ignored) {
			return false;
		}
	}

	/** 是否下界石英只拿经验。 */
	boolean quartzXpMode() {
		try {
			Object value = host.getClass().getMethod("borerQuartzXpMode").invoke(host);
			return value instanceof Boolean flag && flag;
		} catch (ReflectiveOperationException ignored) {
			return false;
		}
	}

	/** 完成后是否自动回家。 */
	private boolean homeOnDone() {
		try {
			Object value = host.getClass().getMethod("borerHomeOnDone").invoke(host);
			if (value instanceof Boolean flag) return flag;
		} catch (ReflectiveOperationException ignored) {
		}
		return true;
	}

	/** 旧主机没有这个方法时默认开：向前挖遇岩浆提前拐弯。 */
	boolean turnAroundLava() {
		try {
			Object value = host.getClass().getMethod("borerTurnAroundLava").invoke(host);
			if (value instanceof Boolean flag) return flag;
		} catch (ReflectiveOperationException ignored) {
		}
		return true;
	}

	/** 默认轴向瞄准。旧主机没有方法时也当开。 */
	boolean axisAim() {
		try {
			Object value = host.getClass().getMethod("borerAxisAim").invoke(host);
			if (value instanceof Boolean flag) return flag;
		} catch (ReflectiveOperationException ignored) {
		}
		return true;
	}

	/** 挖方块时是否锁东西南北。区域挖目标在条带内任意位置，必须自由瞄准。 */
	boolean miningAxisAim() {
		if (mode == Mode.AREA && BorerAreaPolicy.freeAimMining()) return false;
		return axisAim();
	}

	/**
	 * 向前挖时前方通道有岩浆则改朝更干净的一侧。
	 * @return 本 tick 已经改了朝向
	 */
	boolean tryTurnAroundLava(Minecraft client, LocalPlayer player) {
		return tryTurnAroundLava(client, player, false);
	}

	/** 遇岩浆尝试拐弯；成功返回 true。 */
	boolean tryTurnAroundLava(Minecraft client, LocalPlayer player, boolean ignoreCooldown) {
		if (mode != Mode.FORWARD || goingHome || player == null || client.level == null) return false;
		if (!turnAroundLava() || !ignoreCooldown && turnCooldown > 0) return false;
		int maxDist = Math.max(effectiveLookAhead() + 2, LAVA_LOOK_BLOCKS);
		int ahead = lavaAheadCount(client, player, forward, maxDist);
		if (ahead == 0) return false;
		Direction cw = forward.getClockWise();
		Direction ccw = forward.getCounterClockWise();
		int cwScore = lavaAheadCount(client, player, cw, maxDist);
		int ccwScore = lavaAheadCount(client, player, ccw, maxDist);
		boolean clockwise;
		if (cwScore != ccwScore) clockwise = cwScore < ccwScore;
		else clockwise = !lastTurnClockwise;
		int chosenScore = clockwise ? cwScore : ccwScore;
		if (chosenScore > ahead) return false;
		Direction chosen = clockwise ? cw : ccw;
		Direction was = forward;
		commitTurn(client, player, chosen, clockwise);
		status = "前方岩浆或水，拐弯 " + directionLabel(forward);
		overlay(client, status, 0x55FFFF);
		fileLog(client, "lava-turn from=" + was + " to=" + forward
			+ " ahead=" + ahead + " cwScore=" + cwScore + " ccwScore=" + ccwScore
			+ " player=" + precisePosition(player));
		return true;
	}


	/** 确认并应用拐弯朝向。 */
	void commitTurn(Minecraft client, LocalPlayer player, Direction chosen, boolean clockwise) {
		if (currentTarget != null) releaseMine(client);
		client.options.keyUp.setDown(false);
		clearMiningTarget(client, "commit-turn");
		forward = chosen;
		lastTurnClockwise = clockwise;
		turnCooldown = LAVA_TURN_COOLDOWN_TICKS;
		turnedThisTick = true;
		frontOccluded = false;
		occludedTicks = 0;
	}

	/** 候选朝向上通道内岩浆/水，以及会挖开液体的方块数。 */
	private int lavaAheadCount(Minecraft client, LocalPlayer player, Direction dir, int maxDist) {
		BlockPos feet = player.blockPosition();
		int width = effectiveWidth();
		int height = effectiveHeight();
		int half = width / 2;
		int count = 0;
		for (int dist = 1; dist <= maxDist; dist++) {
			for (int dy = -1; dy < height; dy++) {
				for (int dx = -half; dx <= half; dx++) {
					BlockPos pos = offset(feet, dir, dist, dx, dy);
					if (!client.level.hasChunkAt(pos)) continue;
					int weight = maxDist - dist + 1;
					if (BorerHazards.isLavaFluid(client, pos) || BorerHazards.isWater(client, pos)) {
						count += weight;
						continue;
					}
					if (dy < 0 && BorerHazards.isMagma(client, pos)) {
						count += weight;
						continue;
					}
					if (dy >= 0 && !isReplaceable(client, pos)
						&& (BorerHazards.wouldOpenLava(client, pos) || BorerHazards.wouldOpenWater(client, pos))) {
						count += weight;
					}
				}
			}
		}
		return count;
	}

	/** 方向中文标签。 */
	private String directionLabel(Direction dir) {
		return BorerText.direction(dir);
	}

	/** 挖当前目标会放出岩浆：找矿改绕开；向前挖可拐弯则转弯，否则停步。 */
	private boolean handleOpenedLava(Minecraft client, LocalPlayer player, BlockPos openedLava) {
		if (mode == Mode.ORE) {
			ores.skipActive(client, "继续挖 " + format(currentTarget) + " 会放出岩浆 " + format(openedLava) + "，不挖这块，改绕开等待");
			return true;
		}
		BlockPos blockedTarget = currentTarget;
		releaseMine(client);
		clearMiningTarget(client, "opened-lava");
		client.options.keyUp.setDown(false);
		if (mode == Mode.AREA) {
			boolean skipped = area.skipCurrentShaft(client, blockedTarget, "opened-lava");
			if (skipped || !active) {
				if (active) {
					status = "当前竖井继续挖会放出岩浆，已记录并沿原井返顶";
					overlay(client, status, 0xFFFF55);
				}
				return true;
			}
		}
		if (mode == Mode.FORWARD && tryTurnAroundLava(client, player)) return false;
		status = "不挖岩浆下的方块，前方 " + format(openedLava) + " 有岩浆，已停步等待";
		overlay(client, status, 0xFFFF55);
		return true;
	}

	/** 挖当前目标会放水：停挖，让封水逻辑接手，不要走进去继续挖。 */
	private boolean handleOpenedWater(Minecraft client, LocalPlayer player, BlockPos openedWater) {
		BlockPos blockedTarget = currentTarget;
		releaseMine(client);
		clearMiningTarget(client, "opened-water");
		client.options.keyUp.setDown(false);
		if (mode == Mode.ORE) {
			ores.skipActive(client, "继续挖会放水 " + format(openedWater) + "，不挖这块，改绕开");
			return true;
		}
		if (mode == Mode.AREA) {
			boolean skipped = area.skipCurrentShaft(client, blockedTarget, "opened-water");
			if (skipped || !active) {
				if (active) {
					status = "当前竖井继续挖会进水，已记录并沿原井返顶";
					overlay(client, status, 0xFFFF55);
				}
				return true;
			}
		}
		status = "挖这块会进水 " + format(openedWater) + "，先封水，不往里挖";
		overlay(client, status, 0xFFFF55);
		return true;
	}

	/** 煤/石英经验模式：只挖拿经验，不走近捡、不因掉落物满包停机。 */
	private boolean skipExperienceLoot() {
		return lastMinedWasCoal && coalXpMode() || lastMinedWasQuartz && quartzXpMode();
	}

	/** 开始捡本轮勾选矿掉落物。 */
	void beginLootCollection(LocalPlayer player, BlockPos origin) {
		lastMiningTarget = null;
		miningTargetTicks = 0;
		miningRetryCount = 0;
		lastDestroyStage = -1;
		noMovementTicks = 0;
		attemptedForward = false;
		OreTarget ore = lastMinedOre != null ? lastMinedOre : OreTarget.fromConfig(oreConfig());
		loot.begin(player, origin, ore);
	}

	/** 挖矿目标。 */
	void clearMiningTarget() {
		clearMiningTarget(Minecraft.getInstance(), "engine-helper");
	}

	/** 推进拾取；已接管返回 true。 */
	boolean handleLootCollection(Minecraft client, LocalPlayer player) {
		return loot.handle(client, player);
	}

	/** 当前模式有效巷道宽。 */
	int effectiveWidth() {
		return mode == Mode.ORE ? 1 : Math.max(1, Math.min(5, host.borerWidth()));
	}

	/** 当前模式有效巷道高。 */
	int effectiveHeight() {
		if (mode == Mode.ORE) return 2;
		if (mode == Mode.DOWN) return Math.max(1, Math.min(5, host.borerHeight()));
		if (mode == Mode.AREA) return areaSliceHeight();
		return Math.max(2, Math.min(5, host.borerHeight()));
	}

	/** 区域挖切片高度。 */
	int areaSliceHeight() {
		return BorerAreaPolicy.clampSliceHeight(host.borerAreaSliceHeight());
	}

	/** 区域挖条带宽度。 */
	int areaStripWidth() {
		return BorerAreaPolicy.clampWidth(host.borerWidth());
	}

	/** 朝向前方。 */
	int effectiveLookAhead() {
		return mode == Mode.ORE ? 1 : Math.max(1, Math.min(5, host.borerLookAhead()));
	}

	/** 勾选矿种配置字符串。 */
	String oreConfig() {
		return host.borerOreTarget();
	}

	/** 方块是否匹配勾选矿。 */
	boolean wantedBlock(BlockState state) {
		return OreTarget.selectedMatches(oreConfig(), state);
	}

	/** 勾选矿种展示名。 */
	String wantedLabel() {
		return OreTarget.selectedLabel(oreConfig());
	}

	/** 方块矿种标签。 */
	private String blockOreLabel(Minecraft client, BlockPos pos) {
		OreTarget match = OreTarget.firstMatching(oreConfig(), client.level.getBlockState(pos));
		return match != null ? match.label : wantedLabel();
	}

	/** 够得着信息短文。 */
	private String reachInfo(LocalPlayer player, BlockPos pos) {
		return BorerAim.reachInfo(player, pos);
	}

	/** 原因是否表示路被堵。 */
	private static boolean isPathBlockedReason(String reason) {
		return reason != null && (reason.contains("封水") || reason.contains("放水") || reason.contains("基岩"));
	}

	/** 玩家碰撞箱是否碰到该格。 */
	boolean playerTouchesBlock(LocalPlayer player, BlockPos pos) {
		return BorerAim.touches(player, pos);
	}

	/** 是否可直接够着挖。 */
	private boolean canMineDirectly(Minecraft client, LocalPlayer player, BlockPos target) {
		if (!shouldMine(client, target) || !inMiningReach(player, target)) return false;
		if (canSeeBlock(client, player, target)) return true;
		BlockHitResult toward = firstMineableHitToward(client, player, target);
		return toward != null && toward.getBlockPos().equals(target);
	}

	/** 是否需要垂直寻路。 */
	private boolean needsVerticalRoute(BlockPos feet, BlockPos target) {
		return BorerStairPolicy.needsVerticalRoute(target.getY() - feet.getY());
	}

	/** 该格是否有碰撞形状。 */
	boolean hasCollision(Minecraft client, BlockPos pos) {
		return !client.level.getBlockState(pos).getCollisionShape(client.level, pos).isEmpty();
	}

	private int fallingDodgeTicks;

	/** Keep a supported stack intact until it is safe to mine from the side or top. */
	private boolean handleFallingSand(Minecraft client, LocalPlayer player) {
		BlockPos falling = BorerHazards.fallingEntityThreatColumn(client, player);
		BlockPos loose = BorerHazards.unsupportedFallingAbove(client, player);
		if (falling != null || loose != null) {
			dodgeFallingSand(client, player, falling != null ? falling : loose);
			return true;
		}
		if (fallingDodgeTicks > 0) releaseMine(client);
		fallingDodgeTicks = 0;
		if (!BorerHazards.wouldCrushPlayer(client, player, currentTarget)
			|| client.level.getBlockState(currentTarget).isAir()
			|| miningConfirmation.pending(client.level, currentTarget)) return false;
		BlockPos support = currentTarget;
		BlockPos top = BorerHazards.topFallingBlock(client, support.above(), 8);
		if (top != null && canPlanMine(client, top) && inMiningReach(player, top)
			&& canSeeBlock(client, player, top)) {
			replaceMiningTarget(client, top, "falling-stack-clear-top");
			client.options.keyUp.setDown(false);
			return false;
		}
		releaseMine(client);
		suppressMiningTarget(client, support, SIDE_WALL_SUPPRESS_TICKS, "supported-falling-stack");
		clearMiningTarget(client, "supported-falling-stack");
		status = "头顶沙砾仍有支撑，保留支撑并改找安全挖掘位置";
		overlay(client, status, 0xFFFF55);
		return true;
	}

	/** Evade a real falling block horizontally, with a bounded wait if boxed in. */
	private void dodgeFallingSand(Minecraft client, LocalPlayer player, BlockPos threat) {
		releaseMine(client);
		client.options.keyShift.setDown(false);
		if (++fallingDodgeTicks >= 20) {
			// Stopping the miner must not drop a hovering player into the shaft.
			if (isFlying(player)) meteorFlightHeldByEngine = false;
			stop(client, "落砂持续挡路，已停挖保留现场");
			return;
		}
		AABB body = player.getBoundingBox();
		for (Direction side : Direction.Plane.HORIZONTAL) {
			Vec3 step = new Vec3(side.getStepX(), 0, side.getStepZ()).scale(1.0);
			if (BorerHazards.fallingColumnIntersectsPlayer(body.move(step), threat)) continue;
			AABB swept = body.expandTowards(step);
			if (!client.level.noCollision(player, swept) || !fallingEscapeDry(client, swept)) continue;
			if (!enableMeteorFlight(player)) break;
			RotationAim.apply(player, RotationAim.yawToward(step.x, step.z), 0);
			client.options.keyUp.setDown(true);
			status = "正在横移躲开下落沙砾";
			overlay(client, status, 0xFFFF55);
			return;
		}
		status = "没有安全横移空间，停步等落砂通过";
		overlay(client, status, 0xFFFF55);
	}

	private boolean fallingEscapeDry(Minecraft client, AABB swept) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(swept.minX, swept.minY, swept.minZ),
			BlockPos.containing(swept.maxX, swept.maxY, swept.maxZ))) {
			var chunk = client.level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4,
				net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
			if (!LoadedServerChunkEvidence.isServerChunk(client.level, chunk)
				|| !client.level.getFluidState(pos).isEmpty() || BorerHazards.isMagma(client, pos)) return false;
		}
		return true;
	}

	/** 躲开或处理头顶下落方块堆。 */
	BlockPos liftFallingStack(Minecraft client, LocalPlayer player, BlockPos pos) {
		BlockPos top = BorerHazards.topFallingBlock(client, pos, 8);
		if (top == null) top = BorerHazards.topFallingBlock(client, pos.above(), 8);
		if (top == null || top.equals(pos)) return null;
		if (!BorerHazards.fallingColumnIntersectsPlayer(player.getBoundingBox(), top)) return null;
		BlockPos feet = standingColumn(client, player);
		int dist = Math.abs(top.getX() - feet.getX()) + Math.abs(top.getZ() - feet.getZ());
		int dy = top.getY() - feet.getY();
		if (BorerStairPolicy.ignoreOverheadFalling(dist, dy, effectiveHeight())) return null;
		if (canPlanMine(client, top) && inMiningReach(player, top) && canSeeBlock(client, player, top)) return top;
		return null;
	}

	/** 打开 Meteor Flight；成功返回 true。 */
	boolean enableMeteorFlight(LocalPlayer player) {
		if (flyToggleCooldown > 0) return BorerFlight.isFlying(player);
		boolean already = BorerFlight.isFlying(player);
		if (already) return true;
		if (!BorerFlight.ensureFlying(player, true)) return false;
		meteorFlightHeldByEngine = true;
		flyToggleCooldown = 8;
		fileLog(Minecraft.getInstance(), "enabled Meteor Flight to clear a step");
		return true;
	}

	/** 本模块代开的飞行则关掉。 */
	void releaseMeteorFlightIfHeld(Minecraft client) {
		if (!meteorFlightHeldByEngine) return;
		if (client.player != null) BorerFlight.ensureFlying(client.player, false);
		meteorFlightHeldByEngine = false;
	}

	/** 复位跳跃相关控制。 */
	void resetJumpControl() {
		jumpOrigin = null;
		jumpPressTicks = 0;
		jumpRetryCooldownTicks = 0;
		jumpAttempts = 0;
	}

	/** 该格是否可立足。 */
	boolean isStandable(Minecraft client, BlockPos pos) {
		BlockState state = client.level.getBlockState(pos);
		if (state.is(Blocks.MAGMA_BLOCK)) return safeMagmaFloor(client, pos);
		if (state.isAir() || state.canBeReplaced() || !state.getFluidState().isEmpty()) return false;
		return BorerHazards.isUnbreakable(client, pos) || state.getDestroySpeed(client.level, pos) >= 0.0F;
	}

	/** 站在方块边缘时 blockPosition 会落到洞里；用碰撞箱压着的那列作为立足点。 */
	BlockPos standingColumn(Minecraft client, LocalPlayer player) {
		if (player == null) return BlockPos.ZERO;
		BlockPos fallback = player.blockPosition();
		if (isFlying(player) || !player.onGround()) return fallback;
		AABB box = player.getBoundingBox();
		int floorY = Mth.floor(box.minY - 0.001);
		BlockPos best = null;
		double bestArea = 0.0;
		for (int x = Mth.floor(box.minX); x <= Mth.floor(box.maxX - 1.0E-5); x++) {
			for (int z = Mth.floor(box.minZ); z <= Mth.floor(box.maxZ - 1.0E-5); z++) {
				BlockPos floor = new BlockPos(x, floorY, z);
				if (!isStandable(client, floor)) continue;
				double overlapX = Math.min(box.maxX, x + 1.0) - Math.max(box.minX, x);
				double overlapZ = Math.min(box.maxZ, z + 1.0) - Math.max(box.minZ, z);
				double area = Math.max(0.0, overlapX) * Math.max(0.0, overlapZ);
				if (area > bestArea) {
					bestArea = area;
					best = floor.above();
				}
			}
		}
		return best != null ? best : fallback;
	}

	/** 当前碰撞箱压着的实心块：挖掉会直接掉下去。只认立足点那一列，擦到隔壁地板不算。 */
	boolean isStandingSupport(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (pos == null || player == null) return false;
		return pos.equals(standingColumn(client, player).below());
	}

	/** 通道地板不能挖：改挖眼前 1×2，不要原地空走。 */
	private void recoverFromUnsafeFloor(Minecraft client, LocalPlayer player) {
		fileLog(client, "skip-floor-mine target=" + format(currentTarget)
			+ " standCol=" + format(standingColumn(client, player))
			+ " player=" + precisePosition(player));
		releaseMine(client);
		clearMiningTarget(client, "unsafe-floor");
		BlockPos replacement = mode == Mode.ORE ? corridor.adjacentOreToMine(client, player) : null;
		if (replacement == null || isUnsafeFloorMine(client, player, replacement)) {
			replacement = corridor.nextClearableCorridorBlock(client, player);
		}
		if (replacement != null && !isUnsafeFloorMine(client, player, replacement)) {
			setMiningTarget(client, player, replacement, "unsafe-floor-replacement");
		}
		if (currentTarget == null) faceTowardPathCenter(player);
	}

	/**
	 * 只拦会让人掉下去的块：立足点、当前列往下的竖井、通道地板。
	 * 勾选矿在脚下/身旁地板：落地安全（无岩浆/虚空/超深）就挖。
	 */
	boolean isUnsafeFloorMine(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (mode == Mode.DOWN || mode == Mode.AREA || pos == null || player == null) return false;
		BlockPos feet = standingColumn(client, player);
		int horiz = Math.abs(pos.getX() - feet.getX()) + Math.abs(pos.getZ() - feet.getZ());
		int dy = pos.getY() - feet.getY();
		boolean standingSupport = isStandingSupport(client, player, pos);
		boolean landingSafe = BorerFallPolicy.canMineFloorIfLandingSafe(landingDropIfMined(client, player, pos));
		if (wantedBlock(client.level.getBlockState(pos))
			&& BorerOrePolicy.mineAdjacentInsteadOfWait(horiz, dy)) {
			return dy == -1 && !landingSafe;
		}
		if (standingSupport) return true;
		if (pos.getX() == feet.getX() && pos.getZ() == feet.getZ() && pos.getY() < feet.getY()) return true;
		if (!isWalkwayFloor(feet, pos) || wantedBlock(client.level.getBlockState(pos))) return false;
		return !vertical.descendingToOre(client, player);
	}

	/** 挖掉这块之后人会落下几格。立足点/同列下方按当前脚列算；通道地板按那一列算。 */
	int landingDropIfMined(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (pos == null || player == null) return -1;
		BlockPos feet = standingColumn(client, player);
		if (isStandingSupport(client, player, pos)
			|| pos.getX() == feet.getX() && pos.getZ() == feet.getZ() && pos.getY() < feet.getY()) {
			return BorerHazards.safeFallDepthTreatingAir(client, feet, pos);
		}
		if (isWalkwayFloor(feet, pos)) {
			return BorerHazards.safeFallDepthTreatingAir(client, pos.above(), pos);
		}
		return 0;
	}

	/** 脚下一格、四向相邻的通道地板。挖掉会在前方开洞。 */
	private boolean isWalkwayFloor(BlockPos feet, BlockPos pos) {
		if (pos.getY() != feet.getY() - 1) return false;
		return Math.abs(pos.getX() - feet.getX()) + Math.abs(pos.getZ() - feet.getZ()) == 1;
	}

	/** 准星扫到坑里的石头时不要改挖它；勾选矿种除外。 */
	boolean isBelowFeetNonOre(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (pos == null || player == null || mode == Mode.DOWN || mode == Mode.AREA) return false;
		if (pos.getY() >= standingColumn(client, player).getY()) return false;
		if (vertical.descendingToOre(client, player) && isWalkwayFloor(standingColumn(client, player), pos)) return false;
		return !wantedBlock(client.level.getBlockState(pos));
	}

	/** 头或上半身卡进方块时优先挖它，不要求视线。 */
	BlockPos collidingHeadBlock(Minecraft client, LocalPlayer player) {
		AABB box = player.getBoundingBox().move(forward.getStepX() * 0.12, 0.0, forward.getStepZ() * 0.12);
		AABB upper = new AABB(box.minX, box.minY + 0.9, box.minZ, box.maxX, box.maxY + 0.08, box.maxZ);
		return collidingMineable(client, player, upper, true);
	}

	/** 碰撞箱内可挖方块。 */
	private BlockPos collidingMineable(Minecraft client, LocalPlayer player, AABB box, boolean skipFoothold) {
		if (client.level == null) return null;
		BlockPos best = null;
		int bestY = Integer.MIN_VALUE;
		double bestDist = Double.MAX_VALUE;
		Vec3 eye = player.getEyePosition();
		for (int x = Mth.floor(box.minX); x <= Mth.floor(box.maxX - 1.0E-5); x++) {
			for (int y = Mth.floor(box.minY); y <= Mth.floor(box.maxY - 1.0E-5); y++) {
				for (int z = Mth.floor(box.minZ); z <= Mth.floor(box.maxZ - 1.0E-5); z++) {
					BlockPos pos = new BlockPos(x, y, z);
					if (!canPlanMine(client, pos) || !inMiningReach(player, pos)) continue;
					if (skipFoothold && vertical.isClimbFoothold(client, player, pos)) continue;
					BlockState state = client.level.getBlockState(pos);
					boolean intersects = state.getCollisionShape(client.level, pos).toAabbs().stream()
						.map(aabb -> aabb.move(pos))
						.anyMatch(box::intersects);
					if (!intersects) continue;
					double dist = eye.distanceToSqr(Vec3.atCenterOf(pos));
					if (pos.getY() > bestY || pos.getY() == bestY && dist < bestDist) {
						best = pos.immutable();
						bestY = pos.getY();
						bestDist = dist;
					}
				}
			}
		}
		return best;
	}

	/** 该格是否可替换（空气/草等）。 */
	boolean isReplaceable(Minecraft client, BlockPos pos) {
		BlockState state = client.level.getBlockState(pos);
		return (state.isAir() || state.canBeReplaced()) && state.getFluidState().isEmpty();
	}

	/** 空气、可替换方块，或岩浆/水：可以铺石头盖住。 */
	boolean canFillWalkway(Minecraft client, BlockPos pos) {
		if (client.level == null) return false;
		BlockState state = client.level.getBlockState(pos);
		if (state.is(Blocks.BEDROCK) || state.is(Blocks.BARRIER)) return false;
		if (!state.getFluidState().isEmpty()) return true;
		return state.isAir() || state.canBeReplaced();
	}

	/** 下一矿或挡路方块。 */
	BlockPos nextOreOrObstruction(Minecraft client, LocalPlayer player, BlockPos target) {
		BlockHitResult hit = firstMineableHitToward(client, player, target);
		if (hit == null) return null;
		BlockPos pos = hit.getBlockPos();
		if (isUnsafeFloorMine(client, player, pos) || isBelowFeetNonOre(client, player, pos)) return null;
		if (!inMiningReach(player, pos)) return null;
		if (vertical.climbingToOre(client, player) && pos.getY() < standingColumn(client, player).getY()) return null;
		return vertical.climbTargetInsteadOfFoothold(client, player, pos);
	}

	/** 朝目标可见的挡路格。 */
	BlockPos visibleObstructionToward(Minecraft client, LocalPlayer player, BlockPos target) {
		BlockHitResult hit = firstMineableHitToward(client, player, target);
		if (hit == null || hit.getBlockPos().equals(target)) return null;
		return hit.getBlockPos().immutable();
	}

	/** 是否在挖掘距离内。 */
	boolean inMiningReach(LocalPlayer player, BlockPos pos) {
		return BorerAim.inReach(player, pos);
	}

	/** 视线是否通到该格。 */
	boolean canSeeBlock(Minecraft client, LocalPlayer player, BlockPos pos) {
		return visibleHitResult(client, player, pos) != null;
	}

	/** 解析挖这块的准星命中。 */
	private BlockHitResult resolveMiningHit(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (miningAxisAim()) {
			if (!inMiningReach(player, pos)) return null;
			BorerAim.lookAxis(player, pos);
			BlockHitResult axisHit = BorerAim.clipView(client, player);
			boolean axisHits = axisHit != null
				&& axisHit.getBlockPos().equals(pos)
				&& BorerAim.hitInReach(player, axisHit);
			if (axisHits) return axisHit;
			BlockHitResult visible = visibleHitResult(client, player, pos);
			if (visible != null
				&& BorerMiningPolicy.useVisibleFaceWhenAxisMisses(true, false, true)) {
				return visible;
			}
			BlockHitResult toward = firstMineableHitToward(client, player, pos);
			if (toward != null) return toward;
			return axisHit;
		}
		BlockHitResult direct = visibleHitResult(client, player, pos);
		if (direct != null) return direct;
		if (client.hitResult instanceof BlockHitResult pick
			&& pick.getType() == HitResult.Type.BLOCK
			&& pick.getBlockPos().equals(pos)
			&& BorerAim.hitInReach(player, pick)) {
			Vec3 look = BorerAim.lookAlongRay(player.getEyePosition(), pick);
			BlockHitResult verified = BorerAim.verifiedHit(client, player, look, pos);
			if (verified != null) return verified;
			return pick;
		}
		BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
		if (goal != null) {
			BlockHitResult towardGoal = firstMineableHitToward(client, player, goal);
			if (towardGoal != null) return towardGoal;
		}
		return firstMineableHitToward(client, player, pos);
	}

	/** 可挖命中朝。 */
	BlockHitResult firstMineableHitToward(Minecraft client, LocalPlayer player, BlockPos target) {
		return BorerAim.firstMineable(client, player, target, minePos -> canPlanMine(client, minePos));
	}

	/** 可见命中结果。 */
	BlockHitResult visibleHitResult(Minecraft client, LocalPlayer player, BlockPos pos) {
		return BorerAim.visibleHit(client, player, pos, minePos -> shouldMine(client, minePos));
	}

	/** 更新覆盖提示。 */
	void overlay(Minecraft client, String text, int color) {
		status = text;
		if (color == 0xFF5555 || color == 0x55FF55 || color == 0x55FFFF) statusColor = color;
		else statusColor = 0xFFFF55;
	}

	/** 刷新状态 HUD。 */
	private void presentStatusHud(Minecraft client) {
		if (!active || client.player == null) return;
		try {
			preview.emitActive(client);
		} catch (IllegalStateException ignored) {
		}
	}

	/** 发出状态 HUD。 */
	private void emitStatusHud(Minecraft client) {
		if (active && client.player != null) {
			presentHud(client, status, statusColor, hudDetailLine(client));
			return;
		}
		if (showingShaftPreview && !active) {
			presentHud(client, "预览竖井  再按B开挖", 0xFFFFCC33, preview.shaftHint());
			return;
		}
		if (showingHomeRoute && client.player != null) {
			presentHud(client, "回家路线 跟着金色箭头", 0xFFFFCC33, homeRouteDetail(client));
			return;
		}
		BorerScreenHudBridge.hide(host);
	}

	/** 展示指定动作 HUD。 */
	private void presentHud(Minecraft client, String action, int color, String detail) {
		var frame = hudFrames.update(action, color, detail, System.nanoTime() / 1_000_000L);
		String text = frame.action();
		String extra = frame.detail();
		color = frame.color();
		if (BorerScreenHudBridge.show(host, text, color, extra)) return;
		if (client.player == null) return;
		try {
			BorerHud.draw(client.player, text, color, extra);
		} catch (IllegalStateException ignored) {
			if (text.equals(lastHudAction) && extra.equals(lastHudDetail)) return;
			lastHudAction = text;
			lastHudDetail = extra;
			String combined = extra.isBlank() ? "[盾构机] " + text : "[盾构机] " + text + "  |  " + extra;
			client.gui.hud.setOverlayMessage(Component.literal(combined).withColor(color), false);
		}
	}

	/** HUD 详情行。 */
	private String hudDetailLine(Minecraft client) {
		if (goingHome) {
			LocalPlayer player = client.player;
			if (returningToPortal) {
				String portal = trail.portal() == null || player == null
					? "沿路点飞回"
					: "门 " + compass(player.blockPosition(), trail.portal());
				boolean lavaAbove = player != null && (isLava(client, player.blockPosition().above(2))
					|| isLava(client, player.blockPosition().above(3)));
				String path = lavaAbove
					? (escapeShaft == null ? "沿巷道躲开岩浆" : "↑天井 " + compass(player.blockPosition(), escapeShaft))
					: "沿挖过的巷道飞回";
				return portal + "  |  " + path + "  |  剩余 " + trail.remainingTowardHome(client, player);
			}
			return "沿挖过的原路返回  |  剩余 " + trail.remainingTowardHome(client, player) + " 路点";
		}
		String lootDetail = loot.hudDetail();
		if (lootDetail != null) return lootDetail;
		if (mode == Mode.ORE) {
			BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
			if (goal != null) {
				String kind = sideOreTargetPos != null ? "顺路" : "目标";
				return mode.label + " " + wantedLabel() + "  " + kind + " " + format(goal);
			}
			return ores.status(client);
		}
		return mode.label + "  朝向 " + directionLabel(forward);
	}

	/** 封堵/铺路选用的物品、方块与手。 */
	public static final class SealChoice {
		final Item item;
		final Block block;
		final InteractionHand hand;

		SealChoice(Item item, Block block, InteractionHand hand) {
			this.item = item;
			this.block = block;
			this.hand = hand;
		}

		/** 选用的物品。 */
		Item item() {
			return item;
		}

		/** 对应方块。 */
		Block block() {
			return block;
		}

		/** 用哪只手放置。 */
		InteractionHand hand() {
			return hand;
		}
	}

	/** 该格是否为岩浆流体。 */
	boolean isLava(Minecraft client, BlockPos pos) {
		return BorerHazards.isLavaFluid(client, pos);
	}

	/** 找矿模式勾选了岩浆块。 */
	boolean magmaMining() {
		return mode == Mode.ORE && OreTarget.parseList(oreConfig()).contains(OreTarget.MAGMA);
	}

	/** 向前、向下、找矿时顺路的岩浆块可以蹲着走；区域挖保留自己的走位规则。 */
	boolean magmaWalk() {
		return mode != Mode.AREA;
	}

	/** 这块岩浆块下面、四周以及上面落脚格四周都没有岩浆，就能蹲着站上去。 */
	boolean safeMagmaFloor(Minecraft client, BlockPos pos) {
		if (!magmaWalk() || !BorerHazards.isMagma(client, pos)) return false;
		boolean lavaNear = BorerHazards.isLavaFluid(client, pos.below()) || BorerHazards.isLavaFluid(client, pos.above());
		for (Direction side : Direction.Plane.HORIZONTAL) {
			if (BorerHazards.isLavaFluid(client, pos.relative(side)) || BorerHazards.isLavaFluid(client, pos.above().relative(side))) lavaNear = true;
		}
		return BorerLiquidPolicy.safeMagmaFloor(true, true, lavaNear);
	}

	/** 从这一列往下穿过空气（最多 3 格）落到的是安全岩浆块。 */
	boolean dropOntoSafeMagma(Minecraft client, BlockPos column) {
		if (!magmaWalk()) return false;
		BlockPos pos = column.below();
		for (int depth = 0; depth <= 3; depth++, pos = pos.below()) {
			if (BorerHazards.isMagma(client, pos)) return BorerLiquidPolicy.dropOntoSafeMagma(depth, safeMagmaFloor(client, pos));
			BlockState state = client.level.getBlockState(pos);
			if (!state.getFluidState().isEmpty() || !state.isAir() && !state.canBeReplaced()) return false;
		}
		return false;
	}

	/** 站在或将踩上岩浆块：脚下和四周没有岩浆就蹲着照常挖、照常走。 */
	boolean sneakOnMagma(Minecraft client, LocalPlayer player) {
		if (!magmaWalk() || isFlying(player)) return false;
		BlockPos feet = player.blockPosition();
		boolean magmaFloor = BorerHazards.playerOnMagma(client, player) || BorerHazards.isMagma(client, feet.relative(forward).below())
			|| dropOntoSafeMagma(client, feet) || dropOntoSafeMagma(client, feet.relative(forward));
		boolean lavaNear = false;
		for (BlockPos level : new BlockPos[]{feet, feet.below()}) {
			if (BorerHazards.isLavaFluid(client, level)) lavaNear = true;
			for (Direction side : Direction.Plane.HORIZONTAL) {
				if (BorerHazards.isLavaFluid(client, level.relative(side))) lavaNear = true;
			}
		}
		return BorerLiquidPolicy.sneakOnMagma(true, magmaFloor, BorerHazards.playerTouchedLava(client, player), player.isInWater(), lavaNear);
	}

	/** 脚下或前方没有实体立足点、或前面是岩浆/水，就不能按前进。安全落差可以走：默认最多 3 格，Meteor NoFall 开着则更深。 */
	boolean unsafeToWalk(Minecraft client, LocalPlayer player) {
		BlockPos feet = player.blockPosition();
		BlockPos next = feet.relative(forward);
		if (isLava(client, next) || isLava(client, next.below()) || isLava(client, feet.below())) return true;
		if (BorerHazards.isWater(client, next) || BorerHazards.isWater(client, next.below()) || BorerHazards.isWater(client, feet.below())) return true;
		// Flight keeps its altitude here. On Meteor, the sneak key would descend.
		if (isFlying(player)) return false;
		if ((BorerHazards.isMagma(client, next.below()) || BorerHazards.isMagma(client, feet.below()))
			&& !sneakOnMagma(client, player)) return true;
		if (!player.onGround()) return true;
		// Fall-depth scans count magma as a hazard; stepping or dropping (<= 3) onto lava-free magma is safe while crouched.
		if (dropOntoSafeMagma(client, next)) return false;
		if (mode == Mode.DOWN || mode == Mode.AREA) return !BorerHazards.canWalkOrFallInto(client, next);
		return !BorerFallPolicy.canWalk(BorerHazards.safeFallDepth(client, next));
	}

	/** 前方能平走过，或落差在允许范围内（默认 3 格，Meteor NoFall 开着则更深）。 */
	private boolean canStepDownSafely(Minecraft client, LocalPlayer player) {
		return columnWalkableForDescend(client, navigationColumn(client, player).relative(forward));
	}

	/** 前方柱是否可下。 */
	private boolean columnWalkableForDescend(Minecraft client, BlockPos front) {
		if (isLava(client, front) || isLava(client, front.below()) || isLava(client, front.below(2))) return false;
		if (BorerHazards.isWater(client, front) || BorerHazards.isWater(client, front.below()) || BorerHazards.isWater(client, front.below(2))) return false;
		if (BorerHazards.isMagma(client, front.below()) || BorerHazards.isMagma(client, front.below(2))) return false;
		return BorerStairPolicy.shouldWalkWhileDescending(BorerHazards.safeFallDepth(client, front));
	}

	/** 前方一格台阶是否可走。 */
	private boolean walkableOneBlockStepAhead(Minecraft client, LocalPlayer player) {
		return isWalkableOneBlockStep(client, player, standingColumn(client, player).relative(forward));
	}

	/** Meteor Step 能跨的 1 格高台阶：头顶两格已通才走，1×2 天花板挡住就还是挖。 */
	boolean isWalkableOneBlockStep(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (pos == null || player == null) return false;
		BlockPos feet = standingColumn(client, player);
		if (pos.getY() != feet.getY()) return false;
		if (Math.abs(pos.getX() - feet.getX()) + Math.abs(pos.getZ() - feet.getZ()) != 1) return false;
		if (!isStandable(client, pos)) return false;
		boolean headroom = isReplaceable(client, pos.above()) && isReplaceable(client, pos.above(2));
		return BorerStairPolicy.walkUpOneBlockStep(
			BorerFlight.canStepOneBlock(player), true, headroom, vertical.climbingToOre(client, player));
	}

	/** 只允许安全落差：默认最多 3 格，开了 NoFall 则跟盾构同一套判定。 */
	boolean safeShortDropTowardLoot(Minecraft client, LocalPlayer player) {
		BlockPos next = player.blockPosition().relative(forward);
		if (isLava(client, next) || isLava(client, next.below()) || isLava(client, next.below(2))) return false;
		if (BorerHazards.isWater(client, next) || BorerHazards.isWater(client, next.below()) || BorerHazards.isWater(client, next.below(2))) return false;
		return BorerHazards.canWalkOrFallInto(client, next);
	}

	/** 玩家是否在飞。 */
	private static boolean isFlying(LocalPlayer player) {
		return BorerFlight.isFlying(player);
	}

	/** 是否在下界。 */
	private static boolean inNether(Minecraft client) {
		return client.level != null && client.level.dimension().equals(Level.NETHER);
	}

	/** 过门后在身边扫紫色门方块，记下最近的一格。 */
	private static BlockPos findNearbyPortal(Minecraft client, LocalPlayer player) {
		if (client.level == null || player == null) return null;
		BlockPos feet = player.blockPosition();
		BlockPos best = null;
		double bestDist = Double.MAX_VALUE;
		int radius = 16;
		for (int dy = -10; dy <= 10; dy++) {
			for (int dx = -radius; dx <= radius; dx++) {
				for (int dz = -radius; dz <= radius; dz++) {
					BlockPos pos = feet.offset(dx, dy, dz);
					if (!client.level.hasChunkAt(pos)) continue;
					if (!client.level.getBlockState(pos).is(Blocks.NETHER_PORTAL)) continue;
					double distance = player.position().distanceToSqr(Vec3.atCenterOf(pos));
					if (distance < bestDist) {
						bestDist = distance;
						best = pos.immutable();
					}
				}
			}
		}
		return best;
	}

	/** 把视角对准目标。 */
	void lookAt(LocalPlayer player, BlockPos pos) {
		if (mode == Mode.AREA && BorerAreaPolicy.freeAimMining()) {
			BorerAim.lookAtBlockCenter(player, pos);
			return;
		}
		if (miningAxisAim()) {
			BorerAim.lookAxis(player, pos);
			return;
		}
		lookFree(player, Vec3.atCenterOf(pos));
	}

	/** 轴向能打到就轴向；打不到但可见面能打到就对着可见面。 */
	void lookAtMiningHit(Minecraft client, LocalPlayer player, BlockHitResult hit) {
		if (hit == null) return;
		if (mode == Mode.AREA && BorerAreaPolicy.freeAimMining()) {
			BorerAim.lookAtBlockCenter(player, hit.getBlockPos());
			return;
		}
		if (miningAxisAim()) {
			BorerAim.lookAxis(player, hit.getBlockPos());
			BlockHitResult after = BorerAim.clipView(client, player);
			if (after != null
				&& after.getBlockPos().equals(hit.getBlockPos())
				&& BorerAim.hitInReach(player, after)) {
				return;
			}
		}
		// Keep the ray which was actually verified. Moving the hit sideways into
		// the face can send a shallow upward ray into the block below the ore.
		lookFree(player, BorerAim.lookAlongRay(player.getEyePosition(), hit));
	}

	/** 已经在可挖距离内：对准再挖，不要走过去把视角拧向矿。 */
	private boolean keepMiningInReach(Minecraft client, LocalPlayer player, BlockPos pos) {
		BlockHitResult hit = resolveMiningHit(client, player, pos);
		if (hit == null || !hit.getBlockPos().equals(pos)) {
			releaseMine(client);
			fileLog(client, "aim-miss-real target=" + format(pos)
				+ " actual=" + (hit == null ? "-" : format(hit.getBlockPos()))
				+ " player=" + precisePosition(player));
			return false;
		}
		lookAtMiningHit(client, player, hit);
		hit = BorerAim.clipView(client, player);
		boolean inReach = hit != null && BorerAim.hitInReach(player, hit);
		if (!BorerMiningPolicy.allowAttack(pos, hit == null ? null : hit.getBlockPos(), inReach)) {
			releaseMine(client);
			fileLog(client, "aim-miss-real target=" + format(pos)
				+ " actual=" + (hit == null ? "-" : format(hit.getBlockPos()))
				+ " player=" + precisePosition(player));
			return false;
		}
		client.hitResult = hit;
		client.crosshairPickEntity = null;
		if (!place.selectMiningTool(client, player, pos)) return true; // Handled pause/stop, not a navigation fallback.
		applyMineCadence(client, player, pos, !timingActive || currentTarget == null || !pos.equals(currentTarget), false);
		client.options.keyUp.setDown(false);
		if (mode == Mode.AREA) {
			// 够得到就悬停挖，松方向键；不要边挖边横移晃身子。
			client.options.keyDown.setDown(false);
			client.options.keyLeft.setDown(false);
			client.options.keyRight.setDown(false);
			client.options.keyJump.setDown(false);
			if (!BorerAreaPolicy.hoverWhileMining(true)) {
				nudgeToColumnCenter(client, player);
			}
		}
		return true;
	}

	/** 准星是否打到目标。 */
	private boolean aimHitsTarget(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (pos == null || player == null || client.level == null) return false;
		BlockHitResult hit = resolveMiningHit(client, player, pos);
		if (hit == null || !hit.getBlockPos().equals(pos)) return false;
		lookAtMiningHit(client, player, hit);
		hit = BorerAim.clipView(client, player);
		return BorerMiningPolicy.allowAttack(pos, hit == null ? null : hit.getBlockPos(),
			hit != null && BorerAim.hitInReach(player, hit));
	}

	/** 把视角对准目标。 */
	void lookAt(LocalPlayer player, Vec3 target) {
		if (mode == Mode.AREA && currentTarget != null && BorerAreaPolicy.freeAimMining()) {
			BorerAim.lookAtBlockCenter(player, currentTarget);
			return;
		}
		if (miningAxisAim() && currentTarget != null) {
			BorerAim.lookAxis(player, currentTarget);
			return;
		}
		lookFree(player, target);
	}

	/** 自由瞄准（非轴向）。 */
	private static void lookFree(LocalPlayer player, Vec3 target) {
		RotationAim.apply(player, RotationAim.lookAt(player, target));
	}

	/** 面朝当前前进方向。 */
	void faceForward(LocalPlayer player) {
		RotationAim.apply(player, BorerAim.yawOf(forward), 0.0F);
	}

	/** 朝路径中心。 */
	void faceTowardPathCenter(LocalPlayer player) {
		if (axisAim()) {
			faceForward(player);
			return;
		}
		BlockPos ahead = player.blockPosition().relative(forward);
		Vec3 target = new Vec3(ahead.getX() + 0.5, player.getEyeY(), ahead.getZ() + 0.5);
		Vec3 delta = target.subtract(player.getEyePosition());
		RotationAim.apply(player, RotationAim.yawToward(delta.x, delta.z), 0.0F);
	}

	/** 居中后按前进。 */
	void walkForwardCentered(Minecraft client, LocalPlayer player) {
		boolean centering = mode == Mode.ORE && offColumnCenter(client, player);
		if (centering && Boolean.TRUE.equals(BorerFlight.meteorFlightActive())) {
			if (!oreCenteringFlight.limit(oreCenteringReceipt(client))) {
				releaseMine(client);
				oreCenteringSpeedUnavailable = true;
				return;
			}
			oreCenteringThisTick = true;
		}
		if (centering) faceForward(player); else faceTowardPathCenter(player);
		nudgeToColumnCenter(client, player);
		client.options.keyUp.setDown(!centering);
		attemptedForward = !centering;
		rememberOreMove(player);
	}

	private static Path oreCenteringReceipt(Minecraft client) {
		return client.gameDirectory.toPath().resolve("config/twob2tkit/ore-centering-flight-speed.bak");
	}

	private void recoverOreCenteringFlight(Minecraft client) {
		try { oreCenteringFlight.recover(oreCenteringReceipt(client)); }
		catch (java.io.IOException e) { fileLog(client, "ore-centering-flight-recover-failed " + e.getMessage()); }
	}

	private void beginOreCenteringTick() {
		// Restore the preceding movement tick's speed before protection or another task takes over.
		oreCenteringFlight.release();
		oreCenteringThisTick = false;
		oreCenteringSpeedUnavailable = false;
	}

	private void finishOreCenteringTick(Minecraft client) {
		if (!active) return;
		if (oreCenteringSpeedUnavailable) {
			// Keep an airborne player supported when precision movement cannot be acquired.
			meteorFlightHeldByEngine = false;
			stop(client, "无法设置 Meteor 飞行低速，已停挖保留当前位置");
		} else if (oreCenteringThisTick) {
			status = "飞行减速，对准矿道中心";
		}
	}

	void rememberOreMove(LocalPlayer player) {
		if (mode == Mode.ORE) oreMoveLook = new RotationAim.Look(player.getYRot(), player.getXRot());
	}
	BlockPos navigationColumn(Minecraft client, LocalPlayer player) {
		return BorerCenterPolicy.navigationColumn(player.blockPosition(), standingColumn(client, player), mode == Mode.ORE);
	}

	/** 飞向当前目标块，不沿巷道朝向按 W。 */
	void approachMiningBlock(Minecraft client, LocalPlayer player, BlockPos dest) {
		if (dest == null || player == null) return;
		BlockPos feet = player.blockPosition();
		boolean sameCol = feet.getX() == dest.getX() && feet.getZ() == dest.getZ();
		boolean below = BorerApproachPolicy.descend(dest.getY(), player.getY());
		if (BorerApproachPolicy.dropDownSameColumn(sameCol, below)) {
			fallDown(client, player, "竖井够不着，下去再挖");
			clearMiningTarget(client, "out-of-reach-drop");
			return;
		}
		if (BorerApproachPolicy.enableFlight(isFlying(player), dest.getY(), player.getY())) {
			enableMeteorFlight(player);
		}
		lockHeadingToward(feet, dest);
		RotationAim.apply(player, RotationAim.lookAt(player, Vec3.atCenterOf(dest)));
		double horiz = Math.hypot(dest.getX() + 0.5 - player.getX(), dest.getZ() + 0.5 - player.getZ());
		boolean go = BorerApproachPolicy.holdForward(horiz);
		boolean up = BorerApproachPolicy.ascend(dest.getY(), player.getY()) && isFlying(player);
		boolean down = below && isFlying(player);
		client.options.keyAttack.setDown(false);
		client.options.keyUp.setDown(go);
		client.options.keyJump.setDown(up);
		client.options.keyShift.setDown(down && !up);
		attemptedForward = go;
		rememberOreMove(player);
	}

	/** 矿就在附近更高/更低处：站住挖阶梯，不要沿已挖通道走回头。 */
	private boolean holdForNearbyVerticalOre(Minecraft client, LocalPlayer player) {
		if (mode != Mode.ORE) return false;
		BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
		if (goal == null) return false;
		BlockPos feet = standingColumn(client, player);
		int dx = goal.getX() - feet.getX();
		int dz = goal.getZ() - feet.getZ();
		int horiz = Math.abs(dx) + Math.abs(dz);
		boolean needVertical = needsVerticalRoute(feet, goal);
		if (BorerCenterPolicy.stayAndClimb(horiz, needVertical)) {
			client.options.keyUp.setDown(false);
			client.options.keyLeft.setDown(false);
			client.options.keyRight.setDown(false);
			boolean frontOpen = !hasCollision(client, standingColumn(client, player).relative(forward))
				&& !hasCollision(client, standingColumn(client, player).relative(forward).above());
			BlockPos adjacent = corridor.adjacentOreToMine(client, player);
			if (adjacent != null && BorerOrePolicy.mineAdjacentInsteadOfHold(horiz,
				goal.getY() - feet.getY(), frontOpen)) {
				setMiningTarget(client, player, adjacent, "adjacent-ore-instead-of-hold");
				status = "改挖身旁矿 " + format(adjacent) + BorerAim.reachInfo(player, adjacent);
				overlay(client, status, 0xFFFF55);
				return true;
			}
			status = "矿在附近" + (goal.getY() > feet.getY() ? "更高处" : "更低处") + "，不退出通道 " + format(goal);
			overlay(client, status, 0xFFFF55);
			return true;
		}
		if (!BorerCenterPolicy.headingReducesDistance(forward.getStepX(), forward.getStepZ(), dx, dz)) {
			lockHeadingToward(feet, goal);
			if (!BorerCenterPolicy.headingReducesDistance(forward.getStepX(), forward.getStepZ(), dx, dz)) {
				client.options.keyUp.setDown(false);
				// 矿在正上/正下方：没有可走的朝向。必须刷新状态并限时跳过，
				// 否则 HUD 一直停在上一条（如「确认服务器已挖掉」）且原地永远不动。
				noApproachHeadingTicks++;
				if (BorerCenterPolicy.skipWithoutApproachHeading(noApproachHeadingTicks, ROUTE_TIMEOUT_TICKS)) {
					noApproachHeadingTicks = 0;
					ores.skipActive(client, "矿点在正" + (goal.getY() > feet.getY() ? "上方" : "下方") + "，没有可接近的方向");
					return true;
				}
				status = "矿在正" + (goal.getY() > feet.getY() ? "上方" : "下方") + "，正在找接近方向 " + format(goal);
				overlay(client, status, 0xFFFF55);
				return true;
			}
		}
		noApproachHeadingTicks = 0;
		return false;
	}

	private int noApproachHeadingTicks;

	/** 是否偏出格子中心。 */
	private boolean offColumnCenter(Minecraft client, LocalPlayer player) {
		BlockPos feet = navigationColumn(client, player);
		Direction right = forward.getClockWise();
		double side = BorerCenterPolicy.sideOffset(
			player.getX(), player.getZ(), feet.getX(), feet.getZ(), right.getStepX(), right.getStepZ());
		return BorerCenterPolicy.centerBeforeForward(side);
	}

	/**
	 * 统一选定一块要挖的方块，并保存「当时的身体列 + 通道朝向」。
	 * 后续找矿可以继续转头，但不能再用新朝向把已选的正前方误判成侧墙。
	 */
	void setMiningTarget(Minecraft client, LocalPlayer player, BlockPos target, String reason) {
		if (target == null) {
			clearMiningTarget(client, reason);
			return;
		}
		BlockPos selected = target.immutable();
		boolean changed = currentTarget == null || !currentTarget.equals(selected);
		if (changed && client.level != null) {
			var state = client.level.getBlockState(selected);
			boolean falling = state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock;
			int count = reappearance.observe(selected, client.level.getGameTime(),
				!state.isAir() && !state.canBeReplaced(), falling);
			if (count > 0) {
				fileLog(client, "block-reappeared target=" + format(selected) + " block=" + blockLabel(client, selected)
					+ " count=" + count + " reason=" + reason + " player=" + precisePosition(player));
				if (BorerMiningPolicy.suppressReappearedBlock(count)) {
					suppressMiningTarget(client, selected, 600, "reappeared");
					if (currentTarget != null) clearMiningTarget(client, "block-reappeared");
					return;
				}
			}
		}
		currentTarget = selected;
		clearConfirmTicks = 0;
		if (changed) {
			if (aimMissTarget != null && !aimMissTarget.equals(selected)) resetAimMissProgress();
			corridorHeading = forward;
			corridorOrigin = player.blockPosition().immutable();
			lastMiningTarget = null;
			miningTargetTicks = 0;
			miningRetryCount = 0;
			lastDestroyStage = -1;
			fileLog(client, "target-set reason=" + reason
				+ " target=" + format(selected)
				+ " origin=" + format(corridorOrigin)
				+ " heading=" + directionLabel(corridorHeading)
				+ " player=" + precisePosition(player));
		}
	}

	/** 方块仍是同一条路径的一部分时换到它，保留原始通道上下文。 */
	private void replaceMiningTarget(Minecraft client, BlockPos target, String reason) {
		if (target == null) {
			clearMiningTarget(client, reason);
			return;
		}
		BlockPos selected = target.immutable();
		if (selected.equals(currentTarget)) return;
		BlockPos previous = currentTarget;
		currentTarget = selected;
		if (aimMissTarget != null && !aimMissTarget.equals(selected)) resetAimMissProgress();
		if (corridorHeading == null) corridorHeading = forward;
		if (corridorOrigin == null && client.player != null) corridorOrigin = client.player.blockPosition().immutable();
		lastMiningTarget = null;
		miningTargetTicks = 0;
		miningRetryCount = 0;
		lastDestroyStage = -1;
		clearConfirmTicks = 0;
		miningSelectedOre = false;
		fileLog(client, "target-replace reason=" + reason
			+ " from=" + (previous == null ? "-" : format(previous))
			+ " to=" + format(selected)
			+ " origin=" + (corridorOrigin == null ? "-" : format(corridorOrigin))
			+ " heading=" + (corridorHeading == null ? "-" : directionLabel(corridorHeading)));
	}

	/** 挖矿目标。 */
	void clearMiningTarget(Minecraft client, String reason) {
		if (currentTarget != null) {
			fileLog(client, "target-clear reason=" + reason
				+ " target=" + format(currentTarget)
				+ " origin=" + (corridorOrigin == null ? "-" : format(corridorOrigin))
				+ " heading=" + (corridorHeading == null ? "-" : directionLabel(corridorHeading))
				+ " crosshair=" + crosshairLabel(client));
		}
		currentTarget = null;
		corridorHeading = null;
		corridorOrigin = null;
		lastMiningTarget = null;
		miningTargetTicks = 0;
		miningRetryCount = 0;
		lastDestroyStage = -1;
		clearConfirmTicks = 0;
		miningSelectedOre = false;
		resetMineTimingSample();
	}

	/** 按记忆应用点/按挖矿节奏。 */
	void applyMineCadence(Minecraft client, LocalPlayer player, BlockPos pos, boolean newTarget, boolean retry) {
		oreTunnel.releaseHold(); // Key-driven mining is not registered by us: SpeedMine must be paused again first.
		if (newTarget && mode==Mode.ORE && !goingHome && oreTunnel.trySingleTap(client,pos)) return;
		holdMineCadence(client, player, pos, newTarget, retry);
	}

	/** Ordinary click-and-hold without the one-shot tap that waits for its own receipt. */
	void holdMineCadence(Minecraft client, LocalPlayer player, BlockPos pos, boolean newTarget, boolean retry) {
		float progress = destroyProgress(player, pos);
		if (newTarget || timingKey == null || !timingActive) {
			timingKey = mineTimingKey(player, pos);
			timingTicks = 0;
			timingHeld = false;
			timingActive = true;
			timingProgress = progress;
			timingVanillaInsta = BorerInstaPolicy.oneClickBreaks(progress);
			lastClickWasInsta = BorerMineTimingPolicy.tapSized(progress);
		}
		timingProgress = Math.max(timingProgress, progress);
		timingVanillaInsta = timingVanillaInsta || BorerInstaPolicy.oneClickBreaks(progress);
		BorerMineTimingPolicy.Memory remembered = mineTimings.get(timingKey);
		boolean crack = client.gameMode != null && BorerMineTimingPolicy.crackComplete(client.gameMode.getDestroyStage());
		boolean click = BorerMineTimingPolicy.shouldClick(remembered, progress, newTarget, retry, timingTicks);
		boolean hold = BorerMineTimingPolicy.shouldHold(remembered, progress, timingTicks, crack);
		if (click) {
			KeyMapping.click(InputConstants.getKey(client.options.keyAttack.saveString()));
		}
		client.options.keyAttack.setDown(hold);
		if (hold) {
			timingHeld = true;
			if (!BorerMineTimingPolicy.tapSized(progress)) lastClickWasInsta = false;
		}
		timingTicks++;
	}

	/** 对该格的破坏进度。 */
	private static float destroyProgress(LocalPlayer player, BlockPos pos) {
		if (player == null || pos == null || player.level() == null) return 0.0f;
		BlockState state = player.level().getBlockState(pos);
		if (state.isAir()) return 0.0f;
		return state.getDestroyProgress(player, player.level(), pos);
	}

	/** 本工具+方块的节奏键。 */
	private String mineTimingKey(LocalPlayer player, BlockPos pos) {
		if (player == null || pos == null || player.level() == null) {
			return BorerMineTimingPolicy.key("hand", "", 0, 0, false, "unknown");
		}
		ItemStack stack = player.getMainHandItem();
		String tool = stack.isEmpty() ? "hand" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
		String block = BorerText.blockId(player.level().getBlockState(pos));
		return BorerMineTimingPolicy.key(
			tool,
			BorerItems.enchantSignature(stack),
			BorerItems.hasteLevel(player),
			BorerItems.conduitLevel(player),
			player.isUnderWater(),
			block);
	}

	/** 记下本格挖矿节奏。 */
	private void recordMineTiming(Minecraft client) {
		if (!timingActive || timingKey == null) return;
		BorerMineTimingPolicy.Memory observed = BorerMineTimingPolicy.remember(timingHeld, timingTicks, timingProgress);
		if (observed != null && mineTimings.put(timingKey, observed)) {
			fileLog(client, "mine-timing key=" + timingKey
				+ " insta=" + observed.insta()
				+ " holdTicks=" + observed.holdTicks());
			mineTimings.save(client);
		}
		resetMineTimingSample();
	}

	/** 清空本格节奏采样。 */
	private void resetMineTimingSample() {
		timingKey = null;
		timingTicks = 0;
		timingHeld = false;
		timingActive = false;
		timingVanillaInsta = false;
		timingProgress = 0.0f;
	}

	/** 是否允许规划挖该格。 */
	boolean canPlanMine(Minecraft client, BlockPos pos) {
		if (mode == Mode.AREA && areaMin != null && areaMax != null) {
			if (!areaRunner.allowsMiningTarget(pos)) return false;
			return canMineFlightObstruction(client, pos);
		}
		return BorerMiningPolicy.canSelectTarget(
			shouldMine(client, pos), isMiningTargetSuppressed(client, pos));
	}

	/**
	 * 扫区域里「这口井还有没有可挖」：只看区域边界与可挖性，不锁当前竖井列。
	 * 换井时若走 {@link #canPlanMine}，别的列全被当成空，会误报「竖井已全部挖完」。
	 */
	boolean canSurveyAreaMine(Minecraft client, BlockPos pos) {
		if (mode != Mode.AREA || areaMin == null || areaMax == null) {
			return canPlanMine(client, pos);
		}
		if (!BorerAreaPolicy.containsXZ(
			pos.getX(), pos.getZ(),
			areaMin.getX(), areaMin.getZ(), areaMax.getX(), areaMax.getZ())) {
			return false;
		}
		if (pos.getY() > areaMax.getY()) return false;
		if (BorerAreaPolicy.belowBottom(areaBoundedDown, pos.getY(), areaMin.getY())) {
			return false;
		}
		return BorerMiningPolicy.canSelectTarget(
			shouldMine(client, pos), isMiningTargetSuppressed(client, pos));
	}

	/** 飞换井挡路：不受区域边界限制。头顶土在 areaMax 之上也要挖。 */
	boolean canMineFlightObstruction(Minecraft client, BlockPos pos) {
		return BorerMiningPolicy.canSelectTarget(
			shouldMine(client, pos), isMiningTargetSuppressed(client, pos));
	}

	/** 清理过期抑制目标。 */
	private void pruneSuppressedMiningTargets(Minecraft client) {
		if (client.level == null || suppressedMiningTargets.isEmpty()) return;
		long now = client.level.getGameTime();
		suppressedMiningTargets.entrySet().removeIf(entry ->
			!BorerMiningPolicy.suppressionActive(now, entry.getValue()));
	}

	/** 目标是否被抑制。 */
	boolean isMiningTargetSuppressed(Minecraft client, BlockPos pos) {
		if (client.level == null || pos == null) return false;
		Long until = suppressedMiningTargets.get(pos);
		if (until == null) return false;
		if (!BorerMiningPolicy.suppressionActive(client.level.getGameTime(), until)) {
			suppressedMiningTargets.remove(pos);
			return false;
		}
		return true;
	}

	/** 暂时跳过该挖矿目标。 */
	private void suppressMiningTarget(Minecraft client, BlockPos pos, int ticks, String reason) {
		if (client.level == null || pos == null || wantedBlock(client.level.getBlockState(pos))) return;
		long until = client.level.getGameTime() + Math.max(1, ticks);
		suppressedMiningTargets.put(pos.immutable(), until);
		fileLog(client, "target-suppress reason=" + reason + " target=" + format(pos) + " until=" + until);
	}

	/**
	 * 跨 clear/reselect 累计真实准星失败。普通挡路到 10 秒后短期排除；
	 * 勾选矿本身到 10 秒后走矿脉 skip 流程，不能每 tick 重置成永不超时。
	 */
	private boolean recordAimMiss(Minecraft client, BlockPos pos, String reason) {
		if (client.level == null || pos == null) return false;
		if (!pos.equals(aimMissTarget)) {
			aimMissTarget = pos.immutable();
			aimMissTicks = 1;
		} else {
			aimMissTicks++;
		}
		if (aimMissTicks == 1 || aimMissTicks % MINING_RETRY_TICKS == 0) {
			fileLog(client, "aim-miss-progress reason=" + reason + " target=" + format(pos)
				+ " ticks=" + aimMissTicks + " crosshair=" + crosshairLabel(client));
		}
		if (aimMissTicks < MINING_STALL_TICKS) return false;
		if (mode == Mode.ORE && !goingHome && !loot.active() && reason.equals("aim-miss-unsafe")
				&& pocketFlight.beginPocketEscape(client, false)) {
			resetAimMissProgress();
			return true;
		}
		boolean selectedOre = wantedBlock(client.level.getBlockState(pos));
		resetAimMissProgress();
		if (selectedOre) {
			return ores.skipActive(client, "真实准星连续 10 秒未命中矿石 " + format(pos));
		}
		if (BorerMiningPolicy.shouldSuppressRetry(false, true)) {
			suppressMiningTarget(client, pos, STALLED_BLOCK_SUPPRESS_TICKS, "10s-real-aim-miss");
		}
		return false;
	}

	void escapeRepeatedBedrock(Minecraft client) {
		resetAimMissProgress();
		clearMiningTarget(client, "bedrock-skip-loop");
		pocketFlight.beginPocketEscape(client, true);
	}

	/** 瞄准进度。 */
	void resetAimMissProgress() {
		aimMissTarget = null;
		aimMissTicks = 0;
	}

	/** 是否通道侧壁不该挖。 */
	private boolean isOffCorridorWall(Minecraft client, LocalPlayer player, BlockPos pos) {
		if (mode == Mode.AREA) return false;
		if (pos == null || player == null || client.level == null) return false;
		if (wantedBlock(client.level.getBlockState(pos))) return false;
		BlockPos ore = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
		if (mode == Mode.ORE && ore != null && pos.distManhattan(ore) == 1) {
			boolean inReach = wantedBlock(client.level.getBlockState(ore)) && BorerAim.inReach(player, ore);
			BlockHitResult obstruction = inReach ? firstMineableHitToward(client, player, ore) : null;
			if (BorerMiningPolicy.allowAdjacentOreClearance(inReach, pos.distManhattan(ore),
				obstruction != null && pos.equals(obstruction.getBlockPos()),
				canPlanMine(client, pos) && !isUnsafeFloorMine(client, player, pos) && !isBelowFeetNonOre(client, player, pos))) return false;
		}
		boolean current = pos.equals(currentTarget) && corridorOrigin != null && corridorHeading != null;
		BlockPos feet = current ? corridorOrigin : player.blockPosition();
		Direction heading = current ? corridorHeading : forward;
		Direction right = heading.getClockWise();
		return BorerCenterPolicy.isOffCorridorWall(
			feet.getX(), feet.getZ(), pos.getX(), pos.getZ(),
			heading.getStepX(), heading.getStepZ(), right.getStepX(), right.getStepZ(), effectiveWidth());
	}

	/** 前方 1×2 是空气且落差在允许范围内。0 表示平地或不能走。 */
	int safeDropAhead(Minecraft client, LocalPlayer player) {
		if (player == null || isFlying(player)) return 0;
		BlockPos next = player.blockPosition().relative(forward);
		if (hasCollision(client, next) || hasCollision(client, next.above())) return 0;
		int drop = BorerHazards.safeFallDepth(client, next);
		return BorerFallPolicy.shouldWalkIntoDrop(drop, vertical.climbingToOre(client, player)) ? drop : 0;
	}

	/** 松开潜行、对齐通道中心，走进安全落差。有 NoFall 时更深的坑也走。 */
	private boolean walkIntoSafeDrop(Minecraft client, LocalPlayer player) {
		int drop = safeDropAhead(client, player);
		if (!BorerFallPolicy.abandonMineAndWalkDrop(drop, true)) return false;
		releaseMine(client);
		clearMiningTarget(client, "walk-safe-drop");
		client.options.keyShift.setDown(false);
		faceForward(player);
		nudgeToColumnCenter(client, player);
		client.options.keyUp.setDown(true);
		attemptedForward = true;
		status = "前方 " + drop + " 格落差，直接落下"
			+ (BorerFlight.meteorNoFallActive() ? "（NoFall）" : "");
		overlay(client, status, 0x55FFFF);
		fileLog(client, "walk-drop drop=" + drop
			+ " nofall=" + BorerFlight.meteorNoFallActive()
			+ " front=" + format(player.blockPosition().relative(forward))
			+ " player=" + precisePosition(player));
		return true;
	}

	/** 碰撞箱略偏出当前格时会卡住坑沿侧块；先横移回格子中心再往前走。 */
	void nudgeToColumnCenter(Minecraft client, LocalPlayer player) {
		if (mode == Mode.AREA && centerOnShaftColumn(client, player, true)) return;
		Direction right = forward.getClockWise();
		if (nudgeToAreaBandCenter(client, player, right)) return;
		BlockPos feet = navigationColumn(client, player);
		double dx = feet.getX() + 0.5 - player.getX();
		double dz = feet.getZ() + 0.5 - player.getZ();
		double side = dx * right.getStepX() + dz * right.getStepZ();
		client.options.keyRight.setDown(BorerCenterPolicy.shouldPressRight(side));
		client.options.keyLeft.setDown(BorerCenterPolicy.shouldPressLeft(side));
	}

	/**
	 * 1×1 竖井必须站到格心才能掉下去。偏 0.2 格碰撞箱就会卡井沿。
	 * @return true 还在往格心挪，先别下落
	 */
	boolean centerOnShaftColumn(Minecraft client, LocalPlayer player) {
		return centerOnShaftColumn(client, player, true);
	}

	/** 把人居中到竖井柱；需要则返回 true。 */
	boolean centerOnShaftColumn(Minecraft client, LocalPlayer player, boolean hold) {
		if (player == null || client.options == null) return false;
		// Save the player's yaw BEFORE faceForward overwrites it.
		// WASD movement in Minecraft is relative to the player's yaw (horizontal
		// facing), not the look vector. Meteor controls the yaw each tick; our
		// HEAD mixin runs before Meteor, so the yaw at this point is Meteor's
		// yaw from the previous tick — the best approximation of what Minecraft
		// will use for WASD this tick. faceForward would overwrite it to east,
		// and getViewVector would then return east too, causing WASD to move
		// the player in the wrong direction when Meteor's yaw differs.
		float activeYaw = player.getYRot();
		if (mode == Mode.AREA) faceForward(player);
		int cx = areaShaftColumn != null ? areaShaftColumn.getX() : player.blockPosition().getX();
		int cz = areaShaftColumn != null ? areaShaftColumn.getZ() : player.blockPosition().getZ();
		double dx = cx + 0.5 - player.getX();
		double dz = cz + 0.5 - player.getZ();
		boolean need = BorerSteerPolicy.needMove(dx, dz);
		if (!need) {
			BorerFlight.restoreSpeed(client);
			resetSteer();
			if (hold) {
				client.options.keyUp.setDown(false);
				client.options.keyDown.setDown(false);
				client.options.keyLeft.setDown(false);
				client.options.keyRight.setDown(false);
			}
			return false;
		}
		BorerFlight.slowForPrecision(client);
		// Decompose WASD relative to the player's actual yaw (set by Meteor),
		// not the engine's forward direction. Minecraft interprets WASD keys
		// relative to the player's yaw, so the decomposition must match.
		double yawRad = Math.toRadians(activeYaw);
		double fwdX = -Math.sin(yawRad);
		double fwdZ = Math.cos(yawRad);
		double along = dx * fwdX + dz * fwdZ;
		double side = dx * (-fwdZ) + dz * fwdX;
		// Simple threshold-based keys: always press toward the target.
		// Do NOT use shouldBrake / pressPositive / pressNegative here.
		// Those use errorGrew reversal which misfires when Meteor Flight
		// pushes the player away from the target — the error grows even
		// when correct keys are pressed, causing a reversal loop.
		boolean up = along > BorerSteerPolicy.DEADZONE;
		boolean down = along < -BorerSteerPolicy.DEADZONE;
		boolean right = side > BorerSteerPolicy.DEADZONE;
		boolean left = side < -BorerSteerPolicy.DEADZONE;
		client.options.keyUp.setDown(up);
		client.options.keyDown.setDown(down);
		client.options.keyRight.setDown(right);
		client.options.keyLeft.setDown(left);
		client.options.keyJump.setDown(false);
		client.options.keyAttack.setDown(false);
		if (hold) {
			status = String.format(java.util.Locale.ROOT, "对准格心 偏 %.2f,%.2f yaw %.0f→%.0f", dx, dz, activeYaw, player.getYRot());
			overlay(client, status, 0xFFFF55);
		}
		return hold;
	}

	/** 记住走位误差供闭环。 */
	private void rememberSteer(double along, double side, double dist) {
		prevSteerAlong = along;
		prevSteerSide = side;
		prevSteerDist = dist;
	}

	/** 清空走位闭环记忆。 */
	void resetSteer() {
		prevSteerAlong = Double.NaN;
		prevSteerSide = Double.NaN;
		prevSteerDist = Double.NaN;
	}

	/** 3×2 走条带中间，旁边一列的掉落才进原版拾取。中间还是实心就先挖，不要往墙上贴。 */
	private boolean nudgeToAreaBandCenter(Minecraft client, LocalPlayer player, Direction right) {
		if (mode != Mode.AREA || areaMin == null || areaMax == null) return false;
		if (!BorerAreaPolicy.areaShaftUsesBandNudge()) {
			return false;
		}
		int width = areaStripWidth();
		if (!BorerAreaPolicy.walkCenteredStrip(width)) return false;
		Direction axis = areaStripAxis != null ? areaStripAxis : forward;
		BlockPos feet = player.blockPosition();
		int alongHere = BorerAreaPolicy.along(axis, feet.getX(), feet.getZ());
		int rowHere = BorerAreaPolicy.row(axis, feet.getX(), feet.getZ());
		int minRow = BorerAreaPolicy.minRow(axis, areaMin.getX(), areaMin.getZ(), areaMax.getX(), areaMax.getZ());
		int maxRow = BorerAreaPolicy.maxRow(axis, areaMin.getX(), areaMin.getZ(), areaMax.getX(), areaMax.getZ());
		double cx = BorerAreaPolicy.bandCenterX(axis, alongHere, rowHere, minRow, maxRow, width);
		double cz = BorerAreaPolicy.bandCenterZ(axis, alongHere, rowHere, minRow, maxRow, width);
		if (!bandCenterWalkable(client, player, cx, cz)) {
			client.options.keyRight.setDown(false);
			client.options.keyLeft.setDown(false);
			return true;
		}
		double side = BorerCenterPolicy.sideOffsetTo(
			player.getX(), player.getZ(), cx, cz, right.getStepX(), right.getStepZ());
		client.options.keyRight.setDown(BorerCenterPolicy.shouldPressRightToward(side));
		client.options.keyLeft.setDown(BorerCenterPolicy.shouldPressLeftToward(side));
		return true;
	}

	/** 条带中心是否可走。 */
	private boolean bandCenterWalkable(Minecraft client, LocalPlayer player, double cx, double cz) {
		BlockPos dest = BlockPos.containing(cx, player.getY() + 0.01, cz);
		if (hasCollision(client, dest) || hasCollision(client, dest.above())) return false;
		if (hasCollision(client, dest.below())) return true;
		return BorerHazards.canWalkOrFallInto(client, dest);
	}

	/** 写一条诊断日志。 */
	void logDiagnostic(Minecraft client, LocalPlayer player, String trigger) {
		BlockPos feet = player.blockPosition();
		BlockPos front = feet.relative(forward);
		Vec3 velocity = player.getDeltaMovement();
		String action = goingHome ? (returningToPortal ? "FLY_HOME" : "WALK_HOME")
			: loot.active() ? "COLLECT_LOOT"
			: currentTarget != null ? "MINE"
			: verticalMove != VerticalMove.NONE ? "VERTICAL_" + verticalMove
			: frontOccluded ? "WAIT_OCCLUDED"
			: attemptedForward ? "MOVE"
			: "WAIT";
		String summary = String.format(Locale.ROOT,
			"trigger=%s action=%s pos=%s feet=%s standCol=%s velocity=%.3f,%.3f,%.3f goal=%s target=%s targetBlock=%s "
				+ "targetOrigin=%s targetHeading=%s suppressed=%d aimMiss=%s/%d stage=%d mineStallTicks=%d retries=%d forward=%s vertical=%s moveStallTicks=%d occludedTicks=%d "
				+ "onGround=%s flying=%s meteorFlight=%s meteorStep=%s meteorNoFall=%s maxUpStep=%.2f bridgeAdvance=%s/%d "
				+ "jumpOrigin=%s jumpAttempts=%d jumpPress=%d jumpCooldown=%d forcedTallLower=%s "
				+ "oreScanCenter=%s oreScanLayer=%d oreScanChecked=%d lootOrigin=%s lootOre=%s lootTicks=%d lootSeen=%s "
					+ "keys=attack:%s,up:%s,down:%s,left:%s,right:%s,jump:%s,shift:%s yaw=%.1f areaState=%s crosshair=%s "
				+ "front=%s frontHead=%s ceiling=%s floor=%s routeIssue=%s status=%s",
			trigger, action, precisePosition(player), format(feet), format(standingColumn(client, player)),
			velocity.x, velocity.y, velocity.z,
			goalLabel(), currentTarget == null ? "-" : format(currentTarget),
			currentTarget == null ? "-" : blockLabel(client, currentTarget),
			corridorOrigin == null ? "-" : format(corridorOrigin),
			corridorHeading == null ? "-" : corridorHeading, suppressedMiningTargets.size(),
			aimMissTarget == null ? "-" : format(aimMissTarget), aimMissTicks,
			client.gameMode.getDestroyStage(), miningTargetTicks, miningRetryCount, forward, verticalMove,
			noMovementTicks, occludedTicks, player.onGround(), isFlying(player),
			BorerFlight.meteorFlightActive(), BorerFlight.meteorStepActive(), BorerFlight.meteorNoFallActive(),
			player.maxUpStep(), descentBridgeTarget == null ? "-" : format(descentBridgeTarget), descentBridgeAdvanceTicks,
			jumpOrigin == null ? "-" : format(jumpOrigin), jumpAttempts, jumpPressTicks, jumpRetryCooldownTicks,
			forcedTallObstacleLower == null ? "-" : format(forcedTallObstacleLower),
			oreScanCenter == null ? "-" : format(oreScanCenter), oreScanLayerCursor, oreScanCheckedBlocks,
			loot.origin() == null ? "-" : format(loot.origin()), loot.wanted() == null ? "-" : loot.wanted(), loot.ticks(), loot.seen(),
			client.options.keyAttack.isDown(), client.options.keyUp.isDown(),
			client.options.keyDown.isDown(), client.options.keyLeft.isDown(), client.options.keyRight.isDown(),
			client.options.keyJump.isDown(),
			client.options.keyShift.isDown(), player.getYRot(), mode == Mode.AREA ? areaRunner.diagnosticState() : "-", crosshairLabel(client), blockAt(client, front),
			blockAt(client, front.above()), blockAt(client, feet.above(2)), blockAt(client, front.below()),
			routeIssue.isBlank() ? "-" : routeIssue, status.isBlank() ? "-" : status);
		fileLog(client, summary);
	}

	/** 当前目标标签。 */
	private String goalLabel() {
		if (goingHome) {
			BlockPos dest = trail.last();
			if (dest == null && returningToPortal) dest = trail.portal();
			return (returningToPortal ? "portal@" : "home@") + (dest == null ? "-" : format(dest));
		}
		if (loot.active()) return loot.goalLabel();
		BlockPos goal = sideOreTargetPos != null ? sideOreTargetPos : oreTargetPos;
		return goal == null ? "-" : format(goal);
	}

	/** 准星所见标签。 */
	private String crosshairLabel(Minecraft client) {
		if (client.hitResult instanceof BlockHitResult hit) {
			return format(hit.getBlockPos()) + "/" + hit.getDirection();
		}
		return client.hitResult == null ? "-" : client.hitResult.getType().name();
	}

	/** 读取该格方块状态。 */
	String blockAt(Minecraft client, BlockPos pos) {
		return format(pos) + "=" + blockLabel(client, pos);
	}

	/** 方块短标签。 */
	private String blockLabel(Minecraft client, BlockPos pos) {
		return BorerText.blockId(client.level.getBlockState(pos));
	}

	/** 实体精确坐标。 */
	private String precisePosition(Entity entity) {
		return BorerText.precise(entity);
	}

	@Override
	/** 每帧画世界标记。 */
	public void emitFrameGizmos(Minecraft client) {
		if (client == null || client.player == null || client.level == null) return;
		preview.emitAreaPreviewGizmosIfNeeded(client);
		emitStatusHud(client);
		if (!showingHomeRoute && !goingHome) return;
		emitHomeRouteGizmos(client);
		if (goingHome && trail.portal() != null) {
			BorerGizmos.holdOnTop(Gizmos.cuboid(trail.portal(), GizmoStyle.strokeAndFill(0xFF66FFFF, 4.0F, 0x4466FFFF)));
		}
	}

	/** 需要时展示回家路线。 */
	private void presentHomeRouteIfNeeded(Minecraft client) {
		if (!showingHomeRoute || active || client.player == null) return;
		if (!inNether(client)) trail.detachPortalAnchor();
		if (trail.size() < 2) {
			showingHomeRoute = false;
			return;
		}
		if (trail.arrivedHome(client, client.player)) {
			showingHomeRoute = false;
			status = "已到挖矿起点";
			message(client, "已到挖矿起点，回家路线已关");
		}
	}

	/** 回家路线详情。 */
	private String homeRouteDetail(Minecraft client) {
		if (client.player == null) return "";
		BlockPos next = trail.nextTowardHome(client, client.player);
		int remain = trail.remainingTowardHome(client, client.player);
		BlockPos feet = client.player.blockPosition();
		String dest;
		if (next == null) dest = "起点";
		else if (!BorerTrailPolicy.drawSegmentNearPlayer(
			Math.abs(next.getX() - feet.getX()) + Math.abs(next.getZ() - feet.getZ()),
			Math.abs(next.getY() - feet.getY()))) {
			BlockPos home = trail.first();
			dest = home == null
				? "从你这儿走，金色箭头只画当前这层巷道"
				: "家在" + compass(feet, home) + "，箭头只画当前这层巷道";
		} else if (!BorerTrailPolicy.isCorridorSegment(feet.distManhattan(next))) {
			dest = "下一段还没记下，边走边记";
		} else dest = compass(feet, next);
		return dest + "  剩" + remain + "路点";
	}

	/** 画回家箭头。 */
	private void emitHomeRouteGizmos(Minecraft client) {
		if (client.player == null) return;
		BlockPos next = trail.emitHomeRoute(client, client.player);
		if (next == null) return;
		BlockPos feet = client.player.blockPosition();
		boolean near = BorerTrailPolicy.drawSegmentNearPlayer(
			Math.abs(next.getX() - feet.getX()) + Math.abs(next.getZ() - feet.getZ()),
			Math.abs(next.getY() - feet.getY()));
		boolean inCorridor = near && BorerTrailPolicy.isCorridorSegment(feet.distManhattan(next));
		Vec3 from = Vec3.atCenterOf(feet).add(0.0, 0.4, 0.0);
		Vec3 to = Vec3.atCenterOf(next);
		if (inCorridor) {
			BorerGizmos.holdOnTop(Gizmos.arrow(from, to, 0xFFFFCC33, 3.6F));
			BorerGizmos.holdOnTop(Gizmos.cuboid(next, GizmoStyle.strokeAndFill(0xFFFFAA00, 3.2F, 0x55FFAA00)));
		}
	}

	/** 松开挖掘键。 */
	void releaseMine(Minecraft client) {
		oreTunnel.releaseHold();
		if (client.options == null) return;
		retreating = false;
		client.options.keyAttack.setDown(false);
		client.options.keyUp.setDown(false);
		client.options.keyLeft.setDown(false);
		client.options.keyRight.setDown(false);
		client.options.keyDown.setDown(false);
		client.options.keyJump.setDown(false);
		if (client.gameMode != null) client.gameMode.stopDestroyBlock();
	}

	/** 松开全部输入。 */
	private void releaseAll(Minecraft client) {
		releaseMine(client);
		if (client.options == null) return;
		client.options.keyShift.setDown(false);
		client.options.keyUse.setDown(false);
		holdingShield = false;
	}

	/** 恢复玩家手动攻击状态。 */
	private void restoreManualAttack(Minecraft client) {
		if (client.options == null) return;
		if (client.player != null) {
			client.hitResult = client.player.pick(client.player.blockInteractionRange(), 1.0F, false);
			client.crosshairPickEntity = null;
		}
		KeyMapping.setAll();
	}

	/** 坐标/对象短文本。 */
	private static String format(BlockPos pos) {
		return BorerText.block(pos);
	}

	/** 向玩家发聊天消息。 */
	static void message(Minecraft client, String text) {
		if (client.player != null) client.player.sendSystemMessage(Component.literal("[盾构机] " + text));
	}

	/** 追加一行 borer 文件日志。 */
	void fileLog(Minecraft client, String line) {
		LOGGER.info("[twob2tkit/Borer {}] {}", RUNTIME_VERSION, line);
		BorerFileLog.append(client, RUNTIME_VERSION + " " + line);
	}
}
