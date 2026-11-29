package com.mcosu;

import com.mcosu.mc.OsuArcadeBlock;
import com.mcosu.mc.OsuTabletItem;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class McOsuMod implements ModInitializer {
	public static final String MOD_ID = "mcosu";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	/**
	 * Server-safe hook wired by {@link McOsuClientMod} on the client to open the osu! Song Select screen.
	 * Common block/item code invokes this only when {@code level.isClientSide()} without referencing client classes.
	 */
	public static volatile Runnable openOsuScreenHook = () -> {};

	public static final Identifier OSU_ARCADE_ID = Identifier.fromNamespaceAndPath(MOD_ID, "osu_arcade");
	public static final Identifier OSU_TABLET_ID = Identifier.fromNamespaceAndPath(MOD_ID, "osu_tablet");

	public static final ResourceKey<Block> OSU_ARCADE_BLOCK_KEY = ResourceKey.create(Registries.BLOCK, OSU_ARCADE_ID);
	public static final ResourceKey<Item> OSU_ARCADE_ITEM_KEY = ResourceKey.create(Registries.ITEM, OSU_ARCADE_ID);
	public static final ResourceKey<Item> OSU_TABLET_ITEM_KEY = ResourceKey.create(Registries.ITEM, OSU_TABLET_ID);

	public static final Block OSU_ARCADE_BLOCK = Registry.register(
		BuiltInRegistries.BLOCK,
		OSU_ARCADE_BLOCK_KEY,
		new OsuArcadeBlock(
			BlockBehaviour.Properties.of()
				.setId(OSU_ARCADE_BLOCK_KEY)
				.strength(2.5f, 6.0f)
				.sound(SoundType.METAL)
				.lightLevel(state -> 10)
		)
	);

	public static final Item OSU_ARCADE_ITEM = Registry.register(
		BuiltInRegistries.ITEM,
		OSU_ARCADE_ITEM_KEY,
		new BlockItem(
			OSU_ARCADE_BLOCK,
			new Item.Properties()
				.setId(OSU_ARCADE_ITEM_KEY)
				.useBlockDescriptionPrefix()
		)
	);

	public static final Item OSU_TABLET_ITEM = Registry.register(
		BuiltInRegistries.ITEM,
		OSU_TABLET_ITEM_KEY,
		new OsuTabletItem(
			new Item.Properties()
				.setId(OSU_TABLET_ITEM_KEY)
				.stacksTo(1)
		)
	);

	@Override
	public void onInitialize() {
		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(output -> {
			output.accept(OSU_ARCADE_BLOCK);
		});
		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(output -> {
			output.accept(OSU_TABLET_ITEM);
		});
		LOGGER.info("MC osu! ({}) initialized — registered osu_arcade block & osu_tablet item", MOD_ID);
	}
}
