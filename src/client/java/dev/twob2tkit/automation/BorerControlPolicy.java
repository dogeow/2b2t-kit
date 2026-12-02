package dev.twob2tkit.automation;

/** One-shot, world-scoped handoff from a guarded material session to the ore miner. */
final class BorerControlPolicy {
	private BorerControlPolicy() {}

	static boolean selectedTarget(String requestedMode, String requestedOre, String configuredMode, String configuredOre) {
		return "ORE".equals(requestedMode) && "ORE".equals(configuredMode)
			&& ("GRAVEL".equals(requestedOre) || "REDSTONE".equals(requestedOre))
			&& requestedOre.equals(configuredOre);
	}

	static String startRejection(boolean materialOwned, boolean selectedTarget, boolean healthy,
			boolean grounded, boolean quiet, boolean free, boolean guarded) {
		if (!materialOwned) return "Material session required for ore-miner handoff";
		if (!selectedTarget) return "Only the configured gravel or redstone ore target can start through this bridge";
		if (!healthy) return "Health and food must be safe before starting ore mining";
		if (!grounded) return "Ore miner must start from a verified ground stand";
		if (!quiet) return "Hostile or defense active near the mining stand";
		if (!free) return "Another mining or construction task is active";
		if (!guarded) return "PvE guard must be armed for the handoff";
		return null;
	}

	static boolean ownsStop(String activeSession, String suppliedSession, boolean active) {
		return active && activeSession != null && !activeSession.isBlank()
			&& activeSession.equals(suppliedSession);
	}
}
