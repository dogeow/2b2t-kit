package dev.twob2tkit.runtime.engine;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 锁住：矿在身旁一格、通道已通时要挖矿，不要「没有可挖视线」原地等。
 * 来源：2026-08-18 绿宝石在 382733 111，人在 382732 112，前方 1×2 已是空气。
 */
final class BorerOrePolicyTest {
	@Test void changingMiningStanceKeepsTheSelectedSideOre() {
		var westFeet = new BlockPos(760993, 13, 797857);
		var eastFeet = westFeet.east();
		var westOre = new BlockPos(760993, 12, 797856);
		var eastOre = westOre.east();
		var ores = java.util.Set.of(westOre, eastOre);

		var selected = BorerOreScan.selectSideTarget(westFeet, null, ores::contains);
		assertEquals(westOre, selected);
		assertEquals(eastOre, BorerOreScan.selectSideTarget(eastFeet, null, ores::contains));
		assertEquals(westOre, BorerOreScan.selectSideTarget(eastFeet, selected, ores::contains));
		assertEquals(eastOre, BorerOreScan.selectSideTarget(eastFeet, selected, eastOre::equals));
	}

	@Test void movingOutOfRangeReleasesTheSelectedSideOre() {
		var feet = new BlockPos(0, 13, 0);
		var old = feet.offset(BorerOreScan.SIDE_RADIUS + 1, -1, 0);
		var nearby = feet.offset(0, -1, 1);
		var ores = java.util.Set.of(old, nearby);
		assertEquals(nearby, BorerOreScan.selectSideTarget(feet, old, ores::contains));
	}

	@Test void threeBedrockRejectionsAtTheSameSiteTriggerEscape() {
		var skips = new BorerOrePolicy.BlockedRouteSkips();
		var pocket = new Vec3(760968.532, -61, 797914.428);
		assertFalse(skips.record(pocket, 100));
		assertFalse(skips.record(pocket, 101));
		assertTrue(skips.record(pocket, 102));
	}

	@Test void leavingTheSiteOrWaitingOutTheWindowStartsANewSequence() {
		var skips = new BorerOrePolicy.BlockedRouteSkips();
		assertFalse(skips.record(Vec3.ZERO, 0));
		assertFalse(skips.record(Vec3.ZERO, 1));
		skips.observePosition(new Vec3(0, 1, 0));
		assertFalse(skips.record(Vec3.ZERO, 2));
		assertFalse(skips.record(Vec3.ZERO, 3));
		assertFalse(skips.record(new Vec3(1.5, 0, 0), 4));
		assertFalse(skips.record(new Vec3(1.5, 0, 0), 5));
		assertFalse(skips.record(new Vec3(1.5, 0, 0), 604));
	}

	@Test
	void adjacentOreOneBlockDownIsMinedNotWaited() {
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfWait(1, -1));
		assertTrue(BorerOrePolicy.waitWouldSkipAdjacentOre(1, -1, true));
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfHold(1, -1, true));
	}

	@Test
	void openCorridorDoesNotIdleWhenFloorOreIsBesideTheFeet() {
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfHold(1, -1, true));
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfHold(0, -1, true));
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfHold(1, -1, false));
		assertFalse(BorerOrePolicy.mineAdjacentInsteadOfHold(2, -1, true));
	}

	@Test
	void blockedCorridorStillMinesTheOreUnderfoot() {
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfHold(1, -1, false));
		assertTrue(BorerOrePolicy.mineAdjacentOre(1, -1, false, true));
		assertTrue(BorerOrePolicy.mineAdjacentOre(0, -1, true, true));
		assertFalse(BorerOrePolicy.mineAdjacentOre(0, -1, true, false));
		assertFalse(BorerOrePolicy.mineAdjacentOre(1, -1, false, false));
	}

	@Test
	void sameLevelOreDoesNotNeedASafeLanding() {
		assertTrue(BorerOrePolicy.mineAdjacentOre(1, 0, false, false));
		assertTrue(BorerOrePolicy.mineAdjacentOre(1, 2, false, false));
	}

	@Test
	void adjacentSameLevelOreIsMined() {
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfWait(1, 0));
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfWait(1, 1));
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfWait(0, 0));
	}

	@Test
	void farOreStillNeedsATunnel() {
		assertFalse(BorerOrePolicy.mineAdjacentInsteadOfWait(2, -1));
		assertFalse(BorerOrePolicy.waitWouldSkipAdjacentOre(2, 0, true));
	}

	@Test
	void twoBlocksBelowNeedsVerticalRouteNotThisShortcut() {
		assertFalse(BorerOrePolicy.mineAdjacentInsteadOfWait(1, -2));
	}

	@Test
	void ceilingOreAboveHeadIsMinedNotTunneled() {
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfWait(0, 2));
		assertTrue(BorerOrePolicy.mineAdjacentInsteadOfWait(1, 2));
		assertTrue(BorerOrePolicy.waitWouldSkipAdjacentOre(0, 2, true));
	}

	@Test
	void underfootAndAdjacentBeatDistantSameLevel() {
		double underfoot = BorerOrePolicy.approachScore(0, 0, -1);
		double adjacent = BorerOrePolicy.approachScore(1, 0, 0);
		double adjacentFloor = BorerOrePolicy.approachScore(1, 0, -1);
		double fourAway = BorerOrePolicy.approachScore(4, 0, 0);
		double eightAway = BorerOrePolicy.approachScore(8, 0, 0);
		assertTrue(underfoot < fourAway);
		assertTrue(adjacent < fourAway);
		assertTrue(adjacentFloor < fourAway);
		assertTrue(underfoot < eightAway);
		assertTrue(BorerOrePolicy.preferNewOre(underfoot, eightAway));
		assertFalse(BorerOrePolicy.preferNewOre(eightAway, underfoot));
	}

	@Test
	void nearbyBeatsFarOnTheSameLayer() {
		assertTrue(BorerOrePolicy.approachScore(2, 0, 0) < BorerOrePolicy.approachScore(10, 0, 0));
		assertTrue(BorerOrePolicy.approachScore(1, 1, 0) < BorerOrePolicy.approachScore(6, 0, 0));
	}
}
