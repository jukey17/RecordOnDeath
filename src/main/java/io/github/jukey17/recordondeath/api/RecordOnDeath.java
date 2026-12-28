package io.github.jukey17.recordondeath.api;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Lets other plugins wait for the replays of deaths, for example before they move a dead player or stop the
 * server. Get it from the ServicesManager when your plugin is enabled, after this one. Use it on the main thread only.
 *
 * <p>A death is settled about a second after it, when what the replay shows is complete. The file may still be
 * written then, but nothing that happens in the game can harm the replay any more. The futures complete on the main
 * thread and never fail, not even when the file cannot be written.
 */
public interface RecordOnDeath {
	/** Whether a death of the player is not settled yet. A death counts from the end of its PlayerDeathEvent. */
	boolean isPending(UUID player);

	/** Whether a death of any player is not settled yet. */
	boolean isPending();

	/** Completes when no death of the player is pending: at once when there is none. */
	CompletableFuture<Void> whenSettled(UUID player);

	/** Completes when all deaths that are pending now are settled: at once when there are none. */
	CompletableFuture<Void> whenAllSettled();
}
