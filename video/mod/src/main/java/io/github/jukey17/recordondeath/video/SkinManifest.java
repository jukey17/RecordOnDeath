package io.github.jukey17.recordondeath.video;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.world.entity.player.PlayerModelType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads skins.json, written by skins.py:
 * {"players": [{"uuid": "...", "skin": "<file>.png", "model": "slim"|"wide", "cape": "<file>.png"|null}]}.
 *
 * <p>A player whose entry cannot be used is left out with a warning and keeps the default skin;
 * a missing or unreadable file means no player gets a skin. Nothing here stops the video.
 */
final class SkinManifest {
	private static final Logger LOGGER = LoggerFactory.getLogger("record-on-death-video");
	static final String FILE = "skins.json";
	private static final Pattern NAME = Pattern.compile("[0-9a-f]{32}(-cape)?\\.png");
	/** A run has a handful of players; the cap only bounds a forged file. */
	private static final int MAX_PLAYERS = 64;

	record Entry(UUID uuid, Path skin, PlayerModelType model, Path cape) {}

	private SkinManifest() {}

	static Map<UUID, Entry> read(Path directory) {
		Map<UUID, Entry> result = new LinkedHashMap<>();
		Path file = directory.resolve(FILE);
		if (!Files.isRegularFile(file)) {
			LOGGER.warn("no {} in {}; every player keeps the default skin", FILE, directory);
			return result;
		}
		JsonArray players;
		try {
			if (Files.size(file) > 64 * 1024) {
				throw new IOException("too large");
			}
			JsonElement root = JsonParser.parseString(Files.readString(file));
			players = root.getAsJsonObject().getAsJsonArray("players");
			if (players == null) {
				throw new IllegalStateException("no players");
			}
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("cannot read {}: {}; every player keeps the default skin", file, e.toString());
			return result;
		}
		for (JsonElement element : players) {
			if (result.size() >= MAX_PLAYERS) {
				LOGGER.warn("more than {} players in {}; the rest keep the default skin", MAX_PLAYERS, file);
				break;
			}
			try {
				Entry entry = entry(directory, element.getAsJsonObject());
				result.put(entry.uuid(), entry);
			} catch (RuntimeException e) {
				LOGGER.warn("skipping a player in {}: {}", file, e.toString());
			}
		}
		return result;
	}

	private static Entry entry(Path directory, JsonObject player) {
		UUID uuid = UUID.fromString(player.get("uuid").getAsString());
		PlayerModelType model = switch (player.get("model").getAsString()) {
			case "slim" -> PlayerModelType.SLIM;
			case "wide" -> PlayerModelType.WIDE;
			default -> throw new IllegalArgumentException("model must be slim or wide");
		};
		Path skin = file(directory, player.get("skin").getAsString());
		JsonElement cape = player.get("cape");
		return new Entry(uuid, skin, model, cape == null || cape.isJsonNull() ? null : file(directory, cape.getAsString()));
	}

	/** Only plain names in the directory itself: no separators, no "..". */
	private static Path file(Path directory, String name) {
		if (!NAME.matcher(name).matches()) {
			throw new IllegalArgumentException("unexpected file name " + name);
		}
		return directory.resolve(name);
	}
}
