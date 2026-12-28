package io.github.jukey17.recordondeath;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReplaysTest {
	private static final LocalDateTime TIME = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 6_000_000);

	@TempDir
	private Path root;

	@Test
	void namesFilesAfterThePlayerAndTheTime() {
		Replays replays = new Replays(root, 0);
		assertEquals(root.resolve("Steve/2026-01-02_03-04-05-006.zip"), replays.file("Steve", TIME));
		assertEquals(root.resolve(".Bedrock_1"), replays.file(".Bedrock 1", TIME).getParent());
		assertEquals(root.resolve("_.."), replays.file("..", TIME).getParent());
		assertEquals(root.resolve(".._x"), replays.file("../x", TIME).getParent());
	}

	@Test
	void deletesOnlyTheOldestReplaysOfThePlayer() throws IOException {
		create("Alex/2020-01-01_00-00-00-000.zip");
		create("Steve/notes.txt");
		Path newest = null;
		for (int second = 0; second < 4; second++) {
			newest = new Replays(root, 2).file("Steve", TIME.withSecond(second));
			create(root.relativize(newest).toString());
		}
		new Replays(root, 0).prune(newest);
		assertEquals(6, files().size());
		new Replays(root, 2).prune(newest);
		assertEquals(List.of("Alex/2020-01-01_00-00-00-000.zip", "Steve/2026-01-02_03-04-02-006.zip", "Steve/2026-01-02_03-04-03-006.zip", "Steve/notes.txt"), files());
	}

	private void create(String name) throws IOException {
		Files.createDirectories(root.resolve(name).getParent());
		Files.createFile(root.resolve(name));
	}

	private List<String> files() throws IOException {
		try (Stream<Path> files = Files.walk(root)) {
			return files.filter(Files::isRegularFile).map(file -> root.relativize(file).toString()).sorted().toList();
		}
	}
}
