package io.github.jukey17.replayrecorder;

import io.github.jukey17.replayrecorder.Timeline.Action;
import io.github.jukey17.replayrecorder.Timeline.Entry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.level.ChunkPos;

/** The chunks that the client has: as they were sent, and what was sent about them since. Used by the thread of the connection. */
final class ChunkCache {
	/** With more changes than this, a chunk is worth sending again. */
	static final int MAX_CHANGES = 256;

	private record Chunk(Blob sent, List<Blob> changes) {}

	private final Map<Long, Chunk> chunks = new LinkedHashMap<>();
	private final Set<Long> worn = ConcurrentHashMap.newKeySet();

	void track(Packet<?> packet, Blob bytes) {
		switch (packet) {
			case ClientboundLevelChunkWithLightPacket chunk -> chunks.put(ChunkPos.pack(chunk.x(), chunk.z()), new Chunk(bytes, new ArrayList<>()));
			case ClientboundBlockUpdatePacket update -> changed(update.getPos(), bytes);
			case ClientboundBlockEntityDataPacket update -> changed(update.getPos(), bytes);
			case ClientboundLightUpdatePacket update -> changed(ChunkPos.pack(update.x(), update.z()), bytes);
			case ClientboundSectionBlocksUpdatePacket update -> {
				BlockPos[] first = new BlockPos[1];
				update.runUpdates((position, state) -> {
					if (first[0] == null) {
						first[0] = position.immutable();
					}
				});
				if (first[0] != null) {
					changed(first[0], bytes);
				}
			}
			default -> { }
		}
	}

	/** For packets that are not necessarily recorded themselves. */
	void unload(Packet<?> packet) {
		if (packet instanceof ClientboundForgetLevelChunkPacket forget) {
			chunks.remove(forget.pos().pack());
			worn.remove(forget.pos().pack());
		} else if (packet instanceof ClientboundRespawnPacket || packet instanceof ClientboundLoginPacket) {
			chunks.clear();
			worn.clear();
		}
	}

	private void changed(BlockPos position, Blob bytes) {
		changed(ChunkPos.pack(position.getX() >> 4, position.getZ() >> 4), bytes);
	}

	private void changed(long position, Blob bytes) {
		Chunk chunk = chunks.get(position);
		if (chunk != null) {
			chunk.changes.add(bytes);
			if (chunk.changes.size() > MAX_CHANGES) {
				worn.add(position);
			}
		}
	}

	/** The positions of chunks that should be replaced. For any thread; each is returned once. */
	List<Long> takeWorn(int limit) {
		List<Long> result = worn.stream().limit(limit).toList();
		result.forEach(worn::remove);
		return result;
	}

	/** Puts the present state of a chunk in place of all its changes, unless the client no longer has it. */
	void replace(ClientboundLevelChunkWithLightPacket packet, Blob bytes) {
		chunks.computeIfPresent(ChunkPos.pack(packet.x(), packet.z()), (position, old) -> new Chunk(bytes, new ArrayList<>()));
	}

	void addTo(List<Entry> snapshot) {
		for (Chunk chunk : chunks.values()) {
			snapshot.add(new Entry(Action.GAME_PACKET, chunk.sent));
			chunk.changes.forEach(change -> snapshot.add(new Entry(Action.GAME_PACKET, change)));
		}
	}
}
