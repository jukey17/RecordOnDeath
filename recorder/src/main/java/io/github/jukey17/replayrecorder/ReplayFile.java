package io.github.jukey17.replayrecorder;

import com.google.gson.JsonObject;
import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import io.github.jukey17.replayrecorder.Timeline.Replay;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes the format of the client mod Flashback: a zip with metadata.json and the recording: a magic number, the
 * names of the actions, the length of the snapshot, the snapshot and the entries. An entry is the index of its action,
 * the length of its payload and the payload.
 */
final class ReplayFile {
	static final int MAGIC = 0xD780E884;
	/** Longer recordings may be split into several chunks. */
	private static final String CHUNK = "c0.flashback";

	record Game(String version, int dataVersion, int protocolVersion) {}

	private ReplayFile() {}

	/**
	 * The file appears under its name only when it is complete.
	 *
	 * @param attachments more files for the zip by their names; Flashback ignores them
	 */
	static void write(Path file, String name, Game game, Replay replay, Map<String, byte[]> attachments) throws IOException {
		Files.createDirectories(file.getParent());
		Path unfinished = file.resolveSibling(file.getFileName() + ".tmp");
		try {
			try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(unfinished)))) {
				zip.putNextEntry(new ZipEntry(CHUNK));
				DataOutputStream out = new DataOutputStream(zip);
				write(out, replay);
				out.flush();
				zip.closeEntry();
				zip.putNextEntry(new ZipEntry("metadata.json"));
				zip.write(metadata(name, game, replay).toString().getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
				for (Map.Entry<String, byte[]> attachment : attachments.entrySet()) {
					zip.putNextEntry(new ZipEntry(attachment.getKey()));
					zip.write(attachment.getValue());
					zip.closeEntry();
				}
			}
			Files.move(unfinished, file, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(unfinished);
		}
	}

	private static JsonObject metadata(String name, Game game, Replay replay) {
		JsonObject chunk = new JsonObject();
		chunk.addProperty("duration", replay.ticks());
		chunk.addProperty("forcePlaySnapshot", false);
		JsonObject chunks = new JsonObject();
		chunks.add(CHUNK, chunk);
		JsonObject result = new JsonObject();
		result.addProperty("uuid", UUID.randomUUID().toString());
		result.addProperty("name", name);
		result.addProperty("version_string", game.version());
		result.addProperty("world_name", "");
		result.addProperty("data_version", game.dataVersion());
		result.addProperty("protocol_version", game.protocolVersion());
		result.addProperty("total_ticks", replay.ticks());
		result.add("chunks", chunks);
		return result;
	}

	private static void write(DataOutputStream out, Replay replay) throws IOException {
		out.writeInt(MAGIC);
		writeVarInt(out, Action.values().length);
		for (Action action : Action.values()) {
			byte[] id = ("flashback:action/" + action.name().toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8);
			writeVarInt(out, id.length);
			out.write(id);
		}
		long length = 0;
		for (Entry entry : replay.snapshot()) {
			// The index of an action is always one byte long.
			length += 1 + Integer.BYTES + entry.payload().size();
		}
		out.writeInt(Math.toIntExact(length));
		write(out, replay.snapshot());
		write(out, replay.entries());
	}

	private static void write(DataOutputStream out, List<Entry> entries) throws IOException {
		for (Entry entry : entries) {
			writeVarInt(out, entry.action().ordinal());
			out.writeInt(entry.payload().size());
			out.write(entry.payload().bytes());
		}
	}

	private static void writeVarInt(DataOutputStream out, int value) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(5);
		while ((value & ~0x7F) != 0) {
			bytes.write(value & 0x7F | 0x80);
			value >>>= 7;
		}
		bytes.write(value);
		out.write(bytes.toByteArray());
	}
}
