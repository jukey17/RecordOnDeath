package io.github.jukey17.replayrecorder;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import io.github.jukey17.replayrecorder.Timeline.Replay;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import io.papermc.paper.event.server.ServerResourcesReloadedEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.inventory.CraftItemType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

/**
 * Keeps the last moments of players in memory and writes them to files that the client mod Flashback can play. The
 * players need no mod. All methods are called on the main thread.
 *
 * <p>It uses the classes of the server itself, so it works only with {@link #MINECRAFT_VERSION}.
 */
public final class ReplayRecorder implements AutoCloseable {
	public static final String MINECRAFT_VERSION = "26.4.1";
	private static final int TICKS_PER_SECOND = 20;
	private static final int CLOSE_SECONDS = 60;

	private final int keepTicks;
	private final Logger log;
	private final Map<UUID, Recording> recordings = new HashMap<>();
	private final Map<ServerLevel, Movements> movements = new HashMap<>();
	private final Set<CompletableFuture<Path>> unfinished = ConcurrentHashMap.newKeySet();
	/** Compresses and writes. One thread, so that it never takes more than one core from the server. */
	private final ExecutorService background = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("replay-recorder").priority(Thread.MIN_PRIORITY).factory());
	private final Listener listener = new Events();
	private List<Entry> configuration;

	/**
	 * @param length how much is kept at least; a replay is up to 10 seconds longer
	 * @throws IllegalStateException when the server has another version
	 */
	public ReplayRecorder(Plugin plugin, Duration length) {
		if (!Bukkit.getMinecraftVersion().equals(MINECRAFT_VERSION)) {
			throw new IllegalStateException("only Minecraft " + MINECRAFT_VERSION + " can be recorded, not " + Bukkit.getMinecraftVersion());
		}
		keepTicks = Math.toIntExact(length.toSeconds() * TICKS_PER_SECOND);
		log = plugin.getLogger();
		Bukkit.getPluginManager().registerEvents(listener, plugin);
	}

	/** Starts to record the player, unless they are being recorded. It ends when they leave the server. */
	public void start(Player player) {
		recordings.computeIfAbsent(player.getUniqueId(), id -> new Recording(player, keepTicks, background, cause ->
				log.log(Level.WARNING, "the recording of " + player.getName() + " has failed", cause)));
	}

	public boolean isRecording(Player player) {
		Recording recording = recordings.get(player.getUniqueId());
		return recording != null && recording.active();
	}

	/** Forgets what has been recorded of the player. Replays that are being saved are not affected. */
	public void stop(Player player) {
		Recording recording = recordings.remove(player.getUniqueId());
		if (recording != null) {
			recording.stop();
		}
	}

	/**
	 * Saves what has been recorded of the player up to now. It does not matter what happens to the player afterwards.
	 *
	 * @param file a zip that does not exist; its directory is made
	 * @param attachments gets the start and the end of what the replay shows, and returns more files for the zip by their
	 *     names. It is called on another thread and must not wait there. When it fails, the replay is saved without them
	 * @return completes with the file, on any thread, when it is written, or fails when it cannot be written
	 */
	public CompletableFuture<Path> save(Player player, Path file, BiFunction<Instant, Instant, CompletableFuture<Map<String, byte[]>>> attachments) {
		if (!isRecording(player)) {
			return CompletableFuture.failedFuture(new IllegalStateException("not recorded"));
		}
		String name = player.getName();
		CompletableFuture<Replay> replay = recordings.get(player.getUniqueId()).copy();
		CompletableFuture<Map<String, byte[]>> attached = replay
				.thenComposeAsync(copy -> copy == null ? CompletableFuture.completedFuture(Map.<String, byte[]>of()) : attachments.apply(copy.start(), copy.end()), background)
				.exceptionally(failure -> {
					log.log(Level.WARNING, "the replay of " + name + " is saved without its attachments", failure);
					return Map.of();
				});
		CompletableFuture<Path> result = replay.thenCombineAsync(attached, (copy, files) -> write(file, name, copy, files), background);
		unfinished.add(result);
		result.whenComplete((path, failure) -> unfinished.remove(result));
		return result.copy();
	}

	private static Path write(Path file, String name, Replay replay, Map<String, byte[]> attachments) {
		if (replay == null) {
			throw new IllegalStateException("nothing has been recorded yet");
		}
		var version = SharedConstants.getCurrentVersion();
		try {
			ReplayFile.write(file, name, new ReplayFile.Game(version.name(), version.dataVersion().version(), version.protocolVersion()), replay, attachments);
			return file;
		} catch (IOException e) {
			throw new CompletionException(e);
		}
	}

	/** Stops all recordings and waits until the replays are written. */
	@Override
	public void close() {
		HandlerList.unregisterAll(listener);
		try {
			CompletableFuture.allOf(unfinished.toArray(CompletableFuture<?>[]::new)).handle((done, failure) -> null).get(CLOSE_SECONDS, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (ExecutionException | TimeoutException e) {
			log.warning("the server stops before all replays are written");
		}
		recordings.values().forEach(Recording::stop);
		recordings.clear();
		background.shutdownNow();
	}

	private void tick() {
		recordings.values().removeIf(recording -> !recording.active());
		if (recordings.isEmpty()) {
			movements.clear();
			return;
		}
		if (configuration == null) {
			configuration = World.configuration(MinecraftServer.getServer());
		}
		Map<Recording, ServerLevel> levels = new HashMap<>();
		recordings.forEach((id, recording) -> levels.put(recording, handle(Objects.requireNonNull(Bukkit.getPlayer(id))).level()));
		movements.keySet().retainAll(Set.copyOf(levels.values()));
		for (ServerLevel level : Set.copyOf(levels.values())) {
			movements.computeIfAbsent(level, key -> new Movements()).update(level);
		}
		levels.forEach((recording, level) -> recording.tick(configuration, movements.get(level)));
	}

	private static ServerPlayer handle(Player player) {
		return ((CraftPlayer) player).getHandle();
	}

	private final class Events implements Listener {
		/** After everything that belongs to the tick has been sent. */
		@EventHandler
		void onTick(ServerTickEndEvent event) {
			tick();
		}

		/** The client shows the swing before the server knows of it. */
		@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
		void onSwing(PlayerArmSwingEvent event) {
			Recording recording = recordings.get(event.getPlayer().getUniqueId());
			if (recording != null) {
				ServerPlayer player = handle(event.getPlayer());
				InteractionHand hand = event.getHand() == EquipmentSlot.OFF_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
				recording.add(new ClientboundSwingAnimationPacket(player, hand, player.getItemInHand(hand).getAttackAnimation()));
			}
		}

		/** Of all entities, so it has to be quick. The sound has been made already, even when the event is cancelled. */
		@EventHandler(priority = EventPriority.MONITOR)
		void onGameEvent(GenericGameEvent event) {
			if (event.getEntity() instanceof Player player && !event.isAsynchronous()) {
				var at = event.getLocation();
				sounds(player, own -> OwnSounds.of(event.getEvent(), own, new BlockPos(at.getBlockX(), at.getBlockY(), at.getBlockZ())));
			}
		}

		@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
		void onPlace(BlockPlaceEvent event) {
			if (event.canBuild()) {
				sounds(event.getPlayer(), player -> OwnSounds.placing(player.level(), position(event.getBlockPlaced()), CraftItemType.bukkitToMinecraft(event.getItemInHand().getType())));
			}
		}

		@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
		void onBreak(BlockBreakEvent event) {
			sounds(event.getPlayer(), player -> List.of(OwnSounds.breaking(player.level(), position(event.getBlock()))));
		}

		@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
		void onBucketFill(PlayerBucketFillEvent event) {
			// Milk comes from an animal, not from the block.
			if (event.getItemStack() == null || event.getItemStack().getType() != Material.MILK_BUCKET) {
				sounds(event.getPlayer(), player -> OwnSounds.fillingBucket(player, position(event.getBlock())));
			}
		}

		@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
		void onBucketEmpty(PlayerBucketEmptyEvent event) {
			sounds(event.getPlayer(), player -> OwnSounds.emptyingBucket(player.level(), position(event.getBlock()), CraftItemType.bukkitToMinecraft(event.getBucket())));
		}

		@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
		void onFall(EntityDamageEvent event) {
			if (event.getEntity() instanceof Player player && event.getCause() == EntityDamageEvent.DamageCause.FALL) {
				sounds(player, own -> OwnSounds.falling(own, (int) event.getDamage()));
			}
		}

		private void sounds(Player player, Function<ServerPlayer, List<Packet<?>>> sounds) {
			Recording recording = recordings.get(player.getUniqueId());
			if (recording != null) {
				sounds.apply(handle(player)).forEach(recording::add);
			}
		}

		private static BlockPos position(Block block) {
			return new BlockPos(block.getX(), block.getY(), block.getZ());
		}

		@EventHandler(priority = EventPriority.MONITOR)
		void onQuit(PlayerQuitEvent event) {
			stop(event.getPlayer());
		}

		/** The tags may have changed. */
		@EventHandler
		void onReload(ServerResourcesReloadedEvent event) {
			configuration = null;
		}
	}
}
