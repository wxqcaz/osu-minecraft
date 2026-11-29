package com.mcosu;

import com.mcosu.client.OsuClientRuntime;
import com.mcosu.mc.OsuClientCommands;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

public class McOsuClientMod implements ClientModInitializer {
	private static KeyMapping openOsuKey;
	private static volatile boolean runtimeInitialized = false;
	private static final Queue<Runnable> NEXT_TICK_TASKS = new ConcurrentLinkedQueue<>();

	public static void ensureInitialized(Minecraft client) {
		if (!runtimeInitialized && client != null) {
			synchronized (McOsuClientMod.class) {
				if (!runtimeInitialized) {
					OsuClientRuntime.init(client.gameDirectory.toPath());
					runtimeInitialized = true;
				}
			}
		}
	}

	/**
	 * Schedules a runnable for the next client tick (useful after closing ChatScreen via `/osu` commands).
	 */
	public static void runNextTick(Runnable task) {
		if (task != null) {
			NEXT_TICK_TASKS.add(task);
		}
	}

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(
			Identifier.fromNamespaceAndPath(McOsuMod.MOD_ID, "main")
		);
		openOsuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
			"key.mcosu.open",
			InputConstants.Type.KEYBOARD,
			InputConstants.KEY_K,
			category
		));

		McOsuMod.openOsuScreenHook = () -> {
			Minecraft client = Minecraft.getInstance();
			ensureInitialized(client);
			OsuClientRuntime.openSongSelect();
		};

		ClientLifecycleEvents.CLIENT_STARTED.register(McOsuClientMod::ensureInitialized);

		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			NEXT_TICK_TASKS.clear();
			if (runtimeInitialized) {
				OsuClientRuntime.shutdown();
				runtimeInitialized = false;
			}
		});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			ensureInitialized(client);
			Runnable task;
			while ((task = NEXT_TICK_TASKS.poll()) != null) {
				task.run();
			}
			while (openOsuKey.consumeClick()) {
				OsuClientRuntime.openSongSelect();
			}
			OsuClientRuntime.onClientTick(client);
		});

		OsuClientCommands.register();
		McOsuMod.LOGGER.info("MC osu! client initialized (keybind: K, command: /osu)");
	}
}
