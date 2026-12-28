package io.github.jukey17.replayrecorder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** Which entities of a level moved during the last tick. On the main thread only. */
final class Movements {
	private record Position(double x, double y, double z, float yRot, float xRot, float headRot, boolean onGround) {
		private static Position of(Entity entity) {
			return new Position(entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity.getXRot(), entity.getYHeadRot(), entity.onGround());
		}

		private void write(FriendlyByteBuf buffer) {
			buffer.writeDouble(x);
			buffer.writeDouble(y);
			buffer.writeDouble(z);
			buffer.writeFloat(yRot);
			buffer.writeFloat(xRot);
			buffer.writeFloat(headRot);
			buffer.writeBoolean(onGround);
		}
	}

	private Map<Integer, Position> positions = new HashMap<>();
	private final List<Entity> moved = new ArrayList<>();

	void update(ServerLevel level) {
		Map<Integer, Position> before = positions;
		positions = new HashMap<>(before.size() * 2);
		moved.clear();
		for (Entity entity : level.getAllEntities()) {
			Position position = Position.of(entity);
			positions.put(entity.getId(), position);
			if (!position.equals(before.get(entity.getId()))) {
				moved.add(entity);
			}
		}
	}

	/** The payload of Action.MOVE_ENTITIES: the player and whatever they see that has moved. */
	static byte[] payload(ServerPlayer player, Movements movements) {
		Predicate<Entity> seen = entity -> entity != player && World.sees(player, entity);
		List<Entity> entities = new ArrayList<>();
		entities.add(player);
		movements.moved.stream().filter(seen).forEach(entities::add);
		return Packets.bytes(bytes -> {
			FriendlyByteBuf buffer = new FriendlyByteBuf(bytes);
			// The number of levels.
			buffer.writeVarInt(1);
			buffer.writeResourceKey(player.level().dimension());
			buffer.writeVarInt(entities.size());
			for (Entity entity : entities) {
				buffer.writeVarInt(entity.getId());
				Position.of(entity).write(buffer);
			}
		});
	}
}
