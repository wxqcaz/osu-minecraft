package com.mcosu.mc;

import com.mcosu.McOsuClientMod;
import com.mcosu.McOsuMod;
import com.mcosu.client.OsuClientRuntime;
import com.mojang.blaze3d.Blaze3D;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Registers client-side {@code /osu} commands:
 * <ul>
 *   <li>{@code /osu} — open Song Select screen</li>
 *   <li>{@code /osu play <query>} — play first matching beatmap</li>
 *   <li>{@code /osu reload} — rescan beatmaps and skins</li>
 *   <li>{@code /osu folder} — open {@code <gameDir>/osu_beatmaps/} in the OS file explorer</li>
 *   <li>{@code /osu skins} — open {@code <gameDir>/osu_skins/} in the OS file explorer</li>
 * </ul>
 */
public final class OsuClientCommands {
	private OsuClientCommands() {}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(
				ClientCommands.literal("osu")
					.executes(ctx -> {
						Minecraft client = ctx.getSource().getClient();
						McOsuClientMod.ensureInitialized(client);
						// Defer to next client tick so closing ChatScreen does not immediately clobber our screen.
						McOsuClientMod.runNextTick(OsuClientRuntime::openSongSelect);
						return 1;
					})
					.then(ClientCommands.literal("play")
						.then(ClientCommands.argument("query", StringArgumentType.greedyString())
							.executes(ctx -> {
								FabricClientCommandSource source = ctx.getSource();
								Minecraft client = source.getClient();
								String query = StringArgumentType.getString(ctx, "query");
								McOsuClientMod.ensureInitialized(client);
								McOsuClientMod.runNextTick(() -> {
									if (!OsuClientRuntime.playMatching(query)) {
										source.sendError(Component.literal(
											"MC osu!: no beatmap matching \"" + query + "\". Use /osu to browse."
										));
									}
								});
								return 1;
							})
						)
					)
					.then(ClientCommands.literal("reload")
						.executes(ctx -> {
							FabricClientCommandSource source = ctx.getSource();
							McOsuClientMod.ensureInitialized(source.getClient());
							int count = OsuClientRuntime.reloadLibrary();
							source.sendFeedback(Component.literal(
								"MC osu!: reloaded skins & " + count + " beatmap(s)."
							));
							return 1;
						})
					)
					.then(ClientCommands.literal("folder")
						.executes(ctx -> {
							FabricClientCommandSource source = ctx.getSource();
							McOsuClientMod.ensureInitialized(source.getClient());
							Path dir = OsuClientRuntime.getBeatmapsDir();
							try {
								Files.createDirectories(dir);
								Blaze3D.openPath(dir);
								source.sendFeedback(Component.literal(
									"MC osu!: opened beatmaps folder: " + dir.toAbsolutePath()
								));
							} catch (IOException e) {
								McOsuMod.LOGGER.warn("Failed to open osu_beatmaps folder {}", dir, e);
								source.sendError(Component.literal(
									"MC osu!: failed to create/open beatmaps folder: " + e.getMessage()
								));
								return 0;
							}
							return 1;
						})
					)
					.then(ClientCommands.literal("skins")
						.executes(ctx -> {
							FabricClientCommandSource source = ctx.getSource();
							McOsuClientMod.ensureInitialized(source.getClient());
							Path dir = OsuClientRuntime.getSkinsDir();
							try {
								Files.createDirectories(dir);
								Blaze3D.openPath(dir);
								source.sendFeedback(Component.literal(
									"MC osu!: opened skins folder: " + dir.toAbsolutePath()
								));
							} catch (IOException e) {
								McOsuMod.LOGGER.warn("Failed to open osu_skins folder {}", dir, e);
								source.sendError(Component.literal(
									"MC osu!: failed to create/open skins folder: " + e.getMessage()
								));
								return 0;
							}
							return 1;
						})
					)
			);
		});
	}
}
