package io.github.jukey17.replayrecorder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.world.BossEvent;

/** The boss bars that the client shows. A change of a bar that was never added would make the client fail. */
final class BossBars implements ClientboundBossEventPacket.Handler {
	private static final class Bar extends BossEvent {
		private Bar(UUID id, Component name, BossBarColor color, BossBarOverlay overlay) {
			super(id, name, color, overlay);
		}
	}

	private final Map<UUID, Bar> bars = new LinkedHashMap<>();
	private boolean known;

	/** Whether the packet can be recorded. */
	boolean track(ClientboundBossEventPacket packet) {
		known = false;
		packet.dispatch(this);
		return known;
	}

	List<Packet<?>> packets() {
		return bars.values().stream().<Packet<?>>map(ClientboundBossEventPacket::createAddPacket).toList();
	}

	void clear() {
		bars.clear();
	}

	@Override
	public void add(UUID id, Component name, float progress, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay, boolean darkenScreen, boolean playMusic, boolean createWorldFog) {
		Bar bar = new Bar(id, name, color, overlay);
		bar.setProgress(progress);
		bars.put(id, bar);
		updateProperties(id, darkenScreen, playMusic, createWorldFog);
	}

	@Override
	public void remove(UUID id) {
		known = bars.remove(id) != null;
	}

	@Override
	public void updateProgress(UUID id, float progress) {
		Bar bar = bars.get(id);
		known = bar != null;
		if (known) {
			bar.setProgress(progress);
		}
	}

	@Override
	public void updateName(UUID id, Component name) {
		Bar bar = bars.get(id);
		known = bar != null;
		if (known) {
			bar.setName(name);
		}
	}

	@Override
	public void updateStyle(UUID id, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay) {
		Bar bar = bars.get(id);
		known = bar != null;
		if (known) {
			bar.setColor(color);
			bar.setOverlay(overlay);
		}
	}

	@Override
	public void updateProperties(UUID id, boolean darkenScreen, boolean playMusic, boolean createWorldFog) {
		Bar bar = bars.get(id);
		known = bar != null;
		if (known) {
			bar.setDarkenScreen(darkenScreen);
			bar.setPlayBossMusic(playMusic);
			bar.setCreateWorldFog(createWorldFog);
		}
	}
}
