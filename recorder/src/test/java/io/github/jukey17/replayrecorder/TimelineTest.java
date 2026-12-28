package io.github.jukey17.replayrecorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import io.github.jukey17.replayrecorder.Timeline.Replay;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimelineTest {
	private final Timeline timeline = new Timeline(4);

	private static Entry packet(String text) {
		return new Entry(Action.GAME_PACKET, text.getBytes(StandardCharsets.UTF_8));
	}

	/** The packets by their text and the ticks as "|", with the snapshot in front. */
	private String text() {
		return text(timeline.copy());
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
		timeline.tick();
		assertNull(timeline.copy());
		timeline.begin(List.of(packet("S")));
		timeline.add(packet("b"));
		timeline.tick();
		assertEquals("S:b|", text());
	}

	@Test
	void partsAreJoined() {
		timeline.begin(List.of(packet("S")));
		timeline.add(packet("a"));
		timeline.tick();
		timeline.add(packet("b"));
		timeline.begin(List.of(packet("T")));
		timeline.add(packet("c"));
		timeline.tick();
		assertEquals("S:a|bc|", text());
	}

	@Test
	void endsWithATick() {
		timeline.begin(List.of(packet("S")));
		assertEquals("S:|", text());
		timeline.tick();
		timeline.add(packet("a"));
		assertEquals("S:|a|", text());
		timeline.tick();
		assertEquals("S:|a|", text());
	}

	@Test
	void keepsAtLeastTheWantedLength() {
		for (int part = 0; part < 5; part++) {
			timeline.begin(List.of(packet(String.valueOf(part))));
			timeline.tick();
			timeline.tick();
			timeline.tick();
		}
		assertEquals("2:|||||||||", text());
	}

	@Test
	void aCopyDoesNotChange() {
		timeline.begin(List.of(packet("S")));
		timeline.tick();
		Replay copy = timeline.copy();
		timeline.add(packet("a"));
		timeline.tick();
		assertEquals("S:|", text(copy));
	}
}
