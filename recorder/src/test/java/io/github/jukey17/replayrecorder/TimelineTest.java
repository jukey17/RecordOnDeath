package io.github.jukey17.replayrecorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import io.github.jukey17.replayrecorder.Timeline.Replay;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimelineTest {
	private final Timeline timeline = new Timeline(4);
	private long millis;

	private void begin(List<Entry> snapshot) {
		timeline.begin(snapshot, Instant.ofEpochMilli(millis));
	}

	/** The server is a bit slow. */
	private void tick() {
		millis += 60;
		timeline.tick(Instant.ofEpochMilli(millis));
	}

	private static Entry packet(String text) {
		return new Entry(Action.GAME_PACKET, text.getBytes(StandardCharsets.UTF_8));
	}

	/** A moment after the last tick. */
	private Replay copy() {
		return timeline.copy(Instant.ofEpochMilli(millis + 10));
	}

	/** The packets by their text and the ticks as "|", with the snapshot in front. */
	private String text() {
		return text(copy());
	}

	private static String text(Replay replay) {
		StringBuilder result = new StringBuilder();
		replay.snapshot().forEach(entry -> result.append(new String(entry.payload().bytes(), StandardCharsets.UTF_8)));
		result.append(':');
		replay.entries().forEach(entry -> result.append(entry.action() == Action.NEXT_TICK ? "|" : new String(entry.payload().bytes(), StandardCharsets.UTF_8)));
		assertEquals(result.chars().filter(c -> c == '|').count(), replay.ticks());
		return result.toString();
	}

	@Test
	void ignoresWhatComesBeforeTheFirstSnapshot() {
		timeline.add(packet("a"));
		tick();
		assertNull(copy());
		begin(List.of(packet("S")));
		timeline.add(packet("b"));
		tick();
		assertEquals("S:b|", text());
	}

	@Test
	void partsAreJoined() {
		begin(List.of(packet("S")));
		timeline.add(packet("a"));
		tick();
		timeline.add(packet("b"));
		begin(List.of(packet("T")));
		timeline.add(packet("c"));
		tick();
		assertEquals("S:a|bc|", text());
	}

	@Test
	void endsWithATick() {
		begin(List.of(packet("S")));
		assertEquals("S:|", text());
		tick();
		timeline.add(packet("a"));
		assertEquals("S:|a|", text());
		assertEquals(Instant.ofEpochMilli(70), copy().end());
		tick();
		assertEquals("S:|a|", text());
	}

	@Test
	void keepsAtLeastTheWantedLength() {
		for (int part = 0; part < 5; part++) {
			begin(List.of(packet(String.valueOf(part))));
			tick();
			tick();
			tick();
		}
		assertEquals("2:|||||||||", text());
		assertEquals(Instant.ofEpochMilli(6 * 60), copy().start());
		assertEquals(Instant.ofEpochMilli(15 * 60), copy().end());
	}

	@Test
	void aCopyDoesNotChange() {
		begin(List.of(packet("S")));
		tick();
		Replay copy = copy();
		timeline.add(packet("a"));
		tick();
		assertEquals("S:|", text(copy));
	}
}
