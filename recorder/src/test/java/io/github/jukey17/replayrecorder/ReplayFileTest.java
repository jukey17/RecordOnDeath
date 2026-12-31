package io.github.jukey17.replayrecorder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import io.github.jukey17.replayrecorder.Timeline.Replay;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReplayFileTest {
	private static final ReplayFile.Game GAME = new ReplayFile.Game("1.2.3", 45, 67);

	@TempDir
	private Path directory;

	@Test
	void writesWhatFlashbackReads() throws IOException {
		byte[] large = new byte[300];
		large[299] = 7;
		Blob compressed = new Blob(large);
		compressed.compress();
		Entry tick = new Entry(Action.NEXT_TICK, new byte[0]);
		Replay replay = new Replay(List.of(new Entry(Action.CONFIGURATION_PACKET, new byte[] {1, 2}), new Entry(Action.GAME_PACKET, compressed)),
				List.of(tick, new Entry(Action.MOVE_ENTITIES, new byte[] {9}), tick), 2, Instant.EPOCH, Instant.EPOCH);
		Path file = directory.resolve("Steve/replay.zip");
		ReplayFile.write(file, "Steve", GAME, replay, Map.of());

		try (ZipFile zip = new ZipFile(file.toFile())) {
			assertEquals(2, zip.size());
			JsonObject metadata = JsonParser.parseString(new String(read(zip, "metadata.json"), StandardCharsets.UTF_8)).getAsJsonObject();
			assertEquals("Steve", metadata.get("name").getAsString());
			assertEquals("1.2.3", metadata.get("version_string").getAsString());
			assertEquals(45, metadata.get("data_version").getAsInt());
			assertEquals(67, metadata.get("protocol_version").getAsInt());
			assertEquals(2, metadata.get("total_ticks").getAsInt());
			JsonObject chunks = metadata.getAsJsonObject("chunks");
			assertEquals(List.of("c0.flashback"), List.copyOf(chunks.keySet()));
			assertEquals(2, chunks.getAsJsonObject("c0.flashback").get("duration").getAsInt());

			ByteBuffer part = ByteBuffer.wrap(read(zip, "c0.flashback"));
			readNames(part);
			assertEquals(5 + 2 + 5 + 300, part.getInt());
			assertArrayEquals(new byte[] {1, 2}, readEntry(part, Action.CONFIGURATION_PACKET));
			assertArrayEquals(large, readEntry(part, Action.GAME_PACKET));
			assertArrayEquals(new byte[0], readEntry(part, Action.NEXT_TICK));
			assertArrayEquals(new byte[] {9}, readEntry(part, Action.MOVE_ENTITIES));
			assertArrayEquals(new byte[0], readEntry(part, Action.NEXT_TICK));
			assertEquals(0, part.remaining());
		}
	}

	@Test
	void hasTheAttachments() throws IOException {
		Path file = directory.resolve("replay.zip");
		ReplayFile.write(file, "Steve", GAME, new Replay(List.of(), List.of(), 0, Instant.EPOCH, Instant.EPOCH), Map.of("a.txt", new byte[] {1}, "b.txt", new byte[] {2, 3}));
		try (ZipFile zip = new ZipFile(file.toFile())) {
			assertEquals(4, zip.size());
			assertArrayEquals(new byte[] {1}, read(zip, "a.txt"));
			assertArrayEquals(new byte[] {2, 3}, read(zip, "b.txt"));
		}
	}

	@Test
	void leavesNothingBehindWhenItFails() throws IOException {
		Path file = directory.resolve("replay.zip");
		Replay broken = new Replay(List.of(), List.of(new Entry(Action.GAME_PACKET, (Blob) null)), 1, Instant.EPOCH, Instant.EPOCH);
		assertThrows(NullPointerException.class, () -> ReplayFile.write(file, "Steve", GAME, broken, Map.of()));
		try (Stream<Path> files = Files.list(directory)) {
			assertEquals(0, files.count());
		}
	}

	private static byte[] read(ZipFile zip, String name) throws IOException {
		return zip.getInputStream(zip.getEntry(name)).readAllBytes();
	}

	private static void readNames(ByteBuffer part) {
		assertEquals(ReplayFile.MAGIC, part.getInt());
		assertEquals(Action.values().length, part.get());
		for (String name : List.of("next_tick", "configuration_packet", "game_packet", "create_local_player", "move_entities")) {
			byte[] bytes = new byte[part.get()];
			part.get(bytes);
			assertEquals("flashback:action/" + name, new String(bytes, StandardCharsets.UTF_8));
		}
	}

	private static byte[] readEntry(ByteBuffer part, Action action) {
		assertEquals(action.ordinal(), part.get());
		byte[] payload = new byte[part.getInt()];
		part.get(payload);
		return payload;
	}
}
