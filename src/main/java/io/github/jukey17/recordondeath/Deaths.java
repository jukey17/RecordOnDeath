package io.github.jukey17.recordondeath;

import io.github.jukey17.recordondeath.api.RecordOnDeath;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.bukkit.entity.Player;

/** Has the replay of every death saved: a second after the death, or earlier when the player leaves or the server stops. */
final class Deaths implements RecordOnDeath {
	/** So that the replay shows the death. */
	static final int DELAY_TICKS = 20;

	private final Consumer<Player> save;
	private final Map<UUID, Pending> pending = new HashMap<>();

	private static final class Pending {
		private final Player player;
		private final CompletableFuture<Void> settled = new CompletableFuture<>();
		private int ticks = DELAY_TICKS;

		private Pending(Player player) {
			this.player = player;
		}
	}

	/** @param save called once for every replay; when it returns, nothing that happens in the game may harm the replay */
	Deaths(Consumer<Player> save) {
		this.save = save;
	}

	/** Another death before the first one is settled starts the wait over; one replay shows both. */
	void died(Player player) {
		pending.computeIfAbsent(player.getUniqueId(), id -> new Pending(player)).ticks = DELAY_TICKS;
	}

	/** Called every tick. */
	void tick() {
		// A copy: whoever waits for a death may cause another one.
		for (Pending death : List.copyOf(pending.values())) {
			if (--death.ticks <= 0) {
				settle(death);
			}
		}
	}

	/** The last chance. */
	void leaving(Player player) {
		Pending death = pending.get(player.getUniqueId());
		if (death != null) {
			settle(death);
		}
	}

	/** The last chance for everyone. */
	void stopping() {
		List.copyOf(pending.values()).forEach(this::settle);
	}

	private void settle(Pending death) {
		save.accept(death.player);
		// Removed first: whoever waits may ask again.
		pending.remove(death.player.getUniqueId());
		death.settled.complete(null);
	}

	@Override
	public boolean isPending(UUID player) {
		return pending.containsKey(player);
	}

	@Override
	public boolean isPending() {
		return !pending.isEmpty();
	}

	@Override
	public CompletableFuture<Void> whenSettled(UUID player) {
		Pending death = pending.get(player);
		// A copy, so that a caller who completes or cancels it does not affect the others.
		return death == null ? CompletableFuture.completedFuture(null) : death.settled.copy();
	}

	@Override
	public CompletableFuture<Void> whenAllSettled() {
		return CompletableFuture.allOf(pending.values().stream().map(d -> d.settled).toArray(CompletableFuture<?>[]::new));
	}
}
