# Minecraft 26.3 + Fabric API (`0.165.0+26.3`) Verified API Reference

> Every signature below was verified directly via `javap` against the cached Minecraft `26.3` jar (unobfuscated, Mojang names), Fabric API `0.165.0+26.3`, and LWJGL `3.4.3` (SDL3). **Do not guess 1.20/1.21 APIs** — 26.3 has breaking renames in `Screen`, `GuiGraphicsExtractor`, input events, SDL3 mouse buttons, Fabric commands, and Fabric creative tabs.

---

## Critical Gotchas (Read First!)

1. **Text alpha check (`GuiGraphicsExtractor.text`):** If `ARGB.alpha(color) == 0`, `text(...)` returns immediately and **draws nothing**! Always pass full `0xAARRGGBB` (e.g. `0xFFFFFFFF`, never `0xFFFFFF`).
2. **Mouse buttons are 1-BASED (SDL3, NOT GLFW 0-based!):**
   - `InputConstants.MOUSE_BUTTON_LEFT == SDLMouse.SDL_BUTTON_LEFT == 1`
   - `InputConstants.MOUSE_BUTTON_MIDDLE == SDLMouse.SDL_BUTTON_MIDDLE == 2`
   - `InputConstants.MOUSE_BUTTON_RIGHT == SDLMouse.SDL_BUTTON_RIGHT == 3`
   - **Never hardcode `0` or `1`!** Always compare against `InputConstants.MOUSE_BUTTON_LEFT` / `MOUSE_BUTTON_RIGHT`.
3. **Keyboard keys are SDL3 Scancodes (no GLFW!):**
   - `InputConstants.KEY_*` equals `SDLScancode.SDL_SCANCODE_*` (e.g. `KEY_Z = 29`, `KEY_X = 27`, `KEY_K = 14`, `KEY_R = 21`, `KEY_ESCAPE = 41`, `KEY_SPACE = 44`, `KEY_RETURN = 40`, `KEY_UP = 82`, `KEY_DOWN = 81`, `KEY_F8 = 65`).
   - `KeyEvent.key()` is the **SDL Scancode** (`InputConstants.KEY_*`); `KeyEvent.keycode()` is the **SDL Keycode** (`InputConstants.KEYCODE_*`).
   - `Screen.keyPressed(KeyEvent)` is called for BOTH `InputConstants.PRESS (1)` AND `InputConstants.REPEAT (-1)`. Track held state per key and ignore repeats during osu! gameplay!
4. **Screen rendering method is `extractRenderState`, NOT `render`!**
   - Override `extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a)` (and optionally `extractBackground(...)`).
   - `Screen` constructor already populates `this.minecraft` and `this.font` (non-null before `init()`!). Never use `if (minecraft != null) rebuildWidgets()` as an initialization guard.
5. **Open screens via `mc.gui.setScreen(...)`, NOT `mc.setScreen(...)`!**
   - Current screen: `mc.gui.screen()`.
6. **Hide/show OS cursor via SDL3 (no GLFW):**
   - `org.lwjgl.sdl.SDLMouse.SDL_HideCursor()` / `SDL_ShowCursor()` / `SDL_CursorVisible()`. Always restore cursor in `removed()`, `onClose()`, pause, fail, and results transitions!
7. **Fabric API renames in `0.165.0+26.3`:**
   - Commands: `ClientCommands` (NOT `ClientCommandManager`).
   - Creative tabs: `CreativeModeTabEvents` (NOT `ItemGroupEvents`).
   - Keybinds: `KeyMappingHelper.registerKeyMapping(...)` (NOT `KeyBindingHelper.registerKeyBinding`).
   - Resource IDs: `net.minecraft.resources.Identifier` (NOT `ResourceLocation`).
8. **Block & Item `setId(...)` required before construction:**
   - `BlockBehaviour.Properties.of().setId(ResourceKey.create(Registries.BLOCK, id))`
   - `new Item.Properties().setId(ResourceKey.create(Registries.ITEM, id))` (add `.useBlockDescriptionPrefix()` for `BlockItem`).
9. **26.3 resource paths:**
   - Client item definitions are required: `assets/mcosu/items/<name>.json`.
   - Data folders are **singular**: `data/mcosu/recipe/*.json` and `data/mcosu/loot_table/blocks/*.json`.

---

## 1. `Screen`, Input Events, Widgets & SDL3

### `net.minecraft.client.gui.screens.Screen`
```java
public abstract class Screen extends AbstractContainerEventHandler implements Renderable {
    protected final Component title;
    protected final Minecraft minecraft; // ALREADY non-null in constructor!
    public int width;
    public int height;
    protected final Font font;           // ALREADY non-null in constructor!

    protected Screen(Component title);

    // Lifecycle
    protected void init();
    public void tick();
    public void added();
    public void removed();
    public void resize(int width, int height);
    protected void repositionElements();
    public void onClose();
    public boolean shouldCloseOnEsc();
    public boolean isPauseScreen();
    public boolean isInGameUi();

    // Rendering (REPLACES render / renderBackground)
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a);
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a);
    public void extractTransparentBackground(GuiGraphicsExtractor graphics);
    protected void extractBlurredBackground(GuiGraphicsExtractor graphics);

    // Widgets
    protected <T extends GuiEventListener & Renderable & NarratableEntry> T addRenderableWidget(T widget);
    protected <T extends Renderable> T addRenderableOnly(T renderable);
    protected <T extends GuiEventListener & NarratableEntry> T addWidget(T listener);
    protected void removeWidget(GuiEventListener listener);
    protected void clearWidgets();
    protected void rebuildWidgets();

    // Drag-and-drop (.osz / .osu support!)
    public void onFilesDrop(List<Path> paths);
    public Music getBackgroundMusic();
}
```

### Input Methods (inherited from `GuiEventListener` / `Screen`)
```java
// Keyboard (from GuiEventListener / Screen)
public boolean keyPressed(KeyEvent event);   // called on PRESS (1) and REPEAT (-1)!
public boolean keyReleased(KeyEvent event);  // called on RELEASE (0)
public boolean charTyped(CharacterEvent event);

// Mouse (from GuiEventListener)
public void mouseMoved(double x, double y);
public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick);
public boolean mouseReleased(MouseButtonEvent event);
public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY);
public boolean mouseScrolled(double x, double y, double scrollX, double scrollY);
```

### `KeyEvent`, `MouseButtonEvent`, `MouseButtonInfo`, `CharacterEvent`
Package: `net.minecraft.client.input`
```java
public record KeyEvent(int key, int keycode, int modifiers) implements InputWithModifiers {
    public int input();       // returns key (SDL scancode, matches InputConstants.KEY_*)
    public int shortcutKey(); // returns keycode (SDL keycode, matches InputConstants.KEYCODE_*)
    public int key();         // SDL scancode
    public int keycode();     // SDL keycode
    public int modifiers();   // InputConstants.MOD_*
    // Inherited from InputWithModifiers:
    // isEscape(), isConfirmation(), isSelection(), isUp(), isDown(), isLeft(), isRight(),
    // hasShiftDown(), hasControlDown(), hasAltDown()
}

public record MouseButtonInfo(int button, int modifiers) implements InputWithModifiers {
    public int button();    // 1=LEFT, 2=MIDDLE, 3=RIGHT (InputConstants.MOUSE_BUTTON_*)
    public int modifiers();
}

public record MouseButtonEvent(double x, double y, MouseButtonInfo buttonInfo) implements InputWithModifiers {
    public double x();      // GUI-scaled X
    public double y();      // GUI-scaled Y
    public int button();    // delegates to buttonInfo.button() -> 1=LEFT, 2=MIDDLE, 3=RIGHT
    public int modifiers();
}

public record CharacterEvent(int codepoint) {
    public String codepointAsString();
    public boolean isAllowedChatCharacter();
}
```

### `InputConstants`, `SDLScancode`, `SDLMouse`
```java
// com.mojang.blaze3d.platform.InputConstants
InputConstants.Type.KEYBOARD  // (NOT KEYSYM!)
InputConstants.Type.MOUSE

// Scancode constants (identical to org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_*):
InputConstants.KEY_K      = 14;   // Unbound in user's profile (O is bound to Friends!)
InputConstants.KEY_O      = 18;
InputConstants.KEY_R      = 21;
InputConstants.KEY_U      = 24;
InputConstants.KEY_X      = 27;
InputConstants.KEY_Z      = 29;
InputConstants.KEY_RETURN = 40;
InputConstants.KEY_ESCAPE = 41;
InputConstants.KEY_SPACE  = 44;
InputConstants.KEY_F8     = 65;
InputConstants.KEY_DOWN   = 81;
InputConstants.KEY_UP     = 82;

// Mouse button constants (identical to org.lwjgl.sdl.SDLMouse.SDL_BUTTON_*):
InputConstants.MOUSE_BUTTON_LEFT   = 1;
InputConstants.MOUSE_BUTTON_MIDDLE = 2;
InputConstants.MOUSE_BUTTON_RIGHT  = 3;

// Polling key state:
InputConstants.isKeyDown(int scancode);

// org.lwjgl.sdl.SDLMouse cursor visibility:
SDLMouse.SDL_HideCursor();
SDLMouse.SDL_ShowCursor();
SDLMouse.SDL_CursorVisible();
```

### `Button` (`net.minecraft.client.gui.components.Button`)
```java
Button btn = Button.builder(Component.literal("Play"), button -> { ... })
    .bounds(x, y, width, height) // or .pos(x, y).size(w, h)
    .tooltip(Tooltip.create(Component.literal("...")))
    .build();
addRenderableWidget(btn);
```

---

## 2. `GuiGraphicsExtractor`, `RenderPipelines`, Pose Stack & Text

### `net.minecraft.client.gui.GuiGraphicsExtractor`
```java
// Dimensions & 2D Transform Stack
int guiWidth();
int guiHeight();
org.joml.Matrix3x2fStack pose(); // pushMatrix(), popMatrix(), translate(float, float), scale(float, float), rotate(float), rotateAbout(float angleRad, float pivotX, float pivotY)

// Layering & Scissor
void nextStratum();
void blurBeforeThisStratum();
void enableScissor(int x0, int y0, int x1, int y1);
void disableScissor();

// Primitives (all colors are 0xAARRGGBB!)
void fill(int x0, int y0, int x1, int y1, int argb);
void fill(RenderPipeline pipeline, int x0, int y0, int x1, int y1, int argb);
void fillGradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb);
void horizontalLine(int x0, int x1, int y, int argb);
void verticalLine(int x, int y0, int y1, int argb);
void outline(int x, int y, int width, int height, int argb); // NOTE: width, height (NOT x1, y1!)

// Text (MUST have non-zero alpha byte, e.g. 0xFFFFFFFF! Alpha 0 draws nothing!)
void text(Font font, String str, int x, int y, int argb);                 // dropShadow = true
void text(Font font, String str, int x, int y, int argb, boolean dropShadow);
void text(Font font, Component text, int x, int y, int argb);             // dropShadow = true
void text(Font font, Component text, int x, int y, int argb, boolean dropShadow);
void centeredText(Font font, String str, int centerX, int y, int argb);
void centeredText(Font font, Component text, int centerX, int y, int argb);

// Texture Blitting (use RenderPipelines.GUI_TEXTURED for alpha-blended sprites!)
// 13-arg SCALED + COLOR-TINTED blit (primary method for osu! sprites):
void blit(
    RenderPipeline pipeline,     // RenderPipelines.GUI_TEXTURED
    Identifier texture,
    int x, int y,                // destination top-left
    float u, float v,            // source pixel offset (0, 0 for full texture)
    int width, int height,       // destination width/height on screen
    int srcWidth, int srcHeight, // source region size in texture pixels
    int textureWidth, int textureHeight, // full texture pixel dimensions
    int argbColor                // 0xAARRGGBB tint (-1 = opaque white)
);

// 11-arg 1:1 + COLOR-TINTED blit (srcWidth == width, srcHeight == height):
void blit(RenderPipeline pipeline, Identifier texture, int x, int y, float u, float v, int width, int height, int textureWidth, int textureHeight, int argbColor);

// 12-arg SCALED untinted blit (color = -1):
void blit(RenderPipeline pipeline, Identifier texture, int x, int y, float u, float v, int width, int height, int srcWidth, int srcHeight, int textureWidth, int textureHeight);

// 10-arg 1:1 untinted blit:
void blit(RenderPipeline pipeline, Identifier texture, int x, int y, float u, float v, int width, int height, int textureWidth, int textureHeight);

// 9-arg normalized UV untinted blit (uses RenderPipelines.GUI_TEXTURED):
void blit(Identifier texture, int x0, int y0, int x1, int y1, float u0, float u1, float v0, float v1);

// 10-arg direct GpuTextureView + GpuSampler untinted blit:
void blit(GpuTextureView view, GpuSampler sampler, int x0, int y0, int x1, int y1, float u0, float u1, float v0, float v1);
```

### `RenderPipelines` (`net.minecraft.client.renderer.RenderPipelines`)
- `RenderPipelines.GUI` — untextured solid/gradient quads
- `RenderPipelines.GUI_TEXTURED` — standard alpha-blended textured GUI quads (supports ARGB vertex color tint!)
- `RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA` — premultiplied alpha textured GUI quads

---

## 3. `DynamicTexture`, `NativeImage`, `TextureManager` & Linear Filtering

### `com.mojang.blaze3d.platform.NativeImage`
```java
public final class NativeImage implements AutoCloseable {
    public NativeImage(int width, int height, boolean useCallocZero); // RGBA format; pass true to zero-fill transparent!
    public NativeImage(NativeImage.Format format, int width, int height, boolean useCallocZero);
    public int getWidth();
    public int getHeight();
    public void setPixel(int x, int y, int argb);     // takes 0xAARRGGBB (internally calls ARGB.toABGR -> setPixelABGR)
    public void setPixelABGR(int x, int y, int abgr); // takes 0xAABBGGRR directly (slightly faster in hot loops)
    public int getPixel(int x, int y);
    public void fillRect(int x, int y, int w, int h, int abgr);
    public void close();
}
```

### `net.minecraft.client.renderer.texture.DynamicTexture` & Linear Filtering Tip
```java
public class DynamicTexture extends AbstractTexture {
    public DynamicTexture(Supplier<String> label, NativeImage image); // uploads immediately!
    public DynamicTexture(String label, int width, int height, boolean zero);
    public DynamicTexture(Supplier<String> label, int width, int height, boolean zero);
    public void upload();
    public NativeImage getPixels();
    public void setPixels(NativeImage pixels); // closes old NativeImage!
    public void close();
}
```
**Important (`FilterMode.LINEAR` for smooth anti-aliased osu! sprites):**
By default `DynamicTexture` sets `this.sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST)`.
Because `AbstractTexture.sampler` is `protected`, a 6-line subclass gives smooth bilinear filtering with clamp-to-edge (no wrap bleed):
```java
public final class SmoothDynamicTexture extends DynamicTexture {
    public SmoothDynamicTexture(String label, NativeImage image) {
        super(() -> label, image);
        this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
    }
}
```
Required imports: `com.mojang.blaze3d.systems.RenderSystem`, `com.mojang.renderpearl.api.textures.FilterMode`.

### `net.minecraft.client.renderer.texture.TextureManager`
```java
TextureManager tm = Minecraft.getInstance().getTextureManager();
Identifier id = Identifier.fromNamespaceAndPath("mcosu", "dynamic/hitcircle");
tm.register(id, dynamicTexture);
// Cleanup:
tm.release(id); // releases & closes texture!
```

---

## 4. `Minecraft`, `Gui`, `Window`, `MusicManager`, `Screenshot`, `Blaze3D`

```java
Minecraft mc = Minecraft.getInstance();
mc.gui.screen();                  // current Screen (or null)
mc.gui.setScreen(screen);         // open/close Screen (pass null to close)
mc.gui.overlay();
mc.gui.toastManager();
mc.gui.hud.isHidden();
mc.getTextureManager();
mc.gameDirectory;                 // java.io.File (use .toPath())
mc.getWindow();                   // com.mojang.blaze3d.platform.Window
mc.execute(Runnable);             // schedule on render/client thread
mc.getMusicManager().stopPlaying();
mc.font;                          // Font
mc.mouseHandler;                  // MouseHandler: getScaledXPos(window), getScaledYPos(window), isLeftPressed(), isRightPressed()
mc.gameRenderer.mainRenderTarget(); // RenderTarget for Screenshot.grab(...)

// Open folder in OS file explorer:
com.mojang.blaze3d.Blaze3D.openPath(Path path);

// Programmatic PNG screenshot (Oracle 2 visual verification):
net.minecraft.client.Screenshot.grab(
    mc.gameDirectory,          // File gameDir (writes into <gameDir>/screenshots/<name>)
    "osucraft_test.png",       // String filename
    mc.gameRenderer.mainRenderTarget(),
    1,                         // int downscaleFactor (1 = full res)
    component -> McOsuMod.LOGGER.info("Screenshot: {}", component.getString())
);
```

---

## 5. Fabric API (`0.165.0+26.3`): Keybinds, Ticks, Commands, Creative Tabs

### Keybinds (`fabric-key-mapping-api-v1`)
```java
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.resources.Identifier;

// KeyMapping constructor takes KeyMapping.Category (NOT String!):
KeyMapping.Category category = KeyMapping.Category.register(
    Identifier.fromNamespaceAndPath("mcosu", "main")
);
KeyMapping openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
    "key.mcosu.open",
    InputConstants.Type.KEYBOARD,
    InputConstants.KEY_K, // K is unbound in MC 26.3 (O is bound to Friends!)
    category
));
```

### Client Tick & Lifecycle (`fabric-lifecycle-events-v1`)
```java
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

ClientTickEvents.END_CLIENT_TICK.register(client -> {
    while (openKey.consumeClick()) { ... }
});
ClientLifecycleEvents.CLIENT_STOPPING.register(client -> { ... });
```

### Client Commands (`fabric-command-api-v2`)
```java
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands; // NOT ClientCommandManager!
import com.mojang.brigadier.arguments.StringArgumentType;

ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
    dispatcher.register(
        ClientCommands.literal("osu")
            .executes(ctx -> {
                ctx.getSource().getClient().execute(() -> ...);
                return 1;
            })
            .then(ClientCommands.literal("reload").executes(ctx -> { ... return 1; }))
            .then(ClientCommands.literal("play")
                .then(ClientCommands.argument("query", StringArgumentType.greedyString())
                    .executes(ctx -> { ... return 1; })))
    );
});
```

### Creative Tabs (`fabric-creative-tab-api-v1`)
```java
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents; // NOT ItemGroupEvents!
import net.minecraft.world.item.CreativeModeTabs;

CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(output -> {
    output.accept(OSU_ARCADE_BLOCK);
});
CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(output -> {
    output.accept(OSU_TABLET_ITEM);
});
```

---

## 6. Blocks, Items & Registration (MC 26.3)

```java
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

// Register Block (MUST call .setId(blockKey) on Properties!)
Identifier blockId = Identifier.fromNamespaceAndPath("mcosu", "osu_arcade");
ResourceKey<Block> blockKey = ResourceKey.create(Registries.BLOCK, blockId);
Block block = Registry.register(
    BuiltInRegistries.BLOCK,
    blockKey,
    new OsuArcadeBlock(BlockBehaviour.Properties.of().setId(blockKey).strength(2.0f).noOcclusion())
);

// Register BlockItem (MUST call .setId(itemKey) + .useBlockDescriptionPrefix()!)
ResourceKey<Item> blockItemKey = ResourceKey.create(Registries.ITEM, blockId);
Registry.register(
    BuiltInRegistries.ITEM,
    blockItemKey,
    new BlockItem(block, new Item.Properties().setId(blockItemKey).useBlockDescriptionPrefix())
);

// Register standalone Item
Identifier tabletId = Identifier.fromNamespaceAndPath("mcosu", "osu_tablet");
ResourceKey<Item> tabletKey = ResourceKey.create(Registries.ITEM, tabletId);
Item tablet = Registry.register(
    BuiltInRegistries.ITEM,
    tabletKey,
    new OsuTabletItem(new Item.Properties().setId(tabletKey).stacksTo(1))
);

// Block right-click override (in OsuArcadeBlock extends Block):
@Override
protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
    if (level.isClientSide()) { /* call client opener hook */ }
    return InteractionResult.SUCCESS;
}

// Item right-click override (in OsuTabletItem extends Item):
@Override
public InteractionResult use(Level level, Player player, InteractionHand hand) {
    if (level.isClientSide()) { /* call client opener hook */ }
    return InteractionResult.SUCCESS;
}
```

---

## 7. MC 26.3 Resource & Data JSON Schemas (Verified from Vanilla Jar)

- **Client Item Definition (REQUIRED in 26.3!):**
  - `assets/mcosu/items/osu_arcade.json`:
    ```json
    { "model": { "type": "minecraft:model", "model": "mcosu:block/osu_arcade" } }
    ```
  - `assets/mcosu/items/osu_tablet.json`:
    ```json
    { "model": { "type": "minecraft:model", "model": "mcosu:item/osu_tablet" } }
    ```
- **Blockstate (`assets/mcosu/blockstates/osu_arcade.json`):**
  ```json
  { "variants": { "": { "model": "mcosu:block/osu_arcade" } } }
  ```
- **Block Model (`assets/mcosu/models/block/osu_arcade.json`):**
  ```json
  { "parent": "minecraft:block/cube_top", "textures": { "side": "mcosu:block/osu_arcade_side", "top": "mcosu:block/osu_arcade_top" } }
  ```
- **Item Model (`assets/mcosu/models/item/osu_tablet.json`):**
  ```json
  { "parent": "minecraft:item/generated", "textures": { "layer0": "mcosu:item/osu_tablet" } }
  ```
- **Recipe (`data/mcosu/recipe/<name>.json` — singular `recipe/`!):**
  ```json
  {
    "type": "minecraft:crafting_shaped",
    "pattern": ["###", "#X#", "###"],
    "key": { "#": "#minecraft:planks", "X": "minecraft:diamond" },
    "result": { "id": "mcosu:osu_arcade" }
  }
  ```
  (Note: `"key"` values are plain item/tag strings, NOT `{"item": ...}`!)
- **Block Loot Table (`data/mcosu/loot_table/blocks/osu_arcade.json` — singular `loot_table/`!):**
  ```json
  {
    "type": "minecraft:block",
    "pools": [
      {
        "condition": { "type": "minecraft:survives_explosion" },
        "entries": [{ "type": "minecraft:item", "name": "mcosu:osu_arcade" }],
        "rolls": 1
      }
    ],
    "random_sequence": "mcosu:blocks/osu_arcade"
  }
  ```

---

## 8. Bundled LWJGL Libraries (Verified in 26.3 Cache)

MC 26.3 ships LWJGL `3.4.3`:
- `lwjgl-sdl-3.4.3.jar` (`org.lwjgl.sdl.SDLMouse`, `SDLScancode`, `SDLDialog`, etc.) — **no GLFW, no tinyfd**
- `lwjgl-stb-3.4.3.jar` (`org.lwjgl.stb.STBVorbis` — **`stb_vorbis_decode_memory(ByteBuffer, IntBuffer channels, IntBuffer sampleRate)`** available out-of-the-box for OGG Vorbis!)
- `lwjgl-openal-3.4.3.jar`, `lwjgl-opengl-3.4.3.jar`, `lwjgl-vulkan-3.4.3.jar`, `lwjgl-freetype-3.4.3-mojang-2.15.0.jar`, `lwjgl-shaderc-3.4.3.jar`, `lwjgl-spvc-3.4.3.jar`, `lwjgl-jemalloc-3.4.3.jar`, `lwjgl-vma-3.4.3.jar`
