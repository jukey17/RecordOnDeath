package io.github.jukey17.recordondeath;

import io.github.jukey17.recordondeath.api.RecordOnDeath;
import io.github.jukey17.replayrecorder.ReplayRecorder;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Keeps everyone who is alive recorded and saves the replay of every death. */
public final class RecordOnDeathPlugin extends JavaPlugin implements Listener {
	private static final int CHECK_TICKS = 20;
	/** Also delays the stop of the server, when someone has just died and the bot does not answer. */
	private static final Duration VOICE_TIMEOUT = Duration.ofSeconds(5);

	private final Deaths deaths = new Deaths(this::save);
	private ReplayRecorder recorder;
	private Replays replays;
	/** Null without the voice chat. */
	private Voice voice;

	@Override
	public void onEnable() {
		saveDefaultConfig();
		int seconds = Math.clamp(getConfig().getInt("seconds"), 5, 600);
		replays = new Replays(getDataFolder().toPath().resolve("replays"), Math.max(0, getConfig().getInt("replays-per-player")));
		try {
			recorder = new ReplayRecorder(this, Duration.ofSeconds(seconds));
		} catch (IllegalStateException e) {
			getLogger().severe(e.getMessage());
			getServer().getPluginManager().disablePlugin(this);
			return;
		}
		voice = voice(getConfig().getString("voice-url", "").strip());
		getServer().getPluginManager().registerEvents(this, this);
		getServer().getServicesManager().register(RecordOnDeath.class, deaths, this, ServicePriority.Normal);
		Bukkit.getScheduler().runTaskTimer(this, deaths::tick, 1, 1);
		// Again and again: players change their game mode, and a recording can fail.
		Bukkit.getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::check), 1, CHECK_TICKS);
		if (voice != null) {
			Bukkit.getScheduler().runTaskTimer(this, () -> voice.online(Bukkit.getOnlinePlayers().size()), 1, CHECK_TICKS);
		}
	}

	@Override
	public void onDisable() {
		if (recorder != null) {
			deaths.stopping();
			recorder.close();
		}
		if (voice != null) {
			voice.close();
		}
	}

	private Voice voice(String url) {
		if (url.isEmpty()) {
			return null;
		}
		try {
			return new Voice(url, VOICE_TIMEOUT, getLogger()::warning);
		} catch (IllegalArgumentException e) {
			getLogger().warning("the replays are saved without the voice chat, because voice-url in config.yml is " + e.getMessage());
			return null;
		}
	}

	private CompletableFuture<Map<String, byte[]>> attachments(Instant start, Instant end) {
		return voice == null ? CompletableFuture.completedFuture(Map.of()) : voice.files(start, end);
	}

	private void check(Player player) {
		if (deaths.isPending(player.getUniqueId())) {
			return;
		}
		if (player.getGameMode() == GameMode.SPECTATOR) {
			recorder.stop(player);
		} else {
			recorder.start(player);
		}
	}

	private void save(Player player) {
		String name = player.getName();
		recorder.save(player, replays.file(name, LocalDateTime.now()), this::attachments).whenComplete((file, failure) -> {
			if (failure != null) {
				getLogger().log(Level.WARNING, "the replay of the death of " + name + " is not saved", failure);
			} else {
				prune(file);
			}
		});
	}

	private void prune(Path file) {
		try {
			replays.prune(file);
		} catch (IOException e) {
			getLogger().log(Level.WARNING, "cannot delete old replays", e);
		}
	}

	@EventHandler(priority = EventPriority.MONITOR)
	void onJoin(PlayerJoinEvent event) {
		check(event.getPlayer());
	}

	/** MONITOR: another plugin can cancel the death. */
	@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
	void onDeath(PlayerDeathEvent event) {
		// Spectators can die, too, for example by a command.
		if (recorder.isRecording(event.getPlayer())) {
			deaths.died(event.getPlayer());
		}
	}

	/** Before the recorder forgets the player. */
	@EventHandler(priority = EventPriority.LOWEST)
	void onQuit(PlayerQuitEvent event) {
		deaths.leaving(event.getPlayer());
	}
}
