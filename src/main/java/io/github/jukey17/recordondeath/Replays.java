package io.github.jukey17.recordondeath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Where the replays are: in a directory for every player, named after the time, so that their names sort by age. */
final class Replays {
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss-SSS");
	private static final String SUFFIX = ".zip";

	private final Path root;
	private final int perPlayer;

	/** @param perPlayer how many are kept for each player; 0 for all */
	Replays(Path root, int perPlayer) {
		this.root = root;
		this.perPlayer = perPlayer;
	}

	Path file(String player, LocalDateTime time) {
		// Proxies can let in players with other characters in their names.
		String directory = player.replaceAll("[^A-Za-z0-9_.-]", "_");
		if (directory.isEmpty() || directory.chars().allMatch(c -> c == '.')) {
			directory = "_" + directory;
		}
		return root.resolve(directory).resolve(TIME.format(time) + SUFFIX);
	}

	/** Deletes the oldest replays next to the file if there are too many. */
	void prune(Path file) throws IOException {
		if (perPlayer == 0) {
			return;
		}
		List<Path> replays;
		try (Stream<Path> files = Files.list(file.getParent())) {
			replays = files.filter(path -> path.getFileName().toString().endsWith(SUFFIX)).sorted(Comparator.reverseOrder()).toList();
		}
		for (Path old : replays.subList(Math.min(perPlayer, replays.size()), replays.size())) {
			Files.deleteIfExists(old);
		}
	}
}
