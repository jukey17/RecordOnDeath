package io.github.jukey17.replayrecorder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * The last moments of a recording, in parts. Every part begins with a snapshot, the whole state of the world at that
 * moment, so the oldest part can be thrown away. Used by one thread only.
 */
final class Timeline {
	/** What Flashback does with an entry. */
	enum Action {
		NEXT_TICK, CONFIGURATION_PACKET, GAME_PACKET, CREATE_LOCAL_PLAYER, MOVE_ENTITIES
	}

	record Entry(Action action, Blob payload) {
		Entry(Action action, byte[] payload) {
			this(action, new Blob(payload));
		}
	}

	/** What is written to the file. */
	record Replay(List<Entry> snapshot, List<Entry> entries, int ticks) {}

	private static final Entry TICK = new Entry(Action.NEXT_TICK, new byte[0]);

	private static final class Part {
		private final List<Entry> snapshot;
		private final List<Entry> entries = new ArrayList<>();
		private int ticks;

		private Part(List<Entry> snapshot) {
			this.snapshot = snapshot;
		}
	}

	private final int keepTicks;
	private final Deque<Part> parts = new ArrayDeque<>();

	Timeline(int keepTicks) {
		this.keepTicks = keepTicks;
	}

	/** Starts a new part and drops the ones that are no longer needed. */
	void begin(List<Entry> snapshot) {
		parts.add(new Part(List.copyOf(snapshot)));
		int ticks = parts.stream().mapToInt(part -> part.ticks).sum();
		while (parts.size() > 1 && ticks - parts.getFirst().ticks >= keepTicks) {
			ticks -= parts.removeFirst().ticks;
		}
	}

	/** Ignored before the first snapshot, which contains it. */
	void add(Entry entry) {
		if (!parts.isEmpty()) {
			parts.getLast().entries.add(entry);
		}
	}

	void tick() {
		if (!parts.isEmpty()) {
			add(TICK);
			parts.getLast().ticks++;
		}
	}

	/** Everything so far, or null when there is nothing yet. Later changes to the recording do not affect it. */
	Replay copy() {
		if (parts.isEmpty()) {
			return null;
		}
		List<Entry> entries = new ArrayList<>();
		parts.forEach(part -> entries.addAll(part.entries));
		int ticks = parts.stream().mapToInt(part -> part.ticks).sum();
		if (entries.isEmpty() || entries.getLast() != TICK) {
			// Flashback stops at the last tick.
			entries.add(TICK);
			ticks++;
		}
		// The parts follow each other without a gap, so only the first snapshot is needed.
		return new Replay(parts.getFirst().snapshot, entries, ticks);
	}
}
