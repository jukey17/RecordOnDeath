package io.github.jukey17.recordondeath.video;

import com.moulberry.flashback.FilePlayerSkin;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SkinTextureDownloader;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A skin saved by skins.py, put in place of the player's skin.
 *
 * <p>Flashback's {@link FilePlayerSkin} guesses the arm width from the pixels and has no cape. This
 * one keeps the model recorded with the skin and adds the cape. The images go through the game's
 * own loader, which reads a file that exists instead of downloading it, and converts 64x32 skins
 * like a downloaded skin. Until the textures are loaded, and for an image that cannot be read, the
 * player's default skin is shown.
 */
final class RecordedSkin extends FilePlayerSkin {
	private static final Logger LOGGER = LoggerFactory.getLogger("record-on-death-video");

	private final transient UUID uuid;
	private final transient PlayerModelType model;
	private final transient CompletableFuture<ClientAsset.Texture> body;
	private final transient CompletableFuture<ClientAsset.Texture> cape;
	private transient PlayerSkin resolved;

	RecordedSkin(UUID uuid, Path skin, PlayerModelType model, Path cape) {
		super(skin.toString());
		this.uuid = uuid;
		this.model = model;
		Minecraft minecraft = Minecraft.getInstance();
		SkinTextureDownloader loader = new SkinTextureDownloader(Proxy.NO_PROXY, minecraft.getTextureManager(), minecraft);
		this.body = load(loader, uuid, "skin", skin, true);
		this.cape = cape == null ? null : load(loader, uuid, "cape", cape, false);
	}

	private static CompletableFuture<ClientAsset.Texture> load(SkinTextureDownloader loader, UUID uuid, String kind, Path file, boolean legacy) {
		if (!Files.isRegularFile(file)) {
			// The loader would download a missing file; the container has no network anyway.
			return CompletableFuture.failedFuture(new java.io.FileNotFoundException(file.toString()));
		}
		Identifier id = Identifier.fromNamespaceAndPath("record-on-death-video", kind + "/" + uuid);
		return loader.downloadAndRegisterSkin(id, file, file.getFileName().toString(), legacy);
	}

	@Override
	public PlayerSkin getSkin() {
		if (resolved != null) {
			return resolved;
		}
		if (!body.isDone() || (cape != null && !cape.isDone())) {
			return DefaultPlayerSkin.get(uuid);
		}
		if (body.isCompletedExceptionally()) {
			LOGGER.warn("skin of {} not loaded; using the default skin", uuid, body.exceptionNow());
			resolved = DefaultPlayerSkin.get(uuid);
			return resolved;
		}
		ClientAsset.Texture capeTexture = null;
		if (cape != null) {
			if (cape.isCompletedExceptionally()) {
				LOGGER.warn("cape of {} not loaded; showing no cape", uuid, cape.exceptionNow());
			} else {
				capeTexture = cape.join();
			}
		}
		// The elytra uses the cape's texture, as for a player whose cape was downloaded.
		resolved = PlayerSkin.insecure(body.join(), capeTexture, capeTexture, model);
		LOGGER.info("skin of {} loaded ({}, cape {})", uuid, model, capeTexture != null);
		return resolved;
	}
}
