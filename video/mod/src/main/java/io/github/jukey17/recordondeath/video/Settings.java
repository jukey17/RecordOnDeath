package io.github.jukey17.recordondeath.video;

import java.nio.file.Path;
import java.util.Properties;

/** Settings read from system properties; every value is checked so a typo fails fast. */
record Settings(Path input, Path output, Camera camera, int width, int height, double fps, int bitrate,
		float back, float up, float pitch, long timeoutSeconds, Path skins) {

	enum Camera { THIRD, FIRST }

	static Settings fromProperties(Properties properties, String prefix) {
		Path input = Path.of(required(properties, prefix + "input")).toAbsolutePath();
		Path output = Path.of(required(properties, prefix + "output")).toAbsolutePath();
		if (!output.getFileName().toString().endsWith(".mp4")) {
			throw new IllegalArgumentException("output must end with .mp4");
		}
		Camera camera = switch (properties.getProperty(prefix + "camera", "third")) {
			case "third" -> Camera.THIRD;
			case "first" -> Camera.FIRST;
			default -> throw new IllegalArgumentException("camera must be third or first");
		};
		return new Settings(input, output, camera,
				intIn(properties, prefix + "width", 1280, 64, 3840),
				intIn(properties, prefix + "height", 720, 64, 2160),
				intIn(properties, prefix + "fps", 30, 1, 60),
				intIn(properties, prefix + "bitrate", 6_000_000, 100_000, 100_000_000),
				floatIn(properties, prefix + "back", 4.0f, 0f, 32f),
				floatIn(properties, prefix + "up", 0.5f, -8f, 32f),
				floatIn(properties, prefix + "pitch", 0f, -90f, 90f),
				intIn(properties, prefix + "timeout", 3600, 10, 86400),
				optionalPath(properties, prefix + "skins"));
	}

	/** Directory of the skins saved with the clip (SkinManifest); absent means the default skins. */
	private static Path optionalPath(Properties properties, String key) {
		String value = properties.getProperty(key);
		return value == null || value.isEmpty() ? null : Path.of(value).toAbsolutePath();
	}

	private static String required(Properties properties, String key) {
		String value = properties.getProperty(key);
		if (value == null || value.isEmpty()) {
			throw new IllegalArgumentException(key + " is required");
		}
		return value;
	}

	private static int intIn(Properties properties, String key, int fallback, int min, int max) {
		String raw = properties.getProperty(key);
		int value;
		try {
			value = raw == null ? fallback : Integer.parseInt(raw);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(key + " must be an integer");
		}
		if (value < min || value > max) {
			throw new IllegalArgumentException(key + " must be between " + min + " and " + max);
		}
		return value;
	}

	private static float floatIn(Properties properties, String key, float fallback, float min, float max) {
		String raw = properties.getProperty(key);
		float value;
		try {
			value = raw == null ? fallback : Float.parseFloat(raw);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(key + " must be a number");
		}
		if (!(value >= min && value <= max)) {
			throw new IllegalArgumentException(key + " must be between " + min + " and " + max);
		}
		return value;
	}
}
