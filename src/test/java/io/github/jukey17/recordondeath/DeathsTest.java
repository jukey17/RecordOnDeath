package io.github.jukey17.recordondeath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class DeathsTest {
	private final List<String> saves = new ArrayList<>();
	private final Deaths deaths = new Deaths(player -> saves.add(player.getName()));
	private final Player a = player("a");
	private final Player b = player("b");

	private static Player player(String name) {
		UUID id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
		return (Player) Proxy.newProxyInstance(DeathsTest.class.getClassLoader(), new Class<?>[] {Player.class}, (proxy, method, args) -> switch (method.getName()) {
			case "getUniqueId" -> id;
			case "getName" -> name;
			default -> throw new UnsupportedOperationException(method.getName());
		});
	}

	private void ticks(int count) {
		for (int i = 0; i < count; i++) {
			deaths.tick();
		}
	}

	@Test
	void savesOnceASecondAfterTheDeath() {
		deaths.died(a);
		CompletableFuture<Void> settled = deaths.whenSettled(a.getUniqueId());
		ticks(19);
		assertEquals(List.of(), saves);
		assertTrue(deaths.isPending(a.getUniqueId()));
		assertFalse(settled.isDone());
		ticks(1);
		assertEquals(List.of("a"), saves);
		assertFalse(deaths.isPending());
		assertTrue(settled.isDone());
		ticks(100);
		deaths.leaving(a);
		assertEquals(List.of("a"), saves);
	}

	@Test
	void savesEarlyWhenThePlayerLeavesOrTheServerStops() {
		deaths.died(a);
		deaths.leaving(a);
		assertEquals(List.of("a"), saves);
		deaths.died(a);
		deaths.died(b);
		deaths.stopping();
		assertEquals(3, saves.size());
		assertFalse(deaths.isPending());
	}

	@Test
	void anotherDeathStartsTheWaitOver() {
		deaths.died(a);
		CompletableFuture<Void> settled = deaths.whenSettled(a.getUniqueId());
		ticks(15);
		deaths.died(a);
		ticks(19);
		assertFalse(settled.isDone());
		ticks(1);
		assertEquals(List.of("a"), saves);
		assertTrue(settled.isDone());
	}

	@Test
	void waitsForEveryoneAndKeepsCallersApart() {
		assertTrue(deaths.whenAllSettled().isDone());
		assertTrue(deaths.whenSettled(a.getUniqueId()).isDone());
		deaths.died(a);
		ticks(10);
		deaths.died(b);
		deaths.whenSettled(b.getUniqueId()).cancel(false);
		CompletableFuture<Void> all = deaths.whenAllSettled();
		CompletableFuture<Void> second = deaths.whenSettled(b.getUniqueId());
		ticks(10);
		assertFalse(all.isDone());
		assertFalse(second.isDone());
		ticks(10);
		assertTrue(all.isDone());
		assertTrue(second.isDone());
	}

	@Test
	void aWaitingPluginMayCauseAnotherDeath() {
		deaths.died(a);
		deaths.whenSettled(a.getUniqueId()).thenRun(() -> deaths.died(b));
		ticks(20);
		assertTrue(deaths.isPending(b.getUniqueId()));
		ticks(20);
		assertEquals(List.of("a", "b"), saves);
	}
}
