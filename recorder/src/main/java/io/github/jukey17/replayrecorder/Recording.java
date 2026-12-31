package io.github.jukey17.replayrecorder;

import com.mojang.datafixers.util.Pair;
import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import io.github.jukey17.replayrecorder.Timeline.Replay;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

/**
 * Records one player: the packets that are sent to them, and what their own client does not need to be told, such as
 * their own movements. The packets are taken from the connection, on its thread. Everything else is read on the main
 * thread and then handed to the thread of the connection, so that it is recorded between the packets sent before and after.
 */
final class Recording extends ChannelDuplexHandler {
	private static final String HANDLER = "record_on_death_recorder";
	private static final int PART_TICKS = 200;
	private static final int REPLACED_CHUNKS_PER_TICK = 2;

	private final Player player;
	private final Channel channel;
	private final Executor background;
	private final Consumer<Throwable> failed;

	// The thread of the connection.
	private final Packets packets;
	private final Timeline timeline;
	private final ChunkCache chunks = new ChunkCache();
	private final BossBars bossBars = new BossBars();
	private volatile boolean active = true;

	// The main thread.
	private final Map<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
	private ServerPlayer handle;
	private ServerLevel level;
	private int age = PART_TICKS;

	/** @param failed called once, from any thread, when the recording had to be given up */
	Recording(Player player, int keepTicks, Executor background, Consumer<Throwable> failed) {
		this.player = player;
		this.background = background;
		this.failed = failed;
		ServerPlayer current = handle();
		channel = current.connection.connection.channel;
		packets = new Packets(current.registryAccess());
		timeline = new Timeline(keepTicks);
		List<ClientboundLevelChunkWithLightPacket> sent = World.sentChunks(current);
		run(() -> sent.forEach(chunk -> chunks.track(chunk, chunkBytes(chunk))));
		if (channel.pipeline().get("packet_handler") != null) {
			channel.pipeline().addBefore("packet_handler", HANDLER, this);
		} else {
			channel.pipeline().addLast(HANDLER, this);
		}
	}

	private ServerPlayer handle() {
		return ((CraftPlayer) player).getHandle();
	}

	boolean active() {
		return active;
	}

	/** In the order of the calls, after all packets that were sent before. */
	private void run(Runnable task) {
		Runnable guarded = () -> {
			if (active) {
				try {
					task.run();
				} catch (RuntimeException | LinkageError e) {
					fail(e);
				}
			}
		};
		try {
			channel.eventLoop().execute(guarded);
		} catch (RejectedExecutionException e) {
			// The server has stopped its connections: there is no other thread any more.
			guarded.run();
		}
	}

	private void fail(Throwable cause) {
		if (active) {
			active = false;
			failed.accept(cause);
		}
	}

	@Override
	public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception {
		if (active) {
			try {
				if (message instanceof BundlePacket<?> bundle) {
					bundle.subPackets().forEach(this::record);
				} else if (message instanceof Packet<?> packet) {
					record(packet);
				}
			} catch (RuntimeException | LinkageError e) {
				fail(e);
			}
		}
		super.write(context, message, promise);
	}

	private void record(Packet<?> sent) {
		chunks.unload(sent);
		if (sent instanceof ClientboundLoginPacket) {
			bossBars.clear();
		}
		Packet<?> packet = Packets.playable(sent);
		if (packet == null || packet instanceof ClientboundBossEventPacket bar && !bossBars.track(bar)) {
			return;
		}
		Blob bytes = packet instanceof ClientboundLevelChunkWithLightPacket chunk ? chunkBytes(chunk) : new Blob(packets.encode(packet));
		chunks.track(packet, bytes);
		timeline.add(new Entry(Action.GAME_PACKET, bytes));
	}

	/** Chunks are most of a recording. */
	private Blob chunkBytes(ClientboundLevelChunkWithLightPacket packet) {
		Blob bytes = new Blob(packets.encode(packet));
		background.execute(bytes::compress);
		return bytes;
	}

	private void encode(List<Packet<?>> from, List<Entry> to) {
		for (Packet<?> packet : from) {
			if (packet instanceof BundlePacket<?> bundle) {
				bundle.subPackets().forEach(part -> to.add(new Entry(Action.GAME_PACKET, packets.encode(part))));
			} else {
				to.add(new Entry(Action.GAME_PACKET, packets.encode(packet)));
			}
		}
	}

	/** @param movements of the level of the player */
	void tick(List<Entry> configuration, Movements movements) {
		Instant now = Instant.now();
		handle = handle();
		if (++age >= PART_TICKS) {
			age = 0;
			equipment.clear();
			begin(configuration, now);
		} else if (level != handle.level()) {
			// Flashback has made a new player.
			equipment.clear();
			List<Packet<?>> self = World.self(handle);
			run(() -> self.forEach(this::record));
		}
		level = handle.level();
		for (long position : chunks.takeWorn(REPLACED_CHUNKS_PER_TICK)) {
			ClientboundLevelChunkWithLightPacket chunk = World.chunk(level, position);
			if (chunk != null) {
				run(() -> chunks.replace(chunk, chunkBytes(chunk)));
			}
		}
		Packet<?> worn = changedEquipment();
		byte[] moved = Movements.payload(handle, movements);
		run(() -> {
			if (worn != null) {
				record(worn);
			}
			timeline.add(new Entry(Action.MOVE_ENTITIES, moved));
			timeline.tick(now);
		});
	}

	private void begin(List<Entry> configuration, Instant now) {
		Packet<?> login = World.login(handle);
		Entry localPlayer = World.localPlayer(handle);
		List<Packet<?>> surroundings = World.surroundings(handle);
		List<Packet<?>> entities = World.self(handle);
		entities.addAll(World.entities(handle));
		run(() -> {
			List<Entry> snapshot = new ArrayList<>(configuration);
			encode(List.of(login), snapshot);
			snapshot.add(localPlayer);
			encode(surroundings, snapshot);
			encode(bossBars.packets(), snapshot);
			chunks.addTo(snapshot);
			encode(entities, snapshot);
			timeline.begin(snapshot, now);
		});
	}

	/** Null when nothing has changed. */
	private Packet<?> changedEquipment() {
		List<Pair<EquipmentSlot, ItemStack>> changed = new ArrayList<>();
		for (EquipmentSlot slot : EquipmentSlot.values()) {
			ItemStack item = handle.getItemBySlot(slot);
			if (!ItemStack.matches(item, equipment.getOrDefault(slot, ItemStack.EMPTY))) {
				ItemStack copy = item.copy();
				equipment.put(slot, copy);
				changed.add(Pair.of(slot, copy));
			}
		}
		return changed.isEmpty() ? null : new ClientboundSetEquipmentPacket(handle.getId(), changed);
	}

	/** Adds a packet that the client of the player is not sent, because it is about their own actions. */
	void add(Packet<?> packet) {
		run(() -> record(packet));
	}

	/** What has been recorded so far, or null. It is safe from whatever happens to the player from now on. */
	CompletableFuture<Replay> copy() {
		CompletableFuture<Replay> result = new CompletableFuture<>();
		Instant now = Instant.now();
		Runnable copy = () -> result.complete(timeline.copy(now));
		try {
			channel.eventLoop().execute(copy);
		} catch (RejectedExecutionException e) {
			copy.run();
		}
		return result;
	}

	void stop() {
		run(() -> {
			active = false;
			if (channel.pipeline().context(this) != null) {
				channel.pipeline().remove(this);
			}
		});
	}
}
