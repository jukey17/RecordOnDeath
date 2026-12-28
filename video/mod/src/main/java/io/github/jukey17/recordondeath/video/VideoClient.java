package io.github.jukey17.recordondeath.video;

import com.mojang.blaze3d.systems.RenderSystem;
import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.combo_options.AudioCodec;
import com.moulberry.flashback.combo_options.ExportProjection;
import com.moulberry.flashback.combo_options.TrackingBodyPart;
import com.moulberry.flashback.combo_options.VideoCodec;
import com.moulberry.flashback.combo_options.VideoContainer;
import com.moulberry.flashback.exporting.ExportJob;
import com.moulberry.flashback.exporting.ExportSettings;
import com.moulberry.flashback.keyframe.impl.TrackEntityKeyframe;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.entity.Entity;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renders one replay without a person at the keyboard.
 *
 * <p>Inactive unless -Drecordondeath.video.input is set. Exit codes: 0 video written,
 * 3 replay never became ready, 4 export finished without a video, 5 timeout, 6 error,
 * 7 the title screen did not appear in time (for example, no usable graphics backend).
 */
public final class VideoClient implements ClientModInitializer {
	private static final Logger LOGGER = LoggerFactory.getLogger("record-on-death-video");
	private static final String PREFIX = "recordondeath.video.";
	/** Ticks to wait after the replay world appears, so chunks of the snapshot are in place. */
	private static final int SETTLE_TICKS = 60;
	/** A client that cannot create its window hangs on an error screen; fail early instead. */
	private static final long STARTUP_SECONDS = 300;
	/** Flashback logs an unreadable replay and goes back to the title screen; it never gets ready. */
	private static final long OPENING_SECONDS = 180;

	private enum Stage { WAIT_TITLE, OPENING, SETTLING, EXPORTING }

	/** The skins saved with the clip, by player; empty when none were given. */
	private final Map<UUID, FilePlayerSkin> skins = new HashMap<>();
	private Settings settings;
	private volatile Stage stage = Stage.WAIT_TITLE;
	private int settleTicks;
	private long deadline;
	private long startupDeadline;
	private long openingDeadline;
	private Instant startedAt;
	/** How long every step took, for the log: they show what is worth making faster. */
	private final StringBuilder times = new StringBuilder();
	private long stepStarted = ManagementFactory.getRuntimeMXBean().getStartTime();
	private boolean warmingUp;

	@Override
	public void onInitializeClient() {
		String input = System.getProperty(PREFIX + "input");
		if (input == null) {
			return;
		}
		try {
			settings = Settings.fromProperties(System.getProperties(), PREFIX);
		} catch (IllegalArgumentException e) {
			LOGGER.error("bad settings: {}", e.getMessage());
			exit(6);
			return;
		}
		deadline = System.nanoTime() + settings.timeoutSeconds() * 1_000_000_000L;
		startupDeadline = System.nanoTime() + STARTUP_SECONDS * 1_000_000_000L;
		startedAt = Instant.now();
		Thread watchdog = new Thread(this::watchDeadlines, "replay-video-deadlines");
		watchdog.setDaemon(true);
		watchdog.start();
		ClientTickEvents.END_CLIENT_TICK.register(this::tick);
		LOGGER.info("input {} output {} camera {} skins {}", settings.input(), settings.output(), settings.camera(), settings.skins());
	}

	/**
	 * Enforces the deadlines from its own thread, so a client whose render thread hangs (a crash
	 * screen, a stuck export) still exits instead of waiting for an outer timeout.
	 */
	private void watchDeadlines() {
		while (true) {
			long now = System.nanoTime();
			if (stage == Stage.WAIT_TITLE && now > startupDeadline) {
				LOGGER.error("no title screen within {} s", STARTUP_SECONDS);
				exit(7);
			}
			if (now > deadline) {
				LOGGER.error("timeout in stage {}", stage);
				exit(5);
			}
			try {
				Thread.sleep(1000);
			} catch (InterruptedException e) {
				return;
			}
		}
	}

	private void tick(Minecraft minecraft) {
		try {
			switch (stage) {
				case WAIT_TITLE -> {
					if (minecraft.gui.screen() instanceof TitleScreen && minecraft.gui.overlay() == null) {
						stage = Stage.OPENING;
						endStep("start");
						warnWithoutGraphicsCard();
						openingDeadline = System.nanoTime() + OPENING_SECONDS * 1_000_000_000L;
						Path input = settings.input();
						minecraft.execute(() -> Flashback.openReplayWorld(input));
					}
				}
				case OPENING -> {
					ReplayServer server = Flashback.getReplayServer();
					if (server != null && minecraft.level != null && minecraft.player != null && !server.isProcessingSnapshot) {
						// Before settling, so the textures are loaded when the export starts.
						applySkins();
						stage = Stage.SETTLING;
						endStep("open");
						settleTicks = 0;
					} else if (System.nanoTime() > openingDeadline) {
						LOGGER.error("replay did not open within {} s", OPENING_SECONDS);
						exit(3);
					}
				}
				case SETTLING -> {
					if (++settleTicks >= SETTLE_TICKS) {
						startExport(minecraft);
					}
				}
				case EXPORTING -> {
					// The export runs the ticks of the client itself. The first tick after a frame of the video ends the
					// warm-up, so it includes the frames of one tick.
					if (warmingUp && (Flashback.EXPORT_JOB == null || Flashback.EXPORT_JOB.progressOutOf > 0)) {
						warmingUp = false;
						endStep("warm-up");
					}
					if (Flashback.EXPORT_JOB == null) {
						endStep("export");
						LOGGER.info("times:{}", times);
						finish();
					}
				}
			}
		} catch (RuntimeException e) {
			LOGGER.error("failed in stage {}", stage, e);
			exit(6);
		}
	}

	private void startExport(Minecraft minecraft) {
		ReplayServer server = Flashback.getReplayServer();
		if (server == null || minecraft.level == null) {
			LOGGER.error("replay closed before export");
			exit(3);
			return;
		}
		Entity target = minecraft.level.getEntity(server.getLocalPlayerId());
		if (target == null) {
			// Keep settling until the recorded player is spawned; the deadline ends the wait.
			return;
		}
		LOGGER.info("following {} ({}), {} ticks", target.getName().getString(), target.getUUID(), server.getTotalReplayTicks());

		EditorState state = EditorStateManager.getCurrent();
		if (state == null) {
			LOGGER.error("no editor state");
			exit(3);
			return;
		}
		long stamp = state.acquireWrite();
		try {
			EditorScene scene = state.getCurrentScene(stamp);
			scene.keyframeTracks.clear();
			KeyframeTrack track = new KeyframeTrack(TrackEntityKeyframeType.INSTANCE);
			track.keyframesByTick.put(0, cameraKeyframe(target));
			scene.keyframeTracks.add(track);
			state.hideDuringExport.clear();
			if (settings.camera() == Settings.Camera.FIRST) {
				// The camera sits inside the head; hide the body so it does not fill the view.
				state.hideDuringExport.add(target.getUUID());
			}
		} finally {
			state.release(stamp);
		}

		String[] encoders = VideoCodec.H264.getEncoders();
		if (encoders.length == 0) {
			LOGGER.error("no H.264 encoder");
			exit(6);
			return;
		}
		// The export renders with this copy. The copy goes through Flashback's serialization, which turns
		// every RecordedSkin back into a plain FilePlayerSkin (guessed arm width, no cape): put them back.
		EditorState exportState = state.copy();
		exportState.skinOverrideFromFile.clear();
		exportState.skinOverrideFromFile.putAll(skins);
		ExportSettings export = new ExportSettings(
				"record-on-death-video", exportState,
				target.position(), target.getYRot(), target.getXRot(),
				settings.width(), settings.height(), 0, server.getTotalReplayTicks(),
				ExportProjection.PERSPECTIVE, 1.0f, settings.fps(), true, false,
				VideoContainer.MP4, VideoCodec.H264, encoders[0], settings.bitrate(),
				false, false, true, true, AudioCodec.AAC, settings.output(), null);
		LOGGER.info("export with encoder {}", encoders[0]);
		endStep("settle");
		stage = Stage.EXPORTING;
		warmingUp = true;
		Flashback.EXPORT_JOB = new ExportJob(export);
	}

	/**
	 * Puts the skins saved with the clip on the recorded player and on everyone else in the replay.
	 * Flashback's renderer looks the override up by UUID for every player it draws.
	 */
	private void applySkins() {
		EditorState state = EditorStateManager.getCurrent();
		if (settings.skins() == null || state == null) {
			return;
		}
		Map<UUID, SkinManifest.Entry> entries = SkinManifest.read(settings.skins());
		long stamp = state.acquireWrite();
		try {
			state.skinOverrideFromFile.clear();
			for (SkinManifest.Entry entry : entries.values()) {
				skins.put(entry.uuid(), new RecordedSkin(entry.uuid(), entry.skin(), entry.model(), entry.cape()));
				state.skinOverrideFromFile.put(entry.uuid(), skins.get(entry.uuid()));
				LOGGER.info("skin for {} from {}", entry.uuid(), entry.skin().getFileName());
			}
		} finally {
			state.release(stamp);
		}
	}

	/**
	 * Flashback places the camera at the eye position plus positionOffset (world axes) plus viewOffset
	 * turned by the head's yaw and pitch, and looks where the head looks. +z of viewOffset is behind.
	 */
	private TrackEntityKeyframe cameraKeyframe(Entity target) {
		if (settings.camera() == Settings.Camera.FIRST) {
			return new TrackEntityKeyframe(target.getUUID(), TrackingBodyPart.HEAD, 0, 0,
					new Vector3d(), new Vector3d(), 0, InterpolationType.HOLD);
		}
		return new TrackEntityKeyframe(target.getUUID(), TrackingBodyPart.HEAD, 0, settings.pitch(),
				new Vector3d(0, settings.up(), 0), new Vector3d(0, 0, settings.back()), 0, InterpolationType.HOLD);
	}

	/** Without a driver for the graphics card Mesa falls back to the CPU, which works but is slow. */
	private static void warnWithoutGraphicsCard() {
		String device = RenderSystem.getDevice().getDeviceInfo().name();
		if (!System.getenv().getOrDefault("RENDER_GPU", "").isEmpty() && device.startsWith("llvmpipe")) {
			LOGGER.warn("RENDER_GPU is set, but the CPU draws: {}", device);
		}
	}

	private void endStep(String name) {
		long now = System.currentTimeMillis();
		times.append(String.format(Locale.ROOT, " %s %.1f s", name, (now - stepStarted) / 1000.0));
		stepStarted = now;
	}

	private void finish() {
		Path output = settings.output();
		try {
			// A file left by an earlier run must not count: it has to be written after this start.
			if (Files.isRegularFile(output) && Files.size(output) > 0
					&& !Files.getLastModifiedTime(output).toInstant().isBefore(startedAt)) {
				LOGGER.info("wrote {} ({} bytes)", output, Files.size(output));
				exit(0);
				return;
			}
		} catch (java.io.IOException e) {
			LOGGER.error("cannot read output", e);
		}
		LOGGER.error("export finished without {}", output);
		exit(4);
	}

	private static void exit(int code) {
		// halt: the client's shutdown would wait on the render thread that is calling us.
		LOGGER.info("exit {}", code);
		System.out.flush();
		System.err.flush();
		Runtime.getRuntime().halt(code);
	}
}
