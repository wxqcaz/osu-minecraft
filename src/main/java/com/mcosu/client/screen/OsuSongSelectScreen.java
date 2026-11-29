package com.mcosu.client.screen;

import com.mcosu.McOsuMod;
import com.mcosu.audio.api.OsuAudioEngine;
import com.mcosu.client.OsuClientRuntime;
import com.mcosu.client.render.OsuSkin;
import com.mcosu.client.render.OsuTextureAtlas;
import com.mcosu.client.render.UiDrawHelper;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.ScoreRecord;
import com.mcosu.core.parser.BeatmapLibrary;
import com.mcosu.core.parser.BeatmapSetGroup;
import com.mcosu.core.parser.BeatmapSortMode;
import com.mcosu.core.skin.SkinDescriptor;
import com.mcosu.core.storage.OsuConfig;
import com.mcosu.core.storage.ScoreStore;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Authentic osu! Song Select screen with collapsible beatmapset grouping, all 8 original osu!
 * sort modes (with Asc/Desc toggle & floating dropdown), safe beatmap/mapset deletion (right-click,
 * Delete key, bottom Delete button + confirmation modal), full UI skinning, dimmed backgrounds,
 * top-5 Local Leaderboard, live search, BPM-pulsing Play cookie, Mods / Skin Picker / Options
 * drawers, and drag-and-drop import for both .osz/.osu beatmaps and .osk skins.
 */
public final class OsuSongSelectScreen extends Screen {
    public enum DrawerMode {
        NONE, MODS, SKINS, OPTIONS
    }

    private sealed interface CarouselRow permits SetHeaderRow, DiffChildRow {
        int rowHeight(boolean compact);
    }

    private record SetHeaderRow(BeatmapSetGroup group, boolean expanded, boolean hasVideo, int matchDiffCount) implements CarouselRow {
        @Override
        public int rowHeight(boolean compact) {
            return compact ? 34 : 38;
        }
    }

    private record DiffChildRow(BeatmapSetGroup group, BeatmapSummary difficulty) implements CarouselRow {
        @Override
        public int rowHeight(boolean compact) {
            return compact ? 27 : 30;
        }
    }

    private record DeleteTarget(BeatmapSetGroup group, BeatmapSummary difficulty, boolean canDeleteDiffOnly) {}

    private static final Mod[] DISPLAY_MODS = {
        Mod.NO_FAIL, Mod.EASY, Mod.HALF_TIME, Mod.HARD_ROCK, Mod.DOUBLE_TIME, Mod.AUTO
    };
    private static final BeatmapSortMode[] ALL_SORT_MODES = BeatmapSortMode.values();

    private static final int OPT_SLIDER_NONE = -1;
    private static final int OPT_SLIDER_MASTER = 0;
    private static final int OPT_SLIDER_MUSIC = 1;
    private static final int OPT_SLIDER_SFX = 2;
    private static final int OPT_SLIDER_DIM = 3;

    private List<BeatmapSetGroup> allGroups = List.of();
    private List<CarouselRow> visibleRows = List.of();
    private String expandedSetId = null;
    private BeatmapSetGroup selectedGroup = null;
    private BeatmapSummary selectedBeatmap = null;

    private BeatmapSortMode sortMode = BeatmapSortMode.DIFFICULTY;
    private boolean sortAscending = true;
    private boolean sortDropdownOpen = false;
    private DeleteTarget pendingDelete = null;

    private double scrollOffset = 0.0;
    private double targetScrollOffset = 0.0;

    private String searchQuery = "";
    private boolean searchFocused = false;
    private DrawerMode activeDrawer = DrawerMode.NONE;
    private double skinScrollOffset = 0.0;

    private long lastRowClickMs = 0L;
    private String lastClickedKey = null;

    private final AtomicInteger previewToken = new AtomicInteger(0);
    private String previewingBeatmapId = null;

    private int activeOptionSlider = OPT_SLIDER_NONE;
    private boolean configDirty = false;
    private boolean initializedOnce = false;

    private String toastMessage = null;
    private long toastExpireMs = 0L;
    private int toastBorderColor = 0xFF55DDFF;

    // Main layout rectangles
    private int topBarH, bottomBarH;
    private int leftX, leftY, leftW, leftH;
    private int sortBarX, sortBarY, sortBarW, sortBarH;
    private int listX, listY, listW, listH;
    private int rowGap;

    private final int[] searchRect = new int[4];
    private final int[] searchClearRect = new int[4];
    private final int[] sortModeBtnRect = new int[4];
    private final int[] sortDirBtnRect = new int[4];
    private final int[] sortDropdownRect = new int[4];

    private final int[] backBtnRect = new int[4];
    private final int[] modsBtnRect = new int[4];
    private final int[] randomBtnRect = new int[4];
    private final int[] skinsBtnRect = new int[4];
    private final int[] optionsBtnRect = new int[4];
    private final int[] deleteBtnRect = new int[4];
    private float playCookieCx, playCookieCy, playCookieRadius;

    // Delete confirmation modal rectangles
    private final int[] delModalRect = new int[4];
    private final int[] delSetBtnRect = new int[4];
    private final int[] delDiffBtnRect = new int[4];
    private final int[] delCancelBtnRect = new int[4];

    // Active drawer modal geometry
    private final int[] drawerRect = new int[4];
    private final int[][] modTileRects = new int[DISPLAY_MODS.length][4];
    private final int[] modResetRect = new int[4];
    private final int[] drawerCloseRect = new int[4];

    // Skin drawer interactive rects
    private final int[] skinListViewport = new int[4];
    private final int[] skinFolderBtnRect = new int[4];
    private final int[] skinReloadBtnRect = new int[4];

    // Options drawer interactive rects
    private final int[][] optSliderRects = new int[4][4];
    private final int[] optOffsetMinusRect = new int[4];
    private final int[] optOffsetPlusRect = new int[4];
    private final int[] optToggleErrorBarRect = new int[4];
    private final int[] optToggleKeyOverlayRect = new int[4];
    private final int[] optToggleMouseRect = new int[4];
    private final int[] optToggleBorderRect = new int[4];
    private final int[] optToggleVideoRect = new int[4];
    private final int[] optRestoreBuiltinsRect = new int[4];
    private final int[] optBeatmapFolderRect = new int[4];
    private final int[] optBeatmapReloadRect = new int[4];

    public OsuSongSelectScreen() {
        super(Component.literal("MC osu! - Song Select"));
    }

    @Override
    protected void init() {
        OsuClientRuntime.stopMcMusic();
        OsuClientRuntime.ensureOsCursorVisible();
        computeLayout();

        if (!initializedOnce) {
            initializedOnce = true;
            OsuConfig cfg = OsuClientRuntime.getConfig();
            this.sortMode = BeatmapSortMode.fromNameOrDefault(cfg.beatmapSortMode, BeatmapSortMode.DIFFICULTY);
            this.sortAscending = cfg.beatmapSortAscending;
            refreshBeatmapGroups(OsuClientRuntime.getLastSelectedBeatmapId(), true);
        } else {
            clampScroll();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void tick() {
        OsuClientRuntime.stopMcMusic();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        // Rendered inside extractRenderState
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        if (!OsuClientRuntime.isInitialized()) {
            return;
        }
        computeLayout();
        scrollOffset += (targetScrollOffset - scrollOffset) * 0.30;
        if (Math.abs(targetScrollOffset - scrollOffset) < 0.25) {
            scrollOffset = targetScrollOffset;
        }

        OsuSkin skin = OsuClientRuntime.getActiveSkin();
        BeatmapSummary selected = selectedBeatmap;

        renderBackdrop(g, selected, skin);
        renderTopHeader(g, selected, skin, mouseX, mouseY);
        renderLeftLeaderboardPanel(g, selected, skin);
        renderSortBar(g, mouseX, mouseY);
        renderBeatmapCarousel(g, skin, mouseX, mouseY);
        renderBottomBar(g, selected, skin, mouseX, mouseY);

        if (activeDrawer != DrawerMode.NONE) {
            renderActiveDrawer(g, skin, mouseX, mouseY);
        }

        if (sortDropdownOpen && activeDrawer == DrawerMode.NONE && pendingDelete == null) {
            renderSortDropdown(g, mouseX, mouseY);
        }

        if (pendingDelete != null) {
            renderDeleteModal(g, mouseX, mouseY);
        }

        renderToast(g);
    }

    private void computeLayout() {
        boolean compact = this.height < 275;
        boolean narrow = this.width < 490;
        topBarH = compact ? 38 : 44;
        bottomBarH = compact ? 28 : 32;

        int marginX = compact ? 6 : 8;
        int gapY = compact ? 4 : 6;

        leftX = marginX;
        leftY = topBarH + gapY;
        leftW = Math.clamp((int) (this.width * 0.40), 170, 250);
        leftH = Math.max(80, this.height - bottomBarH - gapY - leftY);

        // Sort Bar positioned cleanly right above the beatmap carousel
        sortBarX = leftX + leftW + (compact ? 8 : 12);
        sortBarY = leftY;
        sortBarW = Math.max(145, this.width - sortBarX - marginX);
        sortBarH = 18;

        int dirW = 22;
        int modeW = Math.clamp(sortBarW - 90, 96, 134);
        sortDirBtnRect[0] = sortBarX + sortBarW - dirW - 2;
        sortDirBtnRect[1] = sortBarY + 1;
        sortDirBtnRect[2] = dirW;
        sortDirBtnRect[3] = sortBarH - 2;

        sortModeBtnRect[0] = sortDirBtnRect[0] - modeW - 3;
        sortModeBtnRect[1] = sortBarY + 1;
        sortModeBtnRect[2] = modeW;
        sortModeBtnRect[3] = sortBarH - 2;

        int ddW = Math.max(modeW + dirW + 3, 132);
        int ddH = ALL_SORT_MODES.length * 16 + 8;
        sortDropdownRect[0] = Math.min(sortModeBtnRect[0], this.width - ddW - marginX);
        sortDropdownRect[1] = sortBarY + sortBarH + 2;
        sortDropdownRect[2] = ddW;
        sortDropdownRect[3] = ddH;

        listX = sortBarX;
        listY = sortBarY + sortBarH + 4;
        listW = sortBarW;
        listH = Math.max(60, this.height - bottomBarH - gapY - listY);
        rowGap = compact ? 3 : 4;

        // Top-right Search bar
        int swBox = Math.clamp((int) (this.width * 0.25), 110, 170);
        searchRect[0] = this.width - swBox - marginX;
        searchRect[1] = compact ? 4 : 6;
        searchRect[2] = swBox;
        searchRect[3] = 16;

        searchClearRect[0] = searchRect[0] + searchRect[2] - 14;
        searchClearRect[1] = searchRect[1] + 1;
        searchClearRect[2] = 13;
        searchClearRect[3] = 14;

        // Bottom bar action buttons (Back | Mods | Random | Skins | Options | Delete  ...  [PLAY! cookie])
        int btnY = this.height - bottomBarH + (compact ? 4 : 5);
        int btnH = bottomBarH - (compact ? 8 : 10);
        backBtnRect[0] = marginX;
        backBtnRect[1] = btnY;
        backBtnRect[2] = narrow ? 44 : 52;
        backBtnRect[3] = btnH;

        int centerGap = narrow ? 3 : 5;
        int modsW = narrow ? 48 : 62;
        int randW = narrow ? 48 : 70;
        int skinsW = narrow ? 40 : 48;
        int optW = narrow ? 44 : 54;
        int delW = narrow ? 40 : 48;
        int centerStart = backBtnRect[0] + backBtnRect[2] + (narrow ? 5 : 8);

        modsBtnRect[0] = centerStart; modsBtnRect[1] = btnY; modsBtnRect[2] = modsW; modsBtnRect[3] = btnH;
        randomBtnRect[0] = modsBtnRect[0] + modsW + centerGap; randomBtnRect[1] = btnY; randomBtnRect[2] = randW; randomBtnRect[3] = btnH;
        skinsBtnRect[0] = randomBtnRect[0] + randW + centerGap; skinsBtnRect[1] = btnY; skinsBtnRect[2] = skinsW; skinsBtnRect[3] = btnH;
        optionsBtnRect[0] = skinsBtnRect[0] + skinsW + centerGap; optionsBtnRect[1] = btnY; optionsBtnRect[2] = optW; optionsBtnRect[3] = btnH;
        deleteBtnRect[0] = optionsBtnRect[0] + optW + centerGap; deleteBtnRect[1] = btnY; deleteBtnRect[2] = delW; deleteBtnRect[3] = btnH;

        playCookieRadius = compact ? 22.0f : 26.0f;
        playCookieCx = this.width - playCookieRadius - 8.0f;
        playCookieCy = this.height - playCookieRadius - 4.0f;

        // Delete confirmation modal
        int dmW = Math.clamp((int) (this.width * 0.56), 240, 340);
        boolean showDiffBtn = pendingDelete != null && pendingDelete.canDeleteDiffOnly();
        int dmH = showDiffBtn ? 138 : 114;
        delModalRect[0] = (this.width - dmW) / 2;
        delModalRect[1] = (this.height - dmH) / 2;
        delModalRect[2] = dmW;
        delModalRect[3] = dmH;

        int delBtnH = 22;
        int delBtnGap = 8;
        int delCancelY = delModalRect[1] + delModalRect[3] - delBtnH - 10;
        if (showDiffBtn) {
            int halfW = (dmW - 24 - delBtnGap) / 2;
            int topRowY = delCancelY - delBtnH - 6;
            delSetBtnRect[0] = delModalRect[0] + 12;
            delSetBtnRect[1] = topRowY;
            delSetBtnRect[2] = halfW;
            delSetBtnRect[3] = delBtnH;

            delDiffBtnRect[0] = delSetBtnRect[0] + halfW + delBtnGap;
            delDiffBtnRect[1] = topRowY;
            delDiffBtnRect[2] = halfW;
            delDiffBtnRect[3] = delBtnH;

            delCancelBtnRect[0] = delModalRect[0] + 12;
            delCancelBtnRect[1] = delCancelY;
            delCancelBtnRect[2] = dmW - 24;
            delCancelBtnRect[3] = delBtnH;
        } else {
            int halfW = (dmW - 24 - delBtnGap) / 2;
            delSetBtnRect[0] = delModalRect[0] + 12;
            delSetBtnRect[1] = delCancelY;
            delSetBtnRect[2] = halfW;
            delSetBtnRect[3] = delBtnH;

            delCancelBtnRect[0] = delSetBtnRect[0] + halfW + delBtnGap;
            delCancelBtnRect[1] = delCancelY;
            delCancelBtnRect[2] = halfW;
            delCancelBtnRect[3] = delBtnH;

            delDiffBtnRect[0] = 0; delDiffBtnRect[1] = 0; delDiffBtnRect[2] = 0; delDiffBtnRect[3] = 0;
        }

        // Centered modal drawer geometry
        int dw = Math.clamp((int) (this.width * 0.70), 285, 430);
        int dh = Math.clamp((int) (this.height * 0.76), 192, 260);
        drawerRect[0] = (this.width - dw) / 2;
        drawerRect[1] = Math.max(topBarH + 3, (this.height - bottomBarH - dh + topBarH) / 2);
        drawerRect[2] = dw;
        drawerRect[3] = Math.min(dh, this.height - bottomBarH - drawerRect[1] - 3);

        int footerBtnH = 20;
        int footerBtnY = drawerRect[1] + drawerRect[3] - footerBtnH - 6;
        drawerCloseRect[0] = drawerRect[0] + drawerRect[2] - 64;
        drawerCloseRect[1] = footerBtnY;
        drawerCloseRect[2] = 56;
        drawerCloseRect[3] = footerBtnH;

        // Mods drawer 2x3 grid
        int mPadX = 12;
        int mGap = 8;
        int tileW = (drawerRect[2] - mPadX * 2 - mGap * 2) / 3;
        int tileH = Math.max(38, (drawerRect[3] - 74) / 2);
        int mStartY = drawerRect[1] + 32;
        for (int i = 0; i < DISPLAY_MODS.length; i++) {
            int col = i % 3;
            int row = i / 3;
            modTileRects[i][0] = drawerRect[0] + mPadX + col * (tileW + mGap);
            modTileRects[i][1] = mStartY + row * (tileH + mGap);
            modTileRects[i][2] = tileW;
            modTileRects[i][3] = tileH;
        }
        modResetRect[0] = drawerRect[0] + 10;
        modResetRect[1] = footerBtnY;
        modResetRect[2] = 76;
        modResetRect[3] = footerBtnH;

        // Skins drawer
        skinListViewport[0] = drawerRect[0] + 10;
        skinListViewport[1] = drawerRect[1] + 28;
        skinListViewport[2] = drawerRect[2] - 20;
        skinListViewport[3] = Math.max(60, footerBtnY - skinListViewport[1] - 7);

        skinFolderBtnRect[0] = drawerRect[0] + 10;
        skinFolderBtnRect[1] = footerBtnY;
        skinFolderBtnRect[2] = 104;
        skinFolderBtnRect[3] = footerBtnH;

        skinReloadBtnRect[0] = skinFolderBtnRect[0] + skinFolderBtnRect[2] + 6;
        skinReloadBtnRect[1] = footerBtnY;
        skinReloadBtnRect[2] = 78;
        skinReloadBtnRect[3] = footerBtnH;

        // Options drawer
        int ox = drawerRect[0] + 12;
        int oy = drawerRect[1] + 22;
        int ow = drawerRect[2] - 24;
        int labelColW = 84;
        int pctColW = 32;
        int sliderW = Math.max(60, ow - labelColW - pctColW);
        int rowStep = Math.clamp((footerBtnY - oy - 78) / 4, 12, 18);
        for (int i = 0; i < 4; i++) {
            int sy = oy + i * rowStep;
            optSliderRects[i][0] = ox + labelColW;
            optSliderRects[i][1] = sy + 2;
            optSliderRects[i][2] = sliderW;
            optSliderRects[i][3] = 7;
        }
        int offsetY = oy + 4 * rowStep + 2;
        optOffsetMinusRect[0] = ox + labelColW;
        optOffsetMinusRect[1] = offsetY;
        optOffsetMinusRect[2] = 32;
        optOffsetMinusRect[3] = 13;

        optOffsetPlusRect[0] = ox + ow - 32;
        optOffsetPlusRect[1] = offsetY;
        optOffsetPlusRect[2] = 32;
        optOffsetPlusRect[3] = 13;

        int tRow1Y = offsetY + 17;
        int tH = drawerRect[3] < 205 ? 15 : 16;
        int tGap = 5;
        int tW3 = (ow - tGap * 2) / 3;
        optToggleErrorBarRect[0] = ox; optToggleErrorBarRect[1] = tRow1Y; optToggleErrorBarRect[2] = tW3; optToggleErrorBarRect[3] = tH;
        optToggleKeyOverlayRect[0] = ox + tW3 + tGap; optToggleKeyOverlayRect[1] = tRow1Y; optToggleKeyOverlayRect[2] = tW3; optToggleKeyOverlayRect[3] = tH;
        optToggleMouseRect[0] = ox + (tW3 + tGap) * 2; optToggleMouseRect[1] = tRow1Y; optToggleMouseRect[2] = tW3; optToggleMouseRect[3] = tH;

        int tRow2Y = tRow1Y + tH + 4;
        int tW2 = (ow - tGap) / 2;
        optToggleBorderRect[0] = ox; optToggleBorderRect[1] = tRow2Y; optToggleBorderRect[2] = tW2; optToggleBorderRect[3] = tH;
        optToggleVideoRect[0] = ox + tW2 + tGap; optToggleVideoRect[1] = tRow2Y; optToggleVideoRect[2] = tW2; optToggleVideoRect[3] = tH;

        int restoreY = tRow2Y + tH + 4;
        int restoreH = Math.min(18, Math.max(15, footerBtnY - restoreY - 5));
        optRestoreBuiltinsRect[0] = ox;
        optRestoreBuiltinsRect[1] = restoreY;
        optRestoreBuiltinsRect[2] = ow;
        optRestoreBuiltinsRect[3] = restoreH;

        optBeatmapFolderRect[0] = drawerRect[0] + 10;
        optBeatmapFolderRect[1] = footerBtnY;
        optBeatmapFolderRect[2] = 112;
        optBeatmapFolderRect[3] = footerBtnH;

        optBeatmapReloadRect[0] = optBeatmapFolderRect[0] + optBeatmapFolderRect[2] + 6;
        optBeatmapReloadRect[1] = footerBtnY;
        optBeatmapReloadRect[2] = 84;
        optBeatmapReloadRect[3] = footerBtnH;
    }

    private void renderBackdrop(GuiGraphicsExtractor g, BeatmapSummary selected, OsuSkin skin) {
        boolean drewBg = OsuClientRuntime.getBackgroundCache().renderCover(g, selected, this.width, this.height, 0.64f);
        if (!drewBg) {
            g.fillGradient(0, 0, this.width, this.height, 0xFF0A0D1C, 0xFF1E1030);
            OsuTextureAtlas atlas = skin.fallbackAtlas();
            double t = System.nanoTime() * 1e-9;
            float bx1 = (float) (this.width * 0.18 + Math.sin(t * 0.35) * 14.0);
            float by1 = (float) (this.height * 0.72 + Math.cos(t * 0.28) * 10.0);
            UiDrawHelper.blitCentered(g, atlas.approachCircle, bx1, by1, 130.0f, OsuTextureAtlas.CIRCLE_TEX_SIZE, 0x16FF55AA);

            float bx2 = (float) (this.width * 0.84 + Math.cos(t * 0.30) * 16.0);
            float by2 = (float) (this.height * 0.28 + Math.sin(t * 0.25) * 12.0);
            UiDrawHelper.blitCentered(g, atlas.approachCircle, bx2, by2, 165.0f, OsuTextureAtlas.CIRCLE_TEX_SIZE, 0x1444DDFF);
        }
    }

    private void renderTopHeader(GuiGraphicsExtractor g, BeatmapSummary selected, OsuSkin skin, int mouseX, int mouseY) {
        g.fillGradient(0, 0, this.width, topBarH, 0xEC131226, 0xE20B0D1C);
        g.horizontalLine(0, this.width - 1, topBarH - 1, 0xDDFF55AA);

        int maxLeftW = Math.max(120, searchRect[0] - 18);
        boolean compact = topBarH < 42;
        if (selected != null) {
            String titleLine = selected.metadata().displayTitle() + " [" + selected.metadata().displayVersion() + "]";
            UiDrawHelper.drawText(
                g, this.font, UiDrawHelper.truncate(this.font, titleLine, maxLeftW), 10, compact ? 3 : 5, 0xFFFFFFFF, true
            );

            String creator = selected.metadata().creator().isBlank() ? "MC osu!" : selected.metadata().creator();
            String subLine = selected.metadata().displayArtist() + "  //  Mapped by " + creator;
            UiDrawHelper.drawText(
                g, this.font, UiDrawHelper.truncate(this.font, subLine, maxLeftW), 10, compact ? 14 : 17, 0xFFB8C6EA, false
            );

            ModSet mods = OsuClientRuntime.getSelectedMods();
            DifficultySettings d = selected.difficulty();
            double cs = applyModStat(d.circleSize(), mods, true);
            double ar = applyModStat(d.approachRate(), mods, false);
            double od = applyModStat(d.overallDifficulty(), mods, false);
            double hp = applyModStat(d.hpDrainRate(), mods, false);
            double effBpm = selected.dominantBpm() * mods.clockRate();

            int sx = 10;
            int sy = compact ? 25 : 30;
            String coreStats = String.format(
                "%s  |  %d BPM  |  %d obj  |  CS %.1f  AR %.1f  OD %.1f  HP %.1f",
                selected.formattedLength(), Math.round(effBpm), selected.objectCount(), cs, ar, od, hp
            );
            String starStr = String.format("  ★ %.2f", selected.starRating());
            int starW = this.font.width(starStr) + (skin.starIcon != null ? 10 : 0);
            String clippedStats = UiDrawHelper.truncate(this.font, coreStats, Math.max(40, maxLeftW - starW - 6));
            UiDrawHelper.drawText(g, this.font, clippedStats, sx, sy, 0xFF9EB0DC, false);

            int starX = sx + this.font.width(clippedStats) + 5;
            if (skin.starIcon != null) {
                UiDrawHelper.blitRect(g, skin.starIcon.textureId(), starX, sy - 1, 9, 9, skin.starIcon.texWidth(), skin.starIcon.texHeight(), 0xFFFFDD55);
                UiDrawHelper.drawText(g, this.font, String.format(" %.2f", selected.starRating()), starX + 9, sy, 0xFFFFDD55, true);
            } else {
                UiDrawHelper.drawText(g, this.font, starStr, sx + this.font.width(clippedStats), sy, 0xFFFFDD55, true);
            }
        } else {
            UiDrawHelper.drawText(g, this.font, "MC osu! — Song Select", 10, 8, 0xFFFFFFFF, true);
            String emptyHint = allGroups.isEmpty()
                ? "No beatmaps — drop .osz files here or restore built-ins in Options"
                : "No beatmaps match search \"" + searchQuery + "\"";
            UiDrawHelper.drawText(
                g, this.font, UiDrawHelper.truncate(this.font, emptyHint, maxLeftW),
                10, 22, 0xFFFF99AA, false
            );
        }

        // Top-right Search Box
        boolean noModal = activeDrawer == DrawerMode.NONE && pendingDelete == null;
        boolean searchHover = noModal && UiDrawHelper.hitTest(mouseX, mouseY, searchRect[0], searchRect[1], searchRect[2], searchRect[3]);
        int sBorder = searchFocused ? 0xFFFF66BB : (searchHover ? 0xAA99BBEE : 0x556677AA);
        UiDrawHelper.drawPanel(g, searchRect[0], searchRect[1], searchRect[2], searchRect[3], 0xDD0C1020, 0xEE080B16, sBorder);

        int textY = searchRect[1] + (searchRect[3] - this.font.lineHeight) / 2 + 1;
        if (searchQuery.isEmpty()) {
            String placeholder = searchFocused ? "Type to filter..." : "Search beatmaps...";
            UiDrawHelper.drawText(g, this.font, placeholder, searchRect[0] + 5, textY, 0xFF7A88AD, false);
        } else {
            String caret = (searchFocused && ((System.currentTimeMillis() / 450L) % 2L == 0L)) ? "_" : "";
            String shown = UiDrawHelper.truncate(this.font, searchQuery + caret, searchRect[2] - 22);
            UiDrawHelper.drawText(g, this.font, shown, searchRect[0] + 5, textY, 0xFFFFFFFF, false);
            boolean clearHover = UiDrawHelper.hitTest(mouseX, mouseY, searchClearRect[0], searchClearRect[1], searchClearRect[2], searchClearRect[3]);
            UiDrawHelper.drawCenteredText(
                g, this.font, "x", searchClearRect[0] + searchClearRect[2] / 2, textY, clearHover ? 0xFFFF6688 : 0xFF9AA8CC
            );
        }

        int totalDiffs = 0;
        for (BeatmapSetGroup grp : allGroups) {
            totalDiffs += grp.difficulties().size();
        }
        String matchInfo = searchQuery.isEmpty()
            ? (allGroups.size() + " Songs (" + totalDiffs + " diffs) | Drop .osz/.osk")
            : (countVisibleSets() + " / " + allGroups.size() + " matching songs");
        UiDrawHelper.drawRightAlignedText(g, this.font, matchInfo, this.width - 8, searchRect[1] + searchRect[3] + 4, 0xFF94A4CC, false);
    }

    private void renderSortBar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        UiDrawHelper.drawPanel(g, sortBarX, sortBarY, sortBarW, sortBarH, 0xCC111528, 0xD80A0D1A, 0x446677AA);

        int leftTextMaxW = Math.max(30, sortModeBtnRect[0] - sortBarX - 10);
        String rawLabel = (sortBarW < 255 ? "SONGS (" : "BEATMAPS (") + countVisibleSets() + ")";
        String label = UiDrawHelper.truncate(this.font, rawLabel, leftTextMaxW);
        UiDrawHelper.drawText(g, this.font, label, sortBarX + 6, sortBarY + 5, 0xFFAAB8DE, false);

        boolean noModal = activeDrawer == DrawerMode.NONE && pendingDelete == null;
        boolean modeHover = noModal && UiDrawHelper.hitTest(mouseX, mouseY, sortModeBtnRect[0], sortModeBtnRect[1], sortModeBtnRect[2], sortModeBtnRect[3]);
        int modeTop = (sortDropdownOpen || modeHover) ? 0xEE3C2258 : 0xCC1B2038;
        int modeBot = (sortDropdownOpen || modeHover) ? 0xEE24143B : 0xCC12162A;
        int modeBorder = (sortDropdownOpen || modeHover) ? 0xFFFF77CC : 0x667788BB;
        UiDrawHelper.drawPanel(g, sortModeBtnRect[0], sortModeBtnRect[1], sortModeBtnRect[2], sortModeBtnRect[3], modeTop, modeBot, modeBorder);

        String sortTxt = "Sort: " + sortMode.displayName();
        String clipped = UiDrawHelper.truncate(this.font, sortTxt, sortModeBtnRect[2] - 16);
        int textY = sortModeBtnRect[1] + (sortModeBtnRect[3] - this.font.lineHeight) / 2 + 1;
        UiDrawHelper.drawText(g, this.font, clipped, sortModeBtnRect[0] + 5, textY, 0xFFFFFFFF, false);
        UiDrawHelper.drawRightAlignedText(g, this.font, sortDropdownOpen ? "▲" : "▼", sortModeBtnRect[0] + sortModeBtnRect[2] - 4, textY, 0xFFFF88CC, false);

        boolean dirHover = noModal && UiDrawHelper.hitTest(mouseX, mouseY, sortDirBtnRect[0], sortDirBtnRect[1], sortDirBtnRect[2], sortDirBtnRect[3]);
        int dirTop = dirHover ? 0xEE2B4A6C : 0xCC1B243C;
        int dirBot = dirHover ? 0xEE1B324C : 0xCC12182C;
        UiDrawHelper.drawPanel(g, sortDirBtnRect[0], sortDirBtnRect[1], sortDirBtnRect[2], sortDirBtnRect[3], dirTop, dirBot, dirHover ? 0xFFFFFFFF : 0x667788BB);
        UiDrawHelper.drawCenteredText(
            g, this.font, sortAscending ? "↑" : "↓",
            sortDirBtnRect[0] + sortDirBtnRect[2] / 2, textY, sortAscending ? 0xFF77EEFF : 0xFFFFBB66
        );
    }

    private void renderSortDropdown(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int dx = sortDropdownRect[0];
        int dy = sortDropdownRect[1];
        int dw = sortDropdownRect[2];
        int dh = sortDropdownRect[3];

        UiDrawHelper.drawPanel(g, dx, dy, dw, dh, 0xFA16182F, 0xFC0C0F20, 0xEEFF66BB);

        int itemH = 16;
        for (int i = 0; i < ALL_SORT_MODES.length; i++) {
            BeatmapSortMode mode = ALL_SORT_MODES[i];
            int iy = dy + 4 + i * itemH;
            boolean active = (mode == sortMode);
            boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, dx + 3, iy, dw - 6, itemH);

            if (active) {
                g.fill(dx + 3, iy, dx + dw - 3, iy + itemH - 1, 0xCC58204E);
                g.fill(dx + 3, iy, dx + 5, iy + itemH - 1, 0xFFFF66BB);
            } else if (hover) {
                g.fill(dx + 3, iy, dx + dw - 3, iy + itemH - 1, 0x99283254);
            }

            int ty = iy + (itemH - this.font.lineHeight) / 2;
            UiDrawHelper.drawText(
                g, this.font, mode.displayName(), dx + 9, ty,
                active ? 0xFFFFFFFF : (hover ? 0xFFE6F0FF : 0xFFB8C6E8), active
            );
            if (active) {
                UiDrawHelper.drawRightAlignedText(g, this.font, sortAscending ? "↑" : "↓", dx + dw - 8, ty, 0xFFFF88CC, true);
            }
        }
    }

    private void renderDeleteModal(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        g.fill(0, 0, this.width, this.height, 0xB8060812);

        int mx = delModalRect[0];
        int my = delModalRect[1];
        int mw = delModalRect[2];
        int mh = delModalRect[3];

        UiDrawHelper.drawPanel(g, mx, my, mw, mh, 0xF822101A, 0xFA120912, 0xFFFF4466);
        UiDrawHelper.drawScaledCenteredText(g, this.font, "Delete Beatmap?", mx + mw * 0.5f, my + 15.0f, 1.25f, 0xFFFF6677, true);

        BeatmapSetGroup grp = pendingDelete.group();
        BeatmapSummary diff = pendingDelete.difficulty();
        String title = UiDrawHelper.truncate(this.font, grp.title(), mw - 24);
        UiDrawHelper.drawCenteredText(g, this.font, title, mx + mw / 2, my + 31, 0xFFFFFFFF);

        String artistLine = UiDrawHelper.truncate(this.font, grp.artist(), mw - 24);
        UiDrawHelper.drawCenteredText(g, this.font, artistLine, mx + mw / 2, my + 43, 0xFFC8B8C8);

        int count = grp.difficulties().size();
        boolean isBuiltin = grp.builtin() || (diff != null && diff.builtin());
        boolean isOsz = !isBuiltin && diff != null && diff.zipEntryName() != null && !diff.zipEntryName().isEmpty();
        String sourceDesc;
        String warningLine;
        String setBtnLabel;
        if (isBuiltin) {
            sourceDesc = "Built-in song (can be restored in Options)";
            warningLine = "You can bring it back anytime in Options.";
            setBtnLabel = "Delete Song";
        } else {
            if (isOsz) {
                sourceDesc = ".osz archive (" + count + (count == 1 ? " difficulty)" : " difficulties)");
            } else if (pendingDelete.canDeleteDiffOnly() && diff != null) {
                sourceDesc = "Diff [" + diff.metadata().displayVersion() + "]  •  " + count + " diffs in folder";
            } else if (count > 1) {
                sourceDesc = "Beatmapset folder (" + count + " difficulties)";
            } else {
                sourceDesc = "Loose .osu beatmap";
            }
            warningLine = "Files will be permanently removed.";
            setBtnLabel = count > 1 ? "Delete Beatmapset" : "Delete Beatmap";
        }
        UiDrawHelper.drawCenteredText(g, this.font, UiDrawHelper.truncate(this.font, sourceDesc, mw - 20), mx + mw / 2, my + 56, 0xFFFFCC77);
        UiDrawHelper.drawCenteredText(g, this.font, warningLine, mx + mw / 2, my + 69, 0xFFAA8E98);

        drawDrawerBtn(g, delSetBtnRect, setBtnLabel, mouseX, mouseY, 0xFFCC2444, 0xFF88122A);
        if (pendingDelete.canDeleteDiffOnly()) {
            drawDrawerBtn(g, delDiffBtnRect, "Delete Diff Only", mouseX, mouseY, 0xFFD08220, 0xFF945610);
        }
        drawDrawerBtn(g, delCancelBtnRect, "Cancel (ESC)", mouseX, mouseY, 0xFF2C344C, 0xFF1A2032);
    }

    private void renderLeftLeaderboardPanel(GuiGraphicsExtractor g, BeatmapSummary selected, OsuSkin skin) {
        int statusStripH = 34;
        int boardH = Math.max(46, leftH - statusStripH - 5);

        UiDrawHelper.drawPanel(g, leftX, leftY, leftW, boardH, 0xC8101426, 0xD80A0D1A, 0x446677AA);
        UiDrawHelper.drawText(g, this.font, "LOCAL LEADERBOARD", leftX + 7, leftY + 5, 0xFFFF77BB, true);

        List<ScoreStore.LeaderboardEntry> entries = selected != null
            ? OsuClientRuntime.getScoreStore().getLeaderboard(selected.id())
            : List.of();
        UiDrawHelper.drawRightAlignedText(
            g, this.font, entries.isEmpty() ? "Top 5" : (entries.size() + " / 5"),
            leftX + leftW - 7, leftY + 5, 0xFF8898BE, false
        );

        int contentY = leftY + 18;
        int contentH = boardH - 22;

        if (entries.isEmpty()) {
            int emptyH = Math.min(54, contentH);
            int emptyY = contentY + Math.max(0, (contentH - emptyH) / 2 - 4);
            UiDrawHelper.drawPanel(g, leftX + 7, emptyY, leftW - 14, emptyH, 0x8814182C, 0xAA0C0F1E, 0x336677AA);
            UiDrawHelper.drawCenteredText(
                g, this.font, "No local scores yet", leftX + leftW / 2, emptyY + emptyH / 2 - 9, 0xFFD0DCF4
            );
            UiDrawHelper.drawCenteredText(
                g, this.font, "Be the first to set a record!", leftX + leftW / 2, emptyY + emptyH / 2 + 3, 0xFF8E9EC4
            );
        } else {
            int maxRows = Math.min(ScoreStore.MAX_LEADERBOARD_ENTRIES, entries.size());
            int rowGapLb = 3;
            int rowH = Math.clamp((contentH - rowGapLb * (maxRows - 1)) / Math.max(1, maxRows), 22, 32);
            for (int i = 0; i < maxRows; i++) {
                int ry = contentY + i * (rowH + rowGapLb);
                if (ry + rowH > leftY + boardH - 3) {
                    break;
                }
                ScoreStore.LeaderboardEntry e = entries.get(i);
                Grade gr = e.grade() != null ? e.grade() : Grade.A;
                int gradeCol = gr.argbColor();
                UiDrawHelper.drawAccentCard(
                    g, leftX + 6, ry, leftW - 12, rowH,
                    i == 0 ? 0xCC241C3A : 0xB815192D,
                    0xCC0D1020,
                    i == 0 ? 0x88FFDD55 : 0x446677AA,
                    gradeCol, 3
                );

                UiDrawHelper.drawText(g, this.font, "#" + (i + 1), leftX + 12, ry + 3, 0xFF9AA8CC, false);
                OsuSkin.Sprite smallGrade = skin.rankingSmallGradeSprite(gr);
                if (smallGrade != null) {
                    float gh = 11.0f;
                    float gw = gh * Math.clamp(smallGrade.aspectRatio(), 0.7f, 1.5f);
                    UiDrawHelper.blitRect(g, smallGrade.textureId(), leftX + 26, ry + 2, gw, gh, smallGrade.texWidth(), smallGrade.texHeight(), 0xFFFFFFFF);
                } else {
                    UiDrawHelper.drawText(g, this.font, gr.label(), leftX + 27, ry + 3, gradeCol, true);
                }

                String name = UiDrawHelper.truncate(this.font, e.playerName(), Math.max(40, leftW - 102));
                UiDrawHelper.drawText(g, this.font, name, leftX + 44, ry + 3, 0xFFFFFFFF, false);

                if (e.modsCode() != null && !e.modsCode().isEmpty()) {
                    UiDrawHelper.drawRightAlignedText(g, this.font, e.modsCode(), leftX + leftW - 10, ry + 3, 0xFFFF88CC, false);
                }

                String scoreStr = String.format("%08d", e.score());
                UiDrawHelper.drawText(g, this.font, scoreStr, leftX + 12, ry + rowH - 11, 0xFFE4EEFF, false);
                String accCombo = String.format("%dx  %.1f%%", e.maxCombo(), e.accuracy() * 100.0);
                UiDrawHelper.drawRightAlignedText(g, this.font, accCombo, leftX + leftW - 10, ry + rowH - 11, 0xFF77EEFF, false);
            }
        }

        // Bottom Active Skin & Mods Summary Strip
        int stripY = leftY + boardH + 5;
        UiDrawHelper.drawPanel(g, leftX, stripY, leftW, statusStripH, 0xD014182B, 0xDE0C0F1E, 0x557788BB);

        SkinDescriptor skinDesc = skin.descriptor();
        String skinLabel = "Skin: " + UiDrawHelper.truncate(this.font, skinDesc.name(), Math.max(50, leftW - 76));
        UiDrawHelper.drawText(g, this.font, skinLabel, leftX + 7, stripY + 5, 0xFF88EEFF, false);

        List<Integer> swatchCols = skinDesc.ini().comboColors().isEmpty()
            ? List.of(0xFFFF66AA, 0xFF44DDFF, 0xFFFFCC33, 0xFF66EE77)
            : skinDesc.ini().comboColors();
        OsuTextureAtlas fallback = skin.fallbackAtlas();
        int dots = Math.min(4, swatchCols.size());
        for (int i = 0; i < dots; i++) {
            float dx = leftX + leftW - 10 - (dots - 1 - i) * 9.0f;
            UiDrawHelper.blitCentered(g, fallback.softCircle, dx, stripY + 9.0f, 6.5f, OsuTextureAtlas.SMALL_TEX_SIZE, swatchCols.get(i));
        }

        ModSet mods = OsuClientRuntime.getSelectedMods();
        if (mods.isEmpty()) {
            UiDrawHelper.drawText(g, this.font, "Mods: None (1.00x)", leftX + 7, stripY + 19, 0xFF9AA8CC, false);
        } else {
            int mx = leftX + 7;
            UiDrawHelper.drawText(g, this.font, "Mods:", mx, stripY + 19, 0xFFFFCC66, false);
            mx += this.font.width("Mods:") + 4;
            for (Mod mod : mods.mods()) {
                OsuSkin.Sprite icon = skin.modIcon(mod);
                if (icon != null) {
                    float ih = 11.0f;
                    float iw = ih * Math.clamp(icon.aspectRatio(), 0.7f, 1.5f);
                    UiDrawHelper.blitRect(g, icon.textureId(), mx, stripY + 18, iw, ih, icon.texWidth(), icon.texHeight(), 0xFFFFFFFF);
                    mx += Math.round(iw) + 2;
                } else {
                    UiDrawHelper.drawText(g, this.font, mod.shortName(), mx, stripY + 19, 0xFFFFCC66, false);
                    mx += this.font.width(mod.shortName()) + 4;
                }
            }
            String mult = mods.isUnranked() ? "Auto" : String.format("%.2fx", mods.scoreMultiplier());
            UiDrawHelper.drawRightAlignedText(g, this.font, mult, leftX + leftW - 7, stripY + 19, 0xFFFFDD77, false);
        }
    }

    private void renderBeatmapCarousel(GuiGraphicsExtractor g, OsuSkin skin, int mouseX, int mouseY) {
        UiDrawHelper.drawPanel(g, listX, listY, listW, listH, 0x55090C18, 0x77070912, 0x336677AA);
        boolean compact = this.height < 275;

        if (visibleRows.isEmpty()) {
            int boxW = Math.min(listW - 18, 256);
            int boxH = allGroups.isEmpty() ? 66 : 48;
            int bx = listX + (listW - boxW) / 2;
            int by = listY + Math.max(8, (listH - boxH) / 2 - 6);
            UiDrawHelper.drawPanel(g, bx, by, boxW, boxH, 0xCC14182C, 0xDD0B0E1D, 0x667788BB);
            int cx = bx + boxW / 2;
            if (allGroups.isEmpty()) {
                UiDrawHelper.drawCenteredText(g, this.font, "No beatmaps", cx, by + 10, 0xFFFFFFFF);
                UiDrawHelper.drawCenteredText(
                    g, this.font, UiDrawHelper.truncate(this.font, "Drop .osz files here", boxW - 14),
                    cx, by + 25, 0xFFAAB8DE
                );
                UiDrawHelper.drawCenteredText(
                    g, this.font, UiDrawHelper.truncate(this.font, "or restore built-ins in Options", boxW - 14),
                    cx, by + 37, 0xFF77EECC
                );
                int deletedBuiltins = OsuClientRuntime.getLibrary().getDeletedBuiltinCount();
                if (deletedBuiltins > 0) {
                    UiDrawHelper.drawCenteredText(
                        g, this.font, "(" + deletedBuiltins + " built-in song" + (deletedBuiltins == 1 ? "" : "s") + " restorable)",
                        cx, by + 51, 0xFFFFCC77
                    );
                }
            } else {
                UiDrawHelper.drawCenteredText(g, this.font, "No matching beatmaps", cx, by + 11, 0xFFFFFFFF);
                UiDrawHelper.drawCenteredText(
                    g, this.font, "Press ESC to clear search", cx, by + 26, 0xFFAAB8DE
                );
            }
            return;
        }

        g.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);

        int yCursor = (int) Math.round(listY + 5 - scrollOffset);
        for (CarouselRow row : visibleRows) {
            int rh = row.rowHeight(compact);
            if (yCursor + rh >= listY && yCursor <= listY + listH) {
                if (row instanceof SetHeaderRow header) {
                    renderSetHeaderCard(g, skin, header, yCursor, rh, mouseX, mouseY);
                } else if (row instanceof DiffChildRow child) {
                    renderDiffChildCard(g, skin, child, yCursor, rh, mouseX, mouseY);
                }
            }
            yCursor += rh + rowGap;
        }

        g.disableScissor();

        double maxScroll = maxScrollOffset();
        if (maxScroll > 1.0) {
            int trackH = listH - 8;
            double totalContentH = totalCarouselContentHeight();
            int thumbH = Math.max(18, (int) Math.round(trackH * (listH / Math.max(1.0, totalContentH))));
            int thumbY = listY + 4 + (int) Math.round((trackH - thumbH) * (scrollOffset / maxScroll));
            g.fill(listX + listW - 5, listY + 4, listX + listW - 2, listY + listH - 4, 0x441A2034);
            g.fill(listX + listW - 5, thumbY, listX + listW - 2, thumbY + thumbH, 0xCCFF66AA);
        }
    }

    private void renderSetHeaderCard(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        SetHeaderRow header,
        int cy,
        int ch,
        int mouseX,
        int mouseY
    ) {
        BeatmapSetGroup grp = header.group();
        boolean expanded = header.expanded();
        boolean isSingleAndSelected = expanded && grp.difficulties().size() == 1
            && selectedBeatmap != null && grp.difficulties().get(0).id().equals(selectedBeatmap.id());

        int indent = expanded ? 0 : 12;
        int cx = listX + 4 + indent;
        int cw = listW - 12 - indent;

        boolean noOverlay = activeDrawer == DrawerMode.NONE && pendingDelete == null && !sortDropdownOpen;
        boolean hovered = noOverlay
            && UiDrawHelper.hitTest(mouseX, mouseY, cx, cy, cw, ch)
            && mouseY >= listY && mouseY < listY + listH;

        int accent = starColor(grp.maxStars());
        drawCarouselCardBase(g, skin, cx, cy, cw, ch, expanded, hovered, accent, isSingleAndSelected);

        int textX = cx + 9;
        String starRange = Math.abs(grp.maxStars() - grp.minStars()) < 0.05
            ? String.format("%.2f", grp.minStars())
            : String.format("%.2f-%.2f", grp.minStars(), grp.maxStars());
        String starBadge = (skin.starIcon != null ? "" : "★ ") + starRange;
        int starW = this.font.width(starBadge) + (skin.starIcon != null ? 10 : 0);

        int rightX = cx + cw - 6;
        int titleY = cy + (ch >= 38 ? 5 : 4);
        if (skin.starIcon != null) {
            int numW = this.font.width(starBadge);
            UiDrawHelper.drawText(g, this.font, starBadge, rightX - numW, titleY, 0xFFFFDD55, true);
            UiDrawHelper.blitRect(g, skin.starIcon.textureId(), rightX - numW - 10, titleY - 1, 9, 9, skin.starIcon.texWidth(), skin.starIcon.texHeight(), 0xFFFFDD55);
        } else {
            UiDrawHelper.drawRightAlignedText(g, this.font, starBadge, rightX, titleY, 0xFFFFDD55, true);
        }
        int rightCursor = rightX - starW - 5;

        if (header.hasVideo()) {
            int vw = this.font.width("VIDEO") + 6;
            rightCursor -= vw;
            UiDrawHelper.drawPill(g, this.font, "VIDEO", rightCursor, titleY - 1, 3, 10, 0xCC123A52, 0xFF44DDFF, 0xFFCCF6FF);
            rightCursor -= 4;
        }
        if (grp.difficulties().size() > 1) {
            String diffLbl = grp.difficulties().size() + " diffs";
            int dw = this.font.width(diffLbl) + 6;
            rightCursor -= dw;
            UiDrawHelper.drawPill(g, this.font, diffLbl, rightCursor, titleY - 1, 3, 10, 0xCC2C1A46, 0xCCAA77FF, 0xFFEAD8FF);
            rightCursor -= 4;
        }

        Grade bestSetGrade = bestGradeForSet(grp);
        if (bestSetGrade != null && (!expanded || grp.difficulties().size() == 1)) {
            OsuSkin.Sprite sg = skin.rankingSmallGradeSprite(bestSetGrade);
            if (sg != null) {
                float gh = 11.0f;
                float gw = gh * Math.clamp(sg.aspectRatio(), 0.7f, 1.5f);
                rightCursor -= Math.round(gw) + 2;
                UiDrawHelper.blitRect(g, sg.textureId(), rightCursor, titleY - 1, gw, gh, sg.texWidth(), sg.texHeight(), 0xFFFFFFFF);
                rightCursor -= 3;
            } else {
                int gw = this.font.width(bestSetGrade.label()) + 6;
                rightCursor -= gw;
                UiDrawHelper.drawPill(g, this.font, bestSetGrade.label(), rightCursor, titleY - 1, 3, 10, 0xCC101424, bestSetGrade.argbColor(), bestSetGrade.argbColor());
                rightCursor -= 4;
            }
        }

        String prefix = grp.difficulties().size() > 1 ? (expanded ? "▾ " : "▸ ") : "";
        int titleCol = expanded ? skin.songSelectActiveTextArgb() : skin.songSelectInactiveTextArgb();
        int maxTitleW = Math.max(40, rightCursor - textX - 4);
        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, prefix + grp.title(), maxTitleW),
            textX, titleY, titleCol, true
        );

        int subY = cy + (ch >= 38 ? 19 : 16);
        String creator = grp.creator().isBlank() ? "MC osu!" : grp.creator();
        String subLeft = grp.difficulties().size() == 1
            ? ("[" + grp.difficulties().get(0).metadata().displayVersion() + "] • " + grp.artist())
            : (grp.artist() + "  //  " + creator);
        String rightMeta = formatBpmRange(grp) + " BPM  " + formatLen(grp.maxLengthMs());
        int rightMetaW = this.font.width(rightMeta);
        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, subLeft, Math.max(36, cw - rightMetaW - 18)),
            textX, subY, expanded ? 0xFFFFD8EE : 0xFFAAB8DA, false
        );
        UiDrawHelper.drawRightAlignedText(g, this.font, rightMeta, rightX, subY, 0xFF94A4CA, false);
    }

    private void renderDiffChildCard(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        DiffChildRow child,
        int cy,
        int ch,
        int mouseX,
        int mouseY
    ) {
        BeatmapSummary map = child.difficulty();
        boolean selected = selectedBeatmap != null && map.id().equals(selectedBeatmap.id());

        int indent = selected ? 6 : 16;
        int cx = listX + 4 + indent;
        int cw = listW - 12 - indent;

        boolean noOverlay = activeDrawer == DrawerMode.NONE && pendingDelete == null && !sortDropdownOpen;
        boolean hovered = noOverlay
            && UiDrawHelper.hitTest(mouseX, mouseY, cx, cy, cw, ch)
            && mouseY >= listY && mouseY < listY + listH;

        int accent = starColor(map.starRating());
        drawCarouselCardBase(g, skin, cx, cy, cw, ch, selected, hovered, accent, selected);

        int textX = cx + 9;
        int rightX = cx + cw - 6;
        int line1Y = cy + (ch >= 30 ? 4 : 3);

        String starText = String.format("★ %.2f", map.starRating());
        int starW = this.font.width(starText);
        UiDrawHelper.drawRightAlignedText(g, this.font, starText, rightX, line1Y, 0xFFFFDD55, true);

        int rightCursor = rightX - starW - 6;
        Optional<ScoreStore.LeaderboardEntry> top = OsuClientRuntime.getScoreStore().getLeaderboard(map.id()).stream().findFirst();
        if (top.isPresent() && top.get().grade() != null) {
            Grade gr = top.get().grade();
            OsuSkin.Sprite sg = skin.rankingSmallGradeSprite(gr);
            if (sg != null) {
                float gh = 10.0f;
                float gw = gh * Math.clamp(sg.aspectRatio(), 0.7f, 1.5f);
                rightCursor -= Math.round(gw);
                UiDrawHelper.blitRect(g, sg.textureId(), rightCursor, line1Y, gw, gh, sg.texWidth(), sg.texHeight(), 0xFFFFFFFF);
                rightCursor -= 4;
            } else {
                int gw = this.font.width(gr.label()) + 6;
                rightCursor -= gw;
                UiDrawHelper.drawPill(g, this.font, gr.label(), rightCursor, line1Y - 1, 3, 10, 0xCC101424, gr.argbColor(), gr.argbColor());
                rightCursor -= 4;
            }
        }

        String verLabel = "[" + map.metadata().displayVersion() + "]";
        int titleCol = selected ? skin.songSelectActiveTextArgb() : skin.songSelectInactiveTextArgb();
        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, verLabel, Math.max(40, rightCursor - textX - 4)),
            textX, line1Y, titleCol, selected
        );

        int line2Y = cy + (ch >= 30 ? 16 : 14);
        DifficultySettings d = map.difficulty();
        String diffStats = String.format("CS %.1f  AR %.1f  OD %.1f  HP %.1f", d.circleSize(), d.approachRate(), d.overallDifficulty(), d.hpDrainRate());
        String rightInfo = map.formattedLength();
        int rightInfoW = this.font.width(rightInfo);
        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, diffStats, Math.max(36, cw - rightInfoW - 18)),
            textX, line2Y, selected ? 0xFFFFD8EE : 0xFF98A8CE, false
        );
        UiDrawHelper.drawRightAlignedText(g, this.font, rightInfo, rightX, line2Y, 0xFF8898BE, false);
    }

    private void drawCarouselCardBase(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        int cx,
        int cy,
        int cw,
        int ch,
        boolean active,
        boolean hovered,
        int accentArgb,
        boolean strongHighlight
    ) {
        if (skin.menuButtonBg != null) {
            int tint = strongHighlight ? 0xEEFF88CC : (active ? 0xDDAA77DD : (hovered ? 0xCC6688CC : 0xAA3A4468));
            UiDrawHelper.blitRect(
                g, skin.menuButtonBg.textureId(), cx, cy, cw, ch,
                skin.menuButtonBg.texWidth(), skin.menuButtonBg.texHeight(), tint
            );
            g.fill(cx + 1, cy + 1, cx + cw - 1, cy + ch - 1, strongHighlight ? 0x5816081C : 0x7A090C18);
            g.fill(cx + 1, cy + 1, cx + (strongHighlight ? 5 : 4), cy + ch - 1, accentArgb);
            g.outline(cx, cy, cw, ch, strongHighlight ? 0xFFFF99DD : (hovered ? 0xAA88AAEE : 0x44667799));
            return;
        }

        int topBg;
        int botBg;
        int borderCol;
        if (strongHighlight) {
            topBg = 0xF0682052;
            botBg = 0xF02E143E;
            borderCol = 0xFFFF99DD;
        } else if (active) {
            topBg = 0xE6362052;
            botBg = 0xE61D1438;
            borderCol = 0xCCAA88EE;
        } else if (hovered) {
            topBg = 0xDF262E50;
            botBg = 0xDF171C36;
            borderCol = 0xAA88AAEE;
        } else {
            topBg = 0xCF161B30;
            botBg = 0xCF0F1224;
            borderCol = 0x44556699;
        }
        UiDrawHelper.drawAccentCard(g, cx, cy, cw, ch, topBg, botBg, borderCol, accentArgb, strongHighlight ? 4 : 3);
    }

    private void renderBottomBar(GuiGraphicsExtractor g, BeatmapSummary selected, OsuSkin skin, int mouseX, int mouseY) {
        int barY = this.height - bottomBarH;
        g.fillGradient(0, barY, this.width, this.height, 0xEC141328, 0xF50B0D1C);
        g.horizontalLine(0, this.width - 1, barY, 0xCCFF55AA);

        boolean narrow = this.width < 490;
        boolean noModal = activeDrawer == DrawerMode.NONE && pendingDelete == null;
        if (skin.menuBack != null) {
            boolean hover = noModal && UiDrawHelper.hitTest(mouseX, mouseY, backBtnRect[0], backBtnRect[1], backBtnRect[2], backBtnRect[3]);
            UiDrawHelper.blitRect(
                g, skin.menuBack.textureId(), backBtnRect[0], backBtnRect[1], backBtnRect[2], backBtnRect[3],
                skin.menuBack.texWidth(), skin.menuBack.texHeight(), hover ? 0xFFFFFFFF : 0xDDFFFFFF
            );
        } else {
            drawBarButton(g, backBtnRect, null, narrow ? "Back" : "< Back", mouseX, mouseY, noModal, false, 0xFF3A2444, 0xFF22142B, 0xFFAA66CC, 0xFFFFFFFF);
        }

        boolean hasMods = !OsuClientRuntime.getSelectedMods().isEmpty();
        String modsLbl = narrow ? (hasMods ? "Mods*" : "Mods") : (hasMods ? "Mods*" : "Mods (F1)");
        String randLbl = narrow ? "Rand" : "Random (F2)";
        String delLbl = narrow ? "Del" : "Delete";

        drawBarButton(
            g, modsBtnRect, skin.selectionModsIcon, modsLbl, mouseX, mouseY, pendingDelete == null,
            activeDrawer == DrawerMode.MODS || hasMods, 0xFF5A2454, 0xFF341436, 0xFFFF66BB, 0xFFFFFFFF
        );
        drawBarButton(
            g, randomBtnRect, skin.selectionRandomIcon, randLbl, mouseX, mouseY, noModal,
            false, 0xFF22425C, 0xFF14283C, 0xFF55DDFF, 0xFFFFFFFF
        );
        drawBarButton(
            g, skinsBtnRect, null, "Skins", mouseX, mouseY, pendingDelete == null,
            activeDrawer == DrawerMode.SKINS, 0xFF342A64, 0xFF201842, 0xFFAA88FF, 0xFFFFFFFF
        );
        drawBarButton(
            g, optionsBtnRect, skin.selectionOptionsIcon, narrow ? "Opts" : "Options", mouseX, mouseY, pendingDelete == null,
            activeDrawer == DrawerMode.OPTIONS, 0xFF263656, 0xFF18223A, 0xFF66AAEE, 0xFFFFFFFF
        );

        // Sleek crimson Delete button (vibrant red whenever any song is selected, dimmed only when list is empty)
        boolean deletable = selected != null;
        drawBarButton(
            g, deleteBtnRect, null, delLbl, mouseX, mouseY, noModal && deletable, false,
            deletable ? 0xFF9E1F38 : 0x88381822,
            deletable ? 0xFF661024 : 0x88240E16,
            deletable ? 0xFFFF5577 : 0x55774455,
            deletable ? 0xFFFFFFFF : 0xFF997A84
        );

        // Giant glowing pink osu! Play circle/cookie button with subtle BPM pulse
        OsuTextureAtlas atlas = skin.fallbackAtlas();
        double bpm = (selected != null && selected.dominantBpm() > 20.0) ? selected.dominantBpm() : 128.0;
        double beatSec = 60.0 / bpm;
        double phase = (System.nanoTime() * 1e-9) % beatSec;
        float beatPulse = (float) Math.pow(Math.max(0.0, 1.0 - phase / (beatSec * 0.45)), 2.0);

        boolean cookieHover = noModal && !sortDropdownOpen && selected != null && isInsidePlayCookie(mouseX, mouseY);
        float scale = 1.0f + beatPulse * 0.06f + (cookieHover ? 0.07f : 0.0f);
        float diam = (playCookieRadius * 2.0f / OsuTextureAtlas.CIRCLE_EDGE_UV) * scale;

        int outerGlow = selected != null
            ? UiDrawHelper.withAlpha(0xFFFF55AA, 0.25f + beatPulse * 0.22f + (cookieHover ? 0.16f : 0.0f))
            : 0x18666677;
        UiDrawHelper.blitCentered(g, atlas.softCircle, playCookieCx, playCookieCy, diam * 1.18f, OsuTextureAtlas.SMALL_TEX_SIZE, outerGlow);

        int cookieTint = selected == null
            ? 0xFF444656
            : (cookieHover ? 0xFFFF66BB : 0xFFFF3892);
        UiDrawHelper.blitCentered(g, atlas.hitCircle, playCookieCx, playCookieCy, diam, OsuTextureAtlas.CIRCLE_TEX_SIZE, cookieTint);
        UiDrawHelper.blitCentered(g, atlas.hitCircleOverlay, playCookieCx, playCookieCy, diam, OsuTextureAtlas.CIRCLE_TEX_SIZE, 0xFFFFFFFF);
        UiDrawHelper.drawScaledCenteredText(
            g, this.font, "PLAY!", playCookieCx, playCookieCy + 0.5f, cookieHover ? 1.12f : 1.02f,
            selected != null ? 0xFFFFFFFF : 0xFF999BAA, true
        );
    }

    private void drawBarButton(
        GuiGraphicsExtractor g,
        int[] r,
        OsuSkin.Sprite icon,
        String label,
        int mouseX,
        int mouseY,
        boolean interactive,
        boolean active,
        int topCol,
        int botCol,
        int borderCol,
        int textCol
    ) {
        boolean hover = interactive && UiDrawHelper.hitTest(mouseX, mouseY, r[0], r[1], r[2], r[3]);
        int top = active ? UiDrawHelper.brighten(topCol, 1.35f) : (hover ? UiDrawHelper.brighten(topCol, 1.18f) : topCol);
        int bot = active ? UiDrawHelper.brighten(botCol, 1.25f) : (hover ? UiDrawHelper.brighten(botCol, 1.15f) : botCol);
        int border = (active || hover) ? 0xFFFFFFFF : borderCol;
        UiDrawHelper.drawPanel(g, r[0], r[1], r[2], r[3], top, bot, border);

        int textY = r[1] + (r[3] - this.font.lineHeight) / 2 + 1;
        if (icon != null && r[2] >= 52) {
            float ih = Math.min(12.0f, r[3] - 6.0f);
            float iw = ih * Math.clamp(icon.aspectRatio(), 0.7f, 1.6f);
            int textW = this.font.width(label);
            float totalW = iw + 3.0f + textW;
            if (totalW <= r[2] - 4.0f) {
                float sx = r[0] + (r[2] - totalW) * 0.5f;
                UiDrawHelper.blitRect(g, icon.textureId(), sx, r[1] + (r[3] - ih) * 0.5f, iw, ih, icon.texWidth(), icon.texHeight(), 0xFFFFFFFF);
                UiDrawHelper.drawText(g, this.font, label, Math.round(sx + iw + 3.0f), textY, textCol, true);
                return;
            }
        }
        UiDrawHelper.drawCenteredText(g, this.font, label, r[0] + r[2] / 2, textY, textCol);
    }

    private void renderActiveDrawer(GuiGraphicsExtractor g, OsuSkin skin, int mouseX, int mouseY) {
        g.fill(0, 0, this.width, this.height - bottomBarH, 0x99060812);

        int dx = drawerRect[0];
        int dy = drawerRect[1];
        int dw = drawerRect[2];
        int dh = drawerRect[3];

        int borderCol = switch (activeDrawer) {
            case MODS -> 0xFFFF66BB;
            case SKINS -> 0xFFAA88FF;
            case OPTIONS -> 0xFF55CCFF;
            default -> 0xFFFFFFFF;
        };
        UiDrawHelper.drawPanel(g, dx, dy, dw, dh, 0xF416182E, 0xF80D1022, borderCol);

        switch (activeDrawer) {
            case MODS -> renderModsDrawer(g, skin, mouseX, mouseY, dx, dy, dw);
            case SKINS -> renderSkinsDrawer(g, skin, mouseX, mouseY, dx, dy, dw);
            case OPTIONS -> renderOptionsDrawer(g, mouseX, mouseY, dx, dy, dw);
            default -> {}
        }
        drawDrawerBtn(g, drawerCloseRect, "Close", mouseX, mouseY, 0xFF4A2246, 0xFF2E1430);
    }

    private void renderModsDrawer(GuiGraphicsExtractor g, OsuSkin skin, int mouseX, int mouseY, int dx, int dy, int dw) {
        ModSet mods = OsuClientRuntime.getSelectedMods();
        UiDrawHelper.drawText(g, this.font, "GAMEPLAY MODIFIERS", dx + 12, dy + 9, 0xFFFF88CC, true);
        String multText = mods.isUnranked()
            ? "Unranked (Autoplay)"
            : String.format("Score Multiplier: %.2fx", mods.scoreMultiplier());
        UiDrawHelper.drawRightAlignedText(g, this.font, multText, dx + dw - 12, dy + 9, 0xFFFFDD66, true);

        for (int i = 0; i < DISPLAY_MODS.length; i++) {
            Mod mod = DISPLAY_MODS[i];
            int[] r = modTileRects[i];
            boolean active = mods.has(mod);
            boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, r[0], r[1], r[2], r[3]);
            int accent = modColor(mod);

            int top = active ? UiDrawHelper.withAlpha(accent, 0.88f) : (hover ? 0xDD282E4D : 0xCC14182B);
            int bot = active ? UiDrawHelper.withAlpha(UiDrawHelper.brighten(accent, 0.62f), 0.92f) : 0xDD0C0F1E;
            int bd = active ? 0xFFFFFFFF : (hover ? accent : 0x55667799);
            UiDrawHelper.drawAccentCard(g, r[0], r[1], r[2], r[3], top, bot, bd, accent, 3);

            OsuSkin.Sprite icon = skin.modIcon(mod);
            if (icon != null) {
                float ih = Math.min(22.0f, r[3] * 0.44f);
                float iw = ih * Math.clamp(icon.aspectRatio(), 0.7f, 1.6f);
                UiDrawHelper.blitRect(
                    g, icon.textureId(), r[0] + (r[2] - iw) * 0.5f, r[1] + 5.0f,
                    iw, ih, icon.texWidth(), icon.texHeight(), 0xFFFFFFFF
                );
            } else {
                UiDrawHelper.drawScaledCenteredText(
                    g, this.font, mod.shortName(), r[0] + r[2] * 0.5f, r[1] + r[3] * 0.32f, 1.25f, 0xFFFFFFFF, true
                );
            }
            UiDrawHelper.drawCenteredText(
                g, this.font, mod.displayName(), r[0] + r[2] / 2, r[1] + r[3] - 20, active ? 0xFFFFFFFF : 0xFFC0CCE8
            );
            String rateStr = mod.unranked() ? "Unranked" : String.format("%.2fx", mod.scoreMultiplier());
            UiDrawHelper.drawCenteredText(
                g, this.font, rateStr, r[0] + r[2] / 2, r[1] + r[3] - 10, active ? 0xFFFFEE99 : 0xFF8898BE
            );
        }

        drawDrawerBtn(g, modResetRect, "Reset Mods", mouseX, mouseY, 0xFF283454, 0xFF1A223A);
    }

    private void renderSkinsDrawer(GuiGraphicsExtractor g, OsuSkin activeSkin, int mouseX, int mouseY, int dx, int dy, int dw) {
        List<SkinDescriptor> skins = OsuClientRuntime.getSkinManager().listAll();
        String activeId = activeSkin.descriptor().id();

        UiDrawHelper.drawText(g, this.font, "SKIN PICKER (" + skins.size() + ")", dx + 12, dy + 9, 0xFFCCAAFF, true);
        UiDrawHelper.drawRightAlignedText(g, this.font, "Drop .osk anywhere to import!", dx + dw - 12, dy + 9, 0xFF94A8D8, false);

        int vx = skinListViewport[0];
        int vy = skinListViewport[1];
        int vw = skinListViewport[2];
        int vh = skinListViewport[3];
        UiDrawHelper.drawPanel(g, vx, vy, vw, vh, 0x990A0D18, 0xAA070912, 0x446677AA);

        int rowH = 30;
        int rowGapS = 4;
        double maxSkinScroll = Math.max(0.0, skins.size() * (rowH + rowGapS) + 6.0 - vh);
        skinScrollOffset = Math.clamp(skinScrollOffset, 0.0, maxSkinScroll);

        OsuTextureAtlas fallback = activeSkin.fallbackAtlas();
        g.enableScissor(vx + 1, vy + 1, vx + vw - 1, vy + vh - 1);
        for (int i = 0; i < skins.size(); i++) {
            SkinDescriptor skin = skins.get(i);
            int ry = (int) Math.round(vy + 4 + i * (rowH + rowGapS) - skinScrollOffset);
            if (ry + rowH < vy || ry > vy + vh) {
                continue;
            }
            int rx = vx + 5;
            int rw = vw - 10;
            boolean active = skin.id().equals(activeId);
            boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, rx, ry, rw, rowH) && mouseY >= vy && mouseY < vy + vh;

            int accent = active ? 0xFFFF66BB : (skin.builtin() ? 0xFF55CCFF : 0xFF66EE88);
            int top = active ? 0xEE4A1E4E : (hover ? 0xDD242B48 : 0xCC14182B);
            int bot = active ? 0xEE261234 : 0xCC0D1020;
            UiDrawHelper.drawAccentCard(g, rx, ry, rw, rowH, top, bot, active ? 0xFFFFFFFF : (hover ? accent : 0x446677AA), accent, 3);

            String mark = active ? "★ " : "  ";
            UiDrawHelper.drawText(
                g, this.font, UiDrawHelper.truncate(this.font, mark + skin.name(), Math.max(60, rw - 110)),
                rx + 8, ry + 5, active ? 0xFFFFFFFF : 0xFFDCE6FF, active
            );
            String sub = (skin.builtin() ? "Built-in" : "Custom (.osk/folder)")
                + (skin.author().isBlank() ? "" : (" • by " + skin.author()));
            UiDrawHelper.drawText(
                g, this.font, UiDrawHelper.truncate(this.font, sub, Math.max(60, rw - 110)),
                rx + 18, ry + 17, 0xFF96A6CE, false
            );

            List<Integer> cols = skin.ini().comboColors().isEmpty()
                ? List.of(0xFFFF66AA, 0xFF44DDFF, 0xFFFFCC33, 0xFF66EE77)
                : skin.ini().comboColors();
            int swatches = Math.min(4, cols.size());
            for (int c = 0; c < swatches; c++) {
                float sx = rx + rw - 14 - (swatches - 1 - c) * 14.0f;
                float sy = ry + rowH * 0.5f;
                UiDrawHelper.blitCentered(g, fallback.hitCircle, sx, sy, 12.0f, OsuTextureAtlas.CIRCLE_TEX_SIZE, cols.get(c));
                UiDrawHelper.blitCentered(g, fallback.hitCircleOverlay, sx, sy, 12.0f, OsuTextureAtlas.CIRCLE_TEX_SIZE, 0xFFFFFFFF);
            }
        }
        g.disableScissor();

        drawDrawerBtn(g, skinFolderBtnRect, "Open Skins Folder", mouseX, mouseY, 0xFF28385C, 0xFF1A243E);
        drawDrawerBtn(g, skinReloadBtnRect, "Reload Skins", mouseX, mouseY, 0xFF244454, 0xFF162C38);
    }

    private void renderOptionsDrawer(GuiGraphicsExtractor g, int mouseX, int mouseY, int dx, int dy, int dw) {
        UiDrawHelper.drawText(g, this.font, "MC osu! OPTIONS", dx + 12, dy + 8, 0xFF77DDFF, true);
        OsuConfig cfg = OsuClientRuntime.getConfig();

        String[] labels = {"Master Volume", "Music Volume", "Effects Volume", "Background Dim"};
        float[] vals = {cfg.masterVolume, cfg.musicVolume, cfg.effectsVolume, cfg.backgroundDim};
        int[] cols = {0xFFFF55AA, 0xFF55DDFF, 0xFF66EE88, 0xFFAA88FF};

        for (int i = 0; i < 4; i++) {
            int[] r = optSliderRects[i];
            UiDrawHelper.drawText(g, this.font, labels[i], dx + 12, r[1] - 1, 0xFFD0DCF4, false);
            boolean hover = activeOptionSlider == i || UiDrawHelper.hitTest(mouseX, mouseY, r[0] - 2, r[1] - 2, r[2] + 4, r[3] + 4);
            UiDrawHelper.drawProgressBar(
                g, r[0], r[1], r[2], r[3], vals[i], 0xCC090B14, cols[i], UiDrawHelper.brighten(cols[i], 0.65f),
                hover ? 0xFFFFFFFF : 0x557788AA
            );
            UiDrawHelper.drawRightAlignedText(g, this.font, Math.round(vals[i] * 100.0f) + "%", dx + dw - 12, r[1] - 1, 0xFFFFFFFF, false);
        }

        int offY = optOffsetMinusRect[1];
        UiDrawHelper.drawText(g, this.font, "Audio Offset", dx + 12, offY + 2, 0xFFD0DCF4, false);
        drawDrawerBtn(g, optOffsetMinusRect, "-5ms", mouseX, mouseY, 0xFF2A3A60, 0xFF1B2642);
        drawDrawerBtn(g, optOffsetPlusRect, "+5ms", mouseX, mouseY, 0xFF2A3A60, 0xFF1B2642);
        int midX = (optOffsetMinusRect[0] + optOffsetMinusRect[2] + optOffsetPlusRect[0]) / 2;
        UiDrawHelper.drawCenteredText(g, this.font, String.format("%+.0f ms", cfg.audioOffsetMs), midX, offY + 2, 0xFFFFDD66);

        drawToggleChip(g, optToggleErrorBarRect, "Hit Error", cfg.showHitErrorBar, mouseX, mouseY);
        drawToggleChip(g, optToggleKeyOverlayRect, "Key Overlay", cfg.showKeyOverlay, mouseX, mouseY);
        drawToggleChip(g, optToggleMouseRect, "Mouse Clicks", !cfg.disableMouseButtons, mouseX, mouseY);
        drawToggleChip(g, optToggleBorderRect, "Playfield Border", cfg.showPlayfieldBorder, mouseX, mouseY);
        drawToggleChip(g, optToggleVideoRect, "Video BG", cfg.enableVideoBackgrounds, mouseX, mouseY);

        int deletedBuiltins = OsuClientRuntime.getLibrary().getDeletedBuiltinCount();
        String restoreLabel = "Restore Built-ins (" + deletedBuiltins + ")";
        if (deletedBuiltins > 0) {
            drawDrawerBtn(g, optRestoreBuiltinsRect, restoreLabel, mouseX, mouseY, 0xFF1F6E52, 0xFF144B38);
        } else {
            UiDrawHelper.drawPanel(
                g, optRestoreBuiltinsRect[0], optRestoreBuiltinsRect[1], optRestoreBuiltinsRect[2], optRestoreBuiltinsRect[3],
                0x881A2032, 0x88111524, 0x44556688
            );
            UiDrawHelper.drawCenteredText(
                g, this.font, restoreLabel,
                optRestoreBuiltinsRect[0] + optRestoreBuiltinsRect[2] / 2,
                optRestoreBuiltinsRect[1] + (optRestoreBuiltinsRect[3] - this.font.lineHeight) / 2 + 1,
                0xFF7B89A8
            );
        }

        drawDrawerBtn(g, optBeatmapFolderRect, "Beatmaps Folder", mouseX, mouseY, 0xFF28385C, 0xFF1A243E);
        drawDrawerBtn(g, optBeatmapReloadRect, "Reload Maps", mouseX, mouseY, 0xFF244454, 0xFF162C38);
    }

    private void drawToggleChip(GuiGraphicsExtractor g, int[] r, String label, boolean on, int mouseX, int mouseY) {
        boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, r[0], r[1], r[2], r[3]);
        int top = on ? 0xDD1F5A46 : 0xCC2A1A2C;
        int bot = on ? 0xDD143B2E : 0xCC1B1020;
        int border = hover ? 0xFFFFFFFF : (on ? 0xFF55EEAA : 0x88FF6688);
        UiDrawHelper.drawPanel(g, r[0], r[1], r[2], r[3], top, bot, border);
        UiDrawHelper.drawCenteredText(
            g, this.font, label + ": " + (on ? "ON" : "OFF"),
            r[0] + r[2] / 2, r[1] + (r[3] - this.font.lineHeight) / 2 + 1, on ? 0xFFD8FFEE : 0xFFFFC8D2
        );
    }

    private void drawDrawerBtn(GuiGraphicsExtractor g, int[] r, String label, int mouseX, int mouseY, int topCol, int botCol) {
        boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, r[0], r[1], r[2], r[3]);
        UiDrawHelper.drawPanel(
            g, r[0], r[1], r[2], r[3],
            hover ? UiDrawHelper.brighten(topCol, 1.2f) : topCol,
            hover ? UiDrawHelper.brighten(botCol, 1.15f) : botCol,
            hover ? 0xFFFFFFFF : 0x8888A0CC
        );
        UiDrawHelper.drawCenteredText(
            g, this.font, label, r[0] + r[2] / 2, r[1] + (r[3] - this.font.lineHeight) / 2 + 1, 0xFFFFFFFF
        );
    }

    private void renderToast(GuiGraphicsExtractor g) {
        if (toastMessage == null) {
            return;
        }
        long remaining = toastExpireMs - System.currentTimeMillis();
        if (remaining <= 0L) {
            toastMessage = null;
            return;
        }
        float alpha = remaining < 500L ? (remaining / 500.0f) : 1.0f;
        int w = Math.min(this.width - 24, this.font.width(toastMessage) + 24);
        int h = 20;
        int x = (this.width - w) / 2;
        int y = this.height - bottomBarH - 28;
        UiDrawHelper.drawPanel(
            g, x, y, w, h,
            UiDrawHelper.withAlpha(0xFF141A30, alpha * 0.94f),
            UiDrawHelper.withAlpha(0xFF0C1020, alpha * 0.96f),
            UiDrawHelper.withAlpha(toastBorderColor, alpha)
        );
        UiDrawHelper.drawCenteredText(
            g, this.font, toastMessage, x + w / 2, y + (h - this.font.lineHeight) / 2 + 1,
            UiDrawHelper.withAlpha(0xFFFFFFFF, alpha)
        );
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        double mx = event.x();
        double my = event.y();

        // 1. Delete Confirmation Modal consumes all mouse clicks while open
        if (pendingDelete != null) {
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
                if (UiDrawHelper.hitTest(mx, my, delSetBtnRect[0], delSetBtnRect[1], delSetBtnRect[2], delSetBtnRect[3])) {
                    executeDelete(false);
                    return true;
                }
                if (pendingDelete.canDeleteDiffOnly()
                    && UiDrawHelper.hitTest(mx, my, delDiffBtnRect[0], delDiffBtnRect[1], delDiffBtnRect[2], delDiffBtnRect[3])) {
                    executeDelete(true);
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, delCancelBtnRect[0], delCancelBtnRect[1], delCancelBtnRect[2], delCancelBtnRect[3])
                    || !UiDrawHelper.hitTest(mx, my, delModalRect[0], delModalRect[1], delModalRect[2], delModalRect[3])) {
                    pendingDelete = null;
                    OsuClientRuntime.playUiClick();
                    return true;
                }
            }
            return true;
        }

        // 2. Floating Sort Dropdown takes priority over carousel clicks
        if (sortDropdownOpen) {
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
                if (UiDrawHelper.hitTest(mx, my, sortDropdownRect[0], sortDropdownRect[1], sortDropdownRect[2], sortDropdownRect[3])) {
                    int idx = (int) Math.floor((my - (sortDropdownRect[1] + 4)) / 16.0);
                    if (idx >= 0 && idx < ALL_SORT_MODES.length) {
                        selectSortMode(ALL_SORT_MODES[idx]);
                    }
                    sortDropdownOpen = false;
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, sortModeBtnRect[0], sortModeBtnRect[1], sortModeBtnRect[2], sortModeBtnRect[3])) {
                    sortDropdownOpen = false;
                    OsuClientRuntime.playUiClick();
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, sortDirBtnRect[0], sortDirBtnRect[1], sortDirBtnRect[2], sortDirBtnRect[3])) {
                    toggleSortDirection();
                    return true;
                }
            }
            sortDropdownOpen = false;
            return true;
        }

        // 3. Right-click on any beatmapset / difficulty card triggers safe delete workflow
        if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
            if (activeDrawer == DrawerMode.NONE && UiDrawHelper.hitTest(mx, my, listX, listY, listW, listH)) {
                CarouselRow hit = rowAtMouseY(my);
                if (hit instanceof SetHeaderRow header) {
                    BeatmapSetGroup grp = header.group();
                    BeatmapSummary diff = (selectedBeatmap != null && grp.difficulties().stream().anyMatch(d -> d.id().equals(selectedBeatmap.id())))
                        ? selectedBeatmap
                        : grp.representative();
                    requestDelete(grp, diff);
                    return true;
                }
                if (hit instanceof DiffChildRow child) {
                    requestDelete(child.group(), child.difficulty());
                    return true;
                }
            }
            return super.mouseClicked(event, isDoubleClick);
        }

        if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) {
            return super.mouseClicked(event, isDoubleClick);
        }

        // 4. Bottom bar drawer toggles
        if (UiDrawHelper.hitTest(mx, my, modsBtnRect[0], modsBtnRect[1], modsBtnRect[2], modsBtnRect[3])) {
            toggleDrawer(DrawerMode.MODS);
            return true;
        }
        if (UiDrawHelper.hitTest(mx, my, skinsBtnRect[0], skinsBtnRect[1], skinsBtnRect[2], skinsBtnRect[3])) {
            toggleDrawer(DrawerMode.SKINS);
            return true;
        }
        if (UiDrawHelper.hitTest(mx, my, optionsBtnRect[0], optionsBtnRect[1], optionsBtnRect[2], optionsBtnRect[3])) {
            toggleDrawer(DrawerMode.OPTIONS);
            return true;
        }

        // 5. Active drawer clicks
        if (activeDrawer != DrawerMode.NONE) {
            if (UiDrawHelper.hitTest(mx, my, drawerCloseRect[0], drawerCloseRect[1], drawerCloseRect[2], drawerCloseRect[3])) {
                OsuClientRuntime.playUiClick();
                activeDrawer = DrawerMode.NONE;
                saveConfigIfDirty();
                return true;
            }
            if (!UiDrawHelper.hitTest(mx, my, drawerRect[0], drawerRect[1], drawerRect[2], drawerRect[3])) {
                activeDrawer = DrawerMode.NONE;
                saveConfigIfDirty();
                return true;
            }
            return handleDrawerClick(mx, my);
        }

        // 6. Sort Bar buttons
        if (UiDrawHelper.hitTest(mx, my, sortModeBtnRect[0], sortModeBtnRect[1], sortModeBtnRect[2], sortModeBtnRect[3])) {
            sortDropdownOpen = !sortDropdownOpen;
            searchFocused = false;
            OsuClientRuntime.playUiClick();
            return true;
        }
        if (UiDrawHelper.hitTest(mx, my, sortDirBtnRect[0], sortDirBtnRect[1], sortDirBtnRect[2], sortDirBtnRect[3])) {
            toggleSortDirection();
            return true;
        }

        // 7. Search bar focus / clear
        if (!searchQuery.isEmpty() && UiDrawHelper.hitTest(mx, my, searchClearRect[0], searchClearRect[1], searchClearRect[2], searchClearRect[3])) {
            searchQuery = "";
            searchFocused = false;
            rebuildCarouselRows(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
            OsuClientRuntime.playUiClick();
            return true;
        }
        if (UiDrawHelper.hitTest(mx, my, searchRect[0], searchRect[1], searchRect[2], searchRect[3])) {
            searchFocused = true;
            return true;
        }
        searchFocused = false;

        // 8. Play cookie button
        if (isInsidePlayCookie(mx, my)) {
            launchSelected();
            return true;
        }

        // 9. Bottom bar Back, Random, Delete
        if (UiDrawHelper.hitTest(mx, my, backBtnRect[0], backBtnRect[1], backBtnRect[2], backBtnRect[3])) {
            OsuClientRuntime.playUiClick();
            onClose();
            return true;
        }
        if (UiDrawHelper.hitTest(mx, my, randomBtnRect[0], randomBtnRect[1], randomBtnRect[2], randomBtnRect[3])) {
            pickRandomBeatmap();
            return true;
        }
        if (UiDrawHelper.hitTest(mx, my, deleteBtnRect[0], deleteBtnRect[1], deleteBtnRect[2], deleteBtnRect[3])) {
            requestDelete(selectedGroup, selectedBeatmap);
            return true;
        }

        // 10. Right Beatmap Carousel click / double-click
        if (UiDrawHelper.hitTest(mx, my, listX, listY, listW, listH)) {
            CarouselRow hit = rowAtMouseY(my);
            if (hit != null) {
                handleCarouselRowClick(hit, isDoubleClick);
                return true;
            }
        }

        return super.mouseClicked(event, isDoubleClick);
    }

    private void handleCarouselRowClick(CarouselRow row, boolean isDoubleClick) {
        long now = System.currentTimeMillis();
        if (row instanceof SetHeaderRow header) {
            BeatmapSetGroup grp = header.group();
            String key = "set:" + grp.setId();
            boolean rapidSecond = key.equals(lastClickedKey) && (now - lastRowClickMs < 400L);
            lastClickedKey = key;
            lastRowClickMs = now;

            if (grp.difficulties().size() == 1) {
                BeatmapSummary only = grp.difficulties().get(0);
                boolean alreadySelected = selectedBeatmap != null && only.id().equals(selectedBeatmap.id()) && grp.setId().equals(expandedSetId);
                if (alreadySelected || isDoubleClick || rapidSecond) {
                    selectBeatmap(grp, only, false);
                    launchSelected();
                } else {
                    expandedSetId = grp.setId();
                    selectBeatmap(grp, only, true);
                    rebuildCarouselRows(only.id(), false);
                    OsuClientRuntime.playUiClick();
                }
            } else {
                if (!grp.setId().equals(expandedSetId)) {
                    expandedSetId = grp.setId();
                    BeatmapSummary pick = grp.representative() != null ? grp.representative() : grp.difficulties().get(0);
                    selectBeatmap(grp, pick, true);
                    rebuildCarouselRows(pick.id(), false);
                    OsuClientRuntime.playUiClick();
                } else {
                    expandedSetId = null;
                    rebuildCarouselRows(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
                    OsuClientRuntime.playUiClick();
                }
            }
        } else if (row instanceof DiffChildRow child) {
            BeatmapSummary diff = child.difficulty();
            String key = "diff:" + diff.id();
            boolean rapidSecond = key.equals(lastClickedKey) && (now - lastRowClickMs < 400L);
            lastClickedKey = key;
            lastRowClickMs = now;

            boolean alreadySelected = selectedBeatmap != null && diff.id().equals(selectedBeatmap.id());
            if (alreadySelected || isDoubleClick || rapidSecond) {
                selectBeatmap(child.group(), diff, false);
                launchSelected();
            } else {
                selectBeatmap(child.group(), diff, true);
                OsuClientRuntime.playUiClick();
            }
        }
    }

    private boolean handleDrawerClick(double mx, double my) {
        switch (activeDrawer) {
            case MODS -> {
                for (int i = 0; i < DISPLAY_MODS.length; i++) {
                    int[] r = modTileRects[i];
                    if (UiDrawHelper.hitTest(mx, my, r[0], r[1], r[2], r[3])) {
                        OsuClientRuntime.setSelectedMods(OsuClientRuntime.getSelectedMods().toggle(DISPLAY_MODS[i]));
                        OsuClientRuntime.playUiClick();
                        return true;
                    }
                }
                if (UiDrawHelper.hitTest(mx, my, modResetRect[0], modResetRect[1], modResetRect[2], modResetRect[3])) {
                    OsuClientRuntime.setSelectedMods(ModSet.empty());
                    OsuClientRuntime.playUiClick();
                    return true;
                }
                return true;
            }
            case SKINS -> {
                if (UiDrawHelper.hitTest(mx, my, skinFolderBtnRect[0], skinFolderBtnRect[1], skinFolderBtnRect[2], skinFolderBtnRect[3])) {
                    OsuClientRuntime.playUiClick();
                    OsuClientRuntime.openSkinsFolder();
                    showToast("Opened osu_skins folder", 0xFFAA88FF);
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, skinReloadBtnRect[0], skinReloadBtnRect[1], skinReloadBtnRect[2], skinReloadBtnRect[3])) {
                    OsuClientRuntime.playUiClick();
                    int count = OsuClientRuntime.reloadSkins();
                    showToast("Reloaded " + count + " skin(s)", 0xFF66EEAA);
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, skinListViewport[0], skinListViewport[1], skinListViewport[2], skinListViewport[3])) {
                    List<SkinDescriptor> skins = OsuClientRuntime.getSkinManager().listAll();
                    int rowStride = 34;
                    double relY = (my - (skinListViewport[1] + 4)) + skinScrollOffset;
                    int idx = (int) Math.floor(relY / rowStride);
                    if (relY >= 0.0 && idx >= 0 && idx < skins.size() && (relY - idx * rowStride) <= 30.0) {
                        SkinDescriptor picked = OsuClientRuntime.selectSkin(skins.get(idx).id());
                        OsuClientRuntime.playUiClick();
                        showToast("Skin applied: " + picked.name(), 0xFFAA88FF);
                    }
                    return true;
                }
                return true;
            }
            case OPTIONS -> {
                for (int i = 0; i < 4; i++) {
                    int[] r = optSliderRects[i];
                    if (UiDrawHelper.hitTest(mx, my, r[0] - 3, r[1] - 3, r[2] + 6, r[3] + 6)) {
                        activeOptionSlider = i;
                        updateOptionSliderFromMouse(i, mx);
                        OsuClientRuntime.playUiClick();
                        return true;
                    }
                }
                if (UiDrawHelper.hitTest(mx, my, optOffsetMinusRect[0], optOffsetMinusRect[1], optOffsetMinusRect[2], optOffsetMinusRect[3])) {
                    adjustOffset(-5.0);
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optOffsetPlusRect[0], optOffsetPlusRect[1], optOffsetPlusRect[2], optOffsetPlusRect[3])) {
                    adjustOffset(5.0);
                    return true;
                }
                OsuConfig cfg = OsuClientRuntime.getConfig();
                if (UiDrawHelper.hitTest(mx, my, optToggleErrorBarRect[0], optToggleErrorBarRect[1], optToggleErrorBarRect[2], optToggleErrorBarRect[3])) {
                    cfg.showHitErrorBar = !cfg.showHitErrorBar;
                    commitConfigToggle();
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optToggleKeyOverlayRect[0], optToggleKeyOverlayRect[1], optToggleKeyOverlayRect[2], optToggleKeyOverlayRect[3])) {
                    cfg.showKeyOverlay = !cfg.showKeyOverlay;
                    commitConfigToggle();
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optToggleMouseRect[0], optToggleMouseRect[1], optToggleMouseRect[2], optToggleMouseRect[3])) {
                    cfg.disableMouseButtons = !cfg.disableMouseButtons;
                    commitConfigToggle();
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optToggleBorderRect[0], optToggleBorderRect[1], optToggleBorderRect[2], optToggleBorderRect[3])) {
                    cfg.showPlayfieldBorder = !cfg.showPlayfieldBorder;
                    commitConfigToggle();
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optToggleVideoRect[0], optToggleVideoRect[1], optToggleVideoRect[2], optToggleVideoRect[3])) {
                    cfg.enableVideoBackgrounds = !cfg.enableVideoBackgrounds;
                    commitConfigToggle();
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optRestoreBuiltinsRect[0], optRestoreBuiltinsRect[1], optRestoreBuiltinsRect[2], optRestoreBuiltinsRect[3])) {
                    BeatmapLibrary lib = OsuClientRuntime.getLibrary();
                    if (lib.getDeletedBuiltinCount() > 0) {
                        try {
                            int restored = lib.restoreBuiltinMaps();
                            OsuClientRuntime.playUiClick();
                            refreshBeatmapGroups(selectedBeatmap != null ? selectedBeatmap.id() : null, selectedBeatmap == null);
                            showToast("Restored " + restored + " built-in song(s)", 0xFF55EEAA);
                        } catch (Exception e) {
                            McOsuMod.LOGGER.warn("Failed to restore built-in songs: {}", e.getMessage());
                            showToast("Restore failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()), 0xFFFF5566);
                        }
                    }
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optBeatmapFolderRect[0], optBeatmapFolderRect[1], optBeatmapFolderRect[2], optBeatmapFolderRect[3])) {
                    OsuClientRuntime.playUiClick();
                    OsuClientRuntime.openBeatmapsFolder();
                    showToast("Opened osu_beatmaps folder", 0xFF66AAFF);
                    return true;
                }
                if (UiDrawHelper.hitTest(mx, my, optBeatmapReloadRect[0], optBeatmapReloadRect[1], optBeatmapReloadRect[2], optBeatmapReloadRect[3])) {
                    OsuClientRuntime.playUiClick();
                    int count = OsuClientRuntime.reloadLibrary();
                    refreshBeatmapGroups(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
                    showToast("Reloaded " + count + " beatmap(s) & skins", 0xFF55EEAA);
                    return true;
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void selectSortMode(BeatmapSortMode mode) {
        if (mode == null) {
            return;
        }
        this.sortMode = mode;
        OsuConfig cfg = OsuClientRuntime.getConfig();
        cfg.beatmapSortMode = mode.name();
        configDirty = true;
        saveConfigIfDirty();
        OsuClientRuntime.playUiClick();
        refreshBeatmapGroups(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
    }

    private void toggleSortDirection() {
        this.sortAscending = !this.sortAscending;
        OsuConfig cfg = OsuClientRuntime.getConfig();
        cfg.beatmapSortAscending = this.sortAscending;
        configDirty = true;
        saveConfigIfDirty();
        OsuClientRuntime.playUiClick();
        refreshBeatmapGroups(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
    }

    private void requestDelete(BeatmapSetGroup group, BeatmapSummary diff) {
        if (group == null) {
            return;
        }
        boolean canDiffOnly = diff != null
            && group.difficulties().size() > 1
            && OsuClientRuntime.getLibrary().canDeleteDifficultyIndividually(diff);
        this.pendingDelete = new DeleteTarget(group, diff, canDiffOnly);
        this.sortDropdownOpen = false;
        this.activeDrawer = DrawerMode.NONE;
        OsuClientRuntime.playUiClick();
    }

    private void executeDelete(boolean diffOnly) {
        DeleteTarget target = this.pendingDelete;
        this.pendingDelete = null;
        if (target == null) {
            return;
        }

        // Compute adjacent surviving beatmap ID BEFORE deleting so selection never goes OOB
        String nextPreferredId = findAdjacentSurvivingBeatmapId(target, diffOnly);

        // Stop preview & release file handles (audio + background caches) cleanly before disk deletion
        previewToken.incrementAndGet();
        previewingBeatmapId = null;
        OsuClientRuntime.prepareForBeatmapDelete();

        try {
            BeatmapLibrary lib = OsuClientRuntime.getLibrary();
            boolean deleted;
            String deletedLabel;
            if (diffOnly && target.difficulty() != null) {
                deleted = lib.deleteDifficulty(target.difficulty());
                deletedLabel = target.group().title() + " [" + target.difficulty().metadata().displayVersion() + "]";
            } else {
                deleted = lib.deleteBeatmapSet(target.group());
                deletedLabel = target.group().title();
                if (target.group().setId().equals(expandedSetId)) {
                    expandedSetId = null;
                }
            }

            if (deleted) {
                OsuClientRuntime.playUiClick();
                refreshBeatmapGroups(nextPreferredId, true);
                showToast("Deleted: " + deletedLabel, 0xFF66EEAA);
            } else {
                showToast("Could not delete beatmap", 0xFFFFBB44);
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Failed to delete beatmap: {}", e.getMessage());
            showToast("Delete failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()), 0xFFFF5566);
            refreshBeatmapGroups(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
        }
    }

    private String findAdjacentSurvivingBeatmapId(DeleteTarget target, boolean diffOnly) {
        if (diffOnly && target.difficulty() != null) {
            List<BeatmapSummary> diffs = target.group().difficulties();
            if (diffs.size() > 1) {
                for (int i = 0; i < diffs.size(); i++) {
                    if (diffs.get(i).id().equals(target.difficulty().id())) {
                        int adj = (i + 1 < diffs.size()) ? (i + 1) : (i - 1);
                        return diffs.get(adj).id();
                    }
                }
            }
        }
        for (int i = 0; i < allGroups.size(); i++) {
            if (allGroups.get(i).setId().equals(target.group().setId())) {
                if (i + 1 < allGroups.size() && !allGroups.get(i + 1).difficulties().isEmpty()) {
                    return allGroups.get(i + 1).difficulties().get(0).id();
                }
                if (i - 1 >= 0 && !allGroups.get(i - 1).difficulties().isEmpty()) {
                    return allGroups.get(i - 1).difficulties().get(0).id();
                }
                break;
            }
        }
        return null;
    }

    private void commitConfigToggle() {
        configDirty = true;
        saveConfigIfDirty();
        OsuClientRuntime.playUiClick();
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (activeOptionSlider != OPT_SLIDER_NONE && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            updateOptionSliderFromMouse(activeOptionSlider, event.x());
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (activeOptionSlider != OPT_SLIDER_NONE) {
            activeOptionSlider = OPT_SLIDER_NONE;
            saveConfigIfDirty();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (pendingDelete != null || sortDropdownOpen) {
            return true;
        }
        if (activeDrawer == DrawerMode.SKINS) {
            skinScrollOffset -= scrollY * 34.0;
            return true;
        }
        if (activeDrawer == DrawerMode.NONE && !visibleRows.isEmpty()) {
            targetScrollOffset -= scrollY * 44.0;
            clampScroll();
            return true;
        }
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int scancode = event.key();
        if (scancode == InputConstants.KEY_ESCAPE) {
            if (pendingDelete != null) {
                pendingDelete = null;
                OsuClientRuntime.playUiClick();
                return true;
            }
            if (sortDropdownOpen) {
                sortDropdownOpen = false;
                OsuClientRuntime.playUiClick();
                return true;
            }
            if (activeDrawer != DrawerMode.NONE) {
                activeDrawer = DrawerMode.NONE;
                saveConfigIfDirty();
                OsuClientRuntime.playUiClick();
                return true;
            }
            if (!searchQuery.isEmpty()) {
                searchQuery = "";
                searchFocused = false;
                rebuildCarouselRows(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
                return true;
            }
            onClose();
            return true;
        }
        if (pendingDelete != null) {
            return true;
        }
        if (scancode == InputConstants.KEY_F1) {
            sortDropdownOpen = false;
            toggleDrawer(DrawerMode.MODS);
            return true;
        }
        if (scancode == InputConstants.KEY_F2 && activeDrawer == DrawerMode.NONE) {
            sortDropdownOpen = false;
            pickRandomBeatmap();
            return true;
        }
        if (activeDrawer != DrawerMode.NONE || sortDropdownOpen) {
            return true;
        }
        if (scancode == InputConstants.KEY_DELETE && !searchFocused) {
            requestDelete(selectedGroup, selectedBeatmap);
            return true;
        }
        if (scancode == InputConstants.KEY_BACKSPACE && !searchQuery.isEmpty()) {
            searchQuery = searchQuery.substring(0, searchQuery.length() - 1);
            rebuildCarouselRows(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
            return true;
        }
        if (scancode == InputConstants.KEY_UP) {
            stepSelection(-1);
            return true;
        }
        if (scancode == InputConstants.KEY_DOWN) {
            stepSelection(1);
            return true;
        }
        if (scancode == InputConstants.KEY_RETURN || (scancode == InputConstants.KEY_SPACE && !searchFocused && searchQuery.isEmpty())) {
            launchSelected();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (activeDrawer != DrawerMode.NONE || pendingDelete != null || sortDropdownOpen) {
            return false;
        }
        if (event.isAllowedChatCharacter()) {
            String s = event.codepointAsString();
            if (!s.isEmpty() && searchQuery.length() < 40) {
                if (s.equals(" ") && searchQuery.isEmpty() && !searchFocused) {
                    return false;
                }
                searchFocused = true;
                searchQuery += s;
                rebuildCarouselRows(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
                return true;
            }
        }
        return super.charTyped(event);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        List<Path> oskFiles = new ArrayList<>();
        List<Path> beatmapFiles = new ArrayList<>();
        for (Path p : paths) {
            if (p == null) {
                continue;
            }
            Path fn = p.getFileName();
            String name = fn != null ? fn.toString().toLowerCase(Locale.ROOT) : "";
            if (name.endsWith(".osk")) {
                oskFiles.add(p);
            } else {
                beatmapFiles.add(p);
            }
        }

        StringBuilder feedback = new StringBuilder();
        int border = 0xFF55EE88;

        SkinDescriptor lastImportedSkin = null;
        for (Path osk : oskFiles) {
            try {
                Optional<SkinDescriptor> imported = OsuClientRuntime.getSkinManager().importOsk(osk);
                if (imported.isPresent()) {
                    lastImportedSkin = OsuClientRuntime.selectSkin(imported.get().id());
                }
            } catch (Exception e) {
                McOsuMod.LOGGER.warn("Failed to import .osk skin {}: {}", osk, e.getMessage());
            }
        }
        if (lastImportedSkin != null) {
            OsuClientRuntime.playUiClick();
            feedback.append("Skin imported & applied: ").append(lastImportedSkin.name());
            border = 0xFFAA88FF;
        }

        if (!beatmapFiles.isEmpty()) {
            try {
                int importedMaps = OsuClientRuntime.getLibrary().importFiles(beatmapFiles);
                if (importedMaps > 0) {
                    OsuClientRuntime.playUiClick();
                    refreshBeatmapGroups(selectedBeatmap != null ? selectedBeatmap.id() : null, false);
                    if (!feedback.isEmpty()) {
                        feedback.append("  |  ");
                    }
                    feedback.append("Imported ").append(importedMaps).append(" beatmap(s)!");
                }
            } catch (Exception e) {
                McOsuMod.LOGGER.warn("Failed to import dropped beatmaps: {}", e.getMessage());
                if (feedback.isEmpty()) {
                    feedback.append("Import failed: ").append(e.getMessage());
                    border = 0xFFFF5566;
                }
            }
        }

        if (feedback.isEmpty()) {
            showToast("No .osz/.osu beatmaps or .osk skins found", 0xFFFFBB44);
        } else {
            showToast(feedback.toString(), border);
        }
    }

    @Override
    public void onClose() {
        stopPreview();
        saveConfigIfDirty();
        OsuClientRuntime.ensureOsCursorVisible();
        this.minecraft.gui.setScreen(null);
    }

    @Override
    public void removed() {
        stopPreview();
        saveConfigIfDirty();
        OsuClientRuntime.ensureOsCursorVisible();
        super.removed();
    }

    // --- Autotest Helpers ---

    public void openSkinPickerForAutotest() {
        this.sortDropdownOpen = false;
        this.pendingDelete = null;
        this.activeDrawer = DrawerMode.SKINS;
        this.skinScrollOffset = 0.0;
    }

    public void closeDrawerForAutotest() {
        this.activeDrawer = DrawerMode.NONE;
    }

    // --- Beatmapset Grouping, Sorting & Selection Logic ---

    private void refreshBeatmapGroups(String preferredBeatmapId, boolean startPreview) {
        ScoreStore store = OsuClientRuntime.getScoreStore();
        allGroups = OsuClientRuntime.getLibrary().listGrouped(
            sortMode,
            sortAscending,
            id -> store.getBest(id).map(ScoreRecord::bestGrade)
        );
        rebuildCarouselRows(preferredBeatmapId, startPreview);
    }

    private void rebuildCarouselRows(String preferredBeatmapId, boolean startPreview) {
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        boolean filtering = !q.isEmpty();

        List<BeatmapSetGroup> matchingGroups = new ArrayList<>();
        List<List<BeatmapSummary>> matchingDiffsPerGroup = new ArrayList<>();

        for (BeatmapSetGroup grp : allGroups) {
            if (!filtering) {
                matchingGroups.add(grp);
                matchingDiffsPerGroup.add(grp.difficulties());
                continue;
            }
            boolean setMetaMatch = groupMetaMatches(grp, q);
            List<BeatmapSummary> diffMatches = new ArrayList<>();
            for (BeatmapSummary d : grp.difficulties()) {
                if (setMetaMatch || diffMatchesQuery(d, q)) {
                    diffMatches.add(d);
                }
            }
            if (!diffMatches.isEmpty()) {
                matchingGroups.add(grp);
                matchingDiffsPerGroup.add(diffMatches);
            }
        }

        if (matchingGroups.isEmpty()) {
            visibleRows = List.of();
            selectedGroup = null;
            selectedBeatmap = null;
            if (allGroups.isEmpty()) {
                expandedSetId = null;
                OsuClientRuntime.setLastSelectedBeatmapId(null);
                OsuClientRuntime.getBackgroundCache().clear();
            }
            scrollOffset = 0.0;
            targetScrollOffset = 0.0;
            return;
        }

        BeatmapSetGroup chosenGroup = null;
        BeatmapSummary chosenDiff = null;
        if (preferredBeatmapId != null) {
            outer:
            for (int gi = 0; gi < matchingGroups.size(); gi++) {
                for (BeatmapSummary d : matchingDiffsPerGroup.get(gi)) {
                    if (preferredBeatmapId.equals(d.id())) {
                        chosenGroup = matchingGroups.get(gi);
                        chosenDiff = d;
                        break outer;
                    }
                }
            }
        }
        if (chosenGroup == null) {
            chosenGroup = matchingGroups.get(0);
            chosenDiff = matchingDiffsPerGroup.get(0).get(0);
        }

        if (!filtering && expandedSetId == null && chosenGroup.difficulties().size() == 1) {
            expandedSetId = chosenGroup.setId();
        } else if (!filtering && expandedSetId != null) {
            boolean stillExists = false;
            for (BeatmapSetGroup g : matchingGroups) {
                if (g.setId().equals(expandedSetId)) {
                    stillExists = true;
                    break;
                }
            }
            if (!stillExists) {
                expandedSetId = chosenGroup.setId();
            }
        }

        List<CarouselRow> rows = new ArrayList<>();
        for (int gi = 0; gi < matchingGroups.size(); gi++) {
            BeatmapSetGroup grp = matchingGroups.get(gi);
            List<BeatmapSummary> diffs = matchingDiffsPerGroup.get(gi);
            boolean hasVideo = false;
            for (BeatmapSummary d : grp.difficulties()) {
                if (d.hasVideo()) {
                    hasVideo = true;
                    break;
                }
            }
            boolean isExpanded = filtering
                ? (diffs.size() > 1 || grp.setId().equals(expandedSetId))
                : grp.setId().equals(expandedSetId);

            rows.add(new SetHeaderRow(grp, isExpanded, hasVideo, diffs.size()));
            if (isExpanded && diffs.size() > 1) {
                for (BeatmapSummary d : diffs) {
                    rows.add(new DiffChildRow(grp, d));
                }
            }
        }

        this.visibleRows = rows;
        selectBeatmap(chosenGroup, chosenDiff, startPreview);
        ensureSelectedVisible();
    }

    private void selectBeatmap(BeatmapSetGroup group, BeatmapSummary map, boolean startPreview) {
        this.selectedGroup = group;
        this.selectedBeatmap = map;
        if (map != null) {
            OsuClientRuntime.setLastSelectedBeatmapId(map.id());
            OsuClientRuntime.getBackgroundCache().request(map);
            if (startPreview) {
                startPreviewFor(map);
            }
        }
    }

    private void stepSelection(int delta) {
        if (allGroups.isEmpty()) {
            return;
        }
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        boolean filtering = !q.isEmpty();
        List<BeatmapSetGroup> ownerGroups = new ArrayList<>();
        List<BeatmapSummary> flatDiffs = new ArrayList<>();
        for (BeatmapSetGroup grp : allGroups) {
            boolean setMatch = !filtering || groupMetaMatches(grp, q);
            for (BeatmapSummary d : grp.difficulties()) {
                if (setMatch || diffMatchesQuery(d, q)) {
                    ownerGroups.add(grp);
                    flatDiffs.add(d);
                }
            }
        }
        if (flatDiffs.isEmpty()) {
            return;
        }
        int curIdx = 0;
        if (selectedBeatmap != null) {
            for (int i = 0; i < flatDiffs.size(); i++) {
                if (selectedBeatmap.id().equals(flatDiffs.get(i).id())) {
                    curIdx = i;
                    break;
                }
            }
        }
        int nextIdx = Math.floorMod(curIdx + delta, flatDiffs.size());
        BeatmapSetGroup nextGrp = ownerGroups.get(nextIdx);
        BeatmapSummary nextDiff = flatDiffs.get(nextIdx);
        expandedSetId = nextGrp.setId();
        rebuildCarouselRows(nextDiff.id(), true);
        OsuClientRuntime.playUiHover();
    }

    private void pickRandomBeatmap() {
        if (allGroups.isEmpty()) {
            return;
        }
        OsuClientRuntime.playUiClick();
        BeatmapSetGroup grp = allGroups.get(ThreadLocalRandom.current().nextInt(allGroups.size()));
        List<BeatmapSummary> diffs = grp.difficulties();
        BeatmapSummary diff = diffs.get(ThreadLocalRandom.current().nextInt(diffs.size()));
        searchQuery = "";
        searchFocused = false;
        expandedSetId = grp.setId();
        rebuildCarouselRows(diff.id(), true);
    }

    private void toggleDrawer(DrawerMode mode) {
        OsuClientRuntime.playUiClick();
        sortDropdownOpen = false;
        if (activeDrawer == mode) {
            activeDrawer = DrawerMode.NONE;
            saveConfigIfDirty();
        } else {
            activeDrawer = mode;
            searchFocused = false;
        }
    }

    private CarouselRow rowAtMouseY(double mouseY) {
        boolean compact = this.height < 275;
        double relY = (mouseY - (listY + 5)) + scrollOffset;
        if (relY < 0.0) {
            return null;
        }
        double y = 0.0;
        for (CarouselRow row : visibleRows) {
            int rh = row.rowHeight(compact);
            if (relY >= y && relY <= y + rh) {
                return row;
            }
            y += rh + rowGap;
        }
        return null;
    }

    private double totalCarouselContentHeight() {
        boolean compact = this.height < 275;
        // Extra ~44px bottom scroll padding lifts the final card cleanly above the bottom-right PLAY! cookie
        double h = 78.0;
        for (CarouselRow row : visibleRows) {
            h += row.rowHeight(compact) + rowGap;
        }
        return h;
    }

    private double maxScrollOffset() {
        return Math.max(0.0, totalCarouselContentHeight() - listH);
    }

    private void clampScroll() {
        double max = maxScrollOffset();
        targetScrollOffset = Math.clamp(targetScrollOffset, 0.0, max);
        scrollOffset = Math.clamp(scrollOffset, 0.0, max);
    }

    private void ensureSelectedVisible() {
        if (selectedBeatmap == null || visibleRows.isEmpty()) {
            clampScroll();
            return;
        }
        boolean compact = this.height < 275;
        double y = 0.0;
        for (CarouselRow row : visibleRows) {
            int rh = row.rowHeight(compact);
            boolean match = (row instanceof DiffChildRow c && c.difficulty().id().equals(selectedBeatmap.id()))
                || (row instanceof SetHeaderRow h && h.group().difficulties().size() == 1 && h.group().difficulties().get(0).id().equals(selectedBeatmap.id()));
            if (match) {
                if (y < targetScrollOffset) {
                    targetScrollOffset = y;
                } else if (y + rh + 48 > targetScrollOffset + listH) {
                    targetScrollOffset = y + rh + 48 - listH;
                }
                break;
            }
            y += rh + rowGap;
        }
        clampScroll();
    }

    private int countVisibleSets() {
        int c = 0;
        for (CarouselRow r : visibleRows) {
            if (r instanceof SetHeaderRow) {
                c++;
            }
        }
        return c;
    }

    private static boolean groupMetaMatches(BeatmapSetGroup g, String q) {
        return g.title().toLowerCase(Locale.ROOT).contains(q)
            || g.artist().toLowerCase(Locale.ROOT).contains(q)
            || g.creator().toLowerCase(Locale.ROOT).contains(q);
    }

    private static boolean diffMatchesQuery(BeatmapSummary b, String q) {
        return b.metadata().displayTitle().toLowerCase(Locale.ROOT).contains(q)
            || b.metadata().displayArtist().toLowerCase(Locale.ROOT).contains(q)
            || b.metadata().displayVersion().toLowerCase(Locale.ROOT).contains(q)
            || b.metadata().creator().toLowerCase(Locale.ROOT).contains(q)
            || b.metadata().tags().toLowerCase(Locale.ROOT).contains(q);
    }

    private static Grade bestGradeForSet(BeatmapSetGroup grp) {
        Grade best = null;
        for (BeatmapSummary d : grp.difficulties()) {
            Optional<ScoreStore.LeaderboardEntry> top = OsuClientRuntime.getScoreStore().getLeaderboard(d.id()).stream().findFirst();
            if (top.isPresent() && top.get().grade() != null) {
                Grade g = top.get().grade();
                if (best == null || g.ordinal() < best.ordinal()) {
                    best = g;
                }
            }
        }
        return best;
    }

    private void startPreviewFor(BeatmapSummary summary) {
        if (summary == null || summary.audioRef() == null || !OsuClientRuntime.isInitialized()) {
            return;
        }
        if (summary.id().equals(previewingBeatmapId) && OsuClientRuntime.getAudioEngine().isPlaying()) {
            return;
        }
        previewingBeatmapId = summary.id();
        int token = previewToken.incrementAndGet();
        double previewStartMs = Math.max(0.0, summary.previewTimeMs());

        OsuClientRuntime.getTrackLoader().loadAsync(summary.audioRef()).thenAccept(track -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                if (!OsuClientRuntime.isInitialized() || token != previewToken.get() || this.minecraft.gui.screen() != this) {
                    return;
                }
                if (track == null || track.isEmpty()) {
                    return;
                }
                OsuAudioEngine engine = OsuClientRuntime.getAudioEngine();
                OsuClientRuntime.applyAudioVolumes();
                engine.loadTrack(track);
                double safeStart = previewStartMs >= track.durationMs() - 1000.0 ? 0.0 : previewStartMs;
                engine.play(safeStart, 1.0);
            });
        }).exceptionally(ex -> {
            McOsuMod.LOGGER.debug("Preview audio unavailable for {}: {}", summary.id(), ex.getMessage());
            return null;
        });
    }

    private void stopPreview() {
        previewToken.incrementAndGet();
        previewingBeatmapId = null;
        OsuClientRuntime.stopAudioIfInitialized();
    }

    private void launchSelected() {
        if (selectedBeatmap == null) {
            return;
        }
        OsuClientRuntime.playUiClick();
        stopPreview();
        saveConfigIfDirty();
        OsuClientRuntime.startMap(selectedBeatmap, OsuClientRuntime.getSelectedMods(), false);
    }

    private void updateOptionSliderFromMouse(int sliderIdx, double mx) {
        int[] r = optSliderRects[sliderIdx];
        float val = (float) Math.clamp((mx - r[0]) / Math.max(1.0, r[2]), 0.0, 1.0);
        OsuConfig cfg = OsuClientRuntime.getConfig();
        switch (sliderIdx) {
            case OPT_SLIDER_MASTER -> cfg.masterVolume = val;
            case OPT_SLIDER_MUSIC -> cfg.musicVolume = val;
            case OPT_SLIDER_SFX -> cfg.effectsVolume = val;
            case OPT_SLIDER_DIM -> cfg.backgroundDim = val;
        }
        configDirty = true;
        OsuClientRuntime.applyAudioVolumes();
    }

    private void adjustOffset(double deltaMs) {
        OsuConfig cfg = OsuClientRuntime.getConfig();
        cfg.audioOffsetMs = Math.clamp(cfg.audioOffsetMs + deltaMs, -300.0, 300.0);
        commitConfigToggle();
    }

    private void saveConfigIfDirty() {
        if (configDirty) {
            configDirty = false;
            OsuClientRuntime.saveConfigIfInitialized();
        }
    }

    private void showToast(String message, int borderColor) {
        this.toastMessage = message;
        this.toastBorderColor = borderColor;
        this.toastExpireMs = System.currentTimeMillis() + 3500L;
    }

    private boolean isInsidePlayCookie(double mx, double my) {
        double dx = mx - playCookieCx;
        double dy = my - playCookieCy;
        return dx * dx + dy * dy <= (playCookieRadius + 2.0) * (playCookieRadius + 2.0);
    }

    private static String formatBpmRange(BeatmapSetGroup grp) {
        long min = Math.round(grp.minBpm());
        long max = Math.round(grp.maxBpm());
        if (min == max || min <= 0) {
            return Long.toString(Math.max(0L, max));
        }
        return min + "-" + max;
    }

    private static String formatLen(long lengthMs) {
        long secTotal = Math.max(0L, lengthMs / 1000L);
        return String.format("%d:%02d", secTotal / 60L, secTotal % 60L);
    }

    private static double applyModStat(double raw, ModSet mods, boolean isCs) {
        if (mods == null) {
            return raw;
        }
        if (mods.has(Mod.EASY)) {
            return Math.clamp(raw * 0.5, 0.0, 10.0);
        }
        if (mods.has(Mod.HARD_ROCK)) {
            return Math.clamp(raw * (isCs ? 1.3 : 1.4), 0.0, 10.0);
        }
        return raw;
    }

    private static int starColor(double stars) {
        if (stars < 2.0) return 0xFF66EE77;
        if (stars < 3.0) return 0xFF44DDFF;
        if (stars < 4.0) return 0xFFFFCC33;
        if (stars < 5.0) return 0xFFFF55AA;
        return 0xFFBB66FF;
    }

    private static int modColor(Mod mod) {
        return switch (mod) {
            case NO_FAIL -> 0xFF44AAFF;
            case EASY -> 0xFF55DD66;
            case HALF_TIME -> 0xFF66BBCC;
            case HARD_ROCK -> 0xFFFF5566;
            case DOUBLE_TIME -> 0xFFFFAA33;
            case AUTO -> 0xFFAA66FF;
        };
    }
}
