package com.mcosu.client.screen;

import com.mcosu.client.OsuClientRuntime;
import com.mcosu.client.render.OsuPlayfieldRenderer;
import com.mcosu.client.render.OsuSkin;
import com.mcosu.client.render.OsuTextureAtlas;
import com.mcosu.client.render.UiDrawHelper;
import com.mcosu.core.engine.PlayStats;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.storage.ScoreStore;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Rich, authentic osu! Ranking / Results screen displaying dimmed beatmap background, creator &
 * player header, skinnable Score & Mod icons, guaranteed non-blank 300/100/50/Miss breakdown,
 * Accuracy bar & Max Combo, Unstable Rate (UR) + chronological Hit Error Scatter Graph,
 * cluster-cropped skinnable Grade medallion + ranking-perfect FC ribbon, and Retry / Back actions.
 */
public final class OsuResultsScreen extends Screen {
    private final BeatmapSummary summary;
    private final PlayResult result;
    private final PlayStats stats;
    private final boolean newPersonalBest;
    private final String playerName;

    private final int[] retryBtnRect = new int[4];
    private final int[] backBtnRect = new int[4];

    public OsuResultsScreen(BeatmapSummary summary, PlayResult result, boolean newPersonalBest) {
        this(summary, result, PlayStats.empty(), newPersonalBest, OsuClientRuntime.getLocalPlayerName());
    }

    public OsuResultsScreen(BeatmapSummary summary, PlayResult result, boolean newPersonalBest, String playerName) {
        this(summary, result, PlayStats.empty(), newPersonalBest, playerName);
    }

    public OsuResultsScreen(
        BeatmapSummary summary,
        PlayResult result,
        PlayStats stats,
        boolean newPersonalBest,
        String playerName
    ) {
        super(Component.literal("MC osu! - Ranking"));
        this.summary = summary;
        this.result = result;
        this.stats = stats != null ? stats : PlayStats.empty();
        this.newPersonalBest = newPersonalBest;
        this.playerName = (playerName == null || playerName.isBlank()) ? "Player" : playerName;
    }

    @Override
    protected void init() {
        OsuClientRuntime.stopMcMusic();
        OsuClientRuntime.ensureOsCursorVisible();
        if (OsuClientRuntime.isInitialized() && summary != null) {
            OsuClientRuntime.getBackgroundCache().request(summary);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return true;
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
        Grade grade = result.grade() != null ? result.grade() : Grade.D;
        int gradeCol = UiDrawHelper.ensureOpaqueAlpha(grade.argbColor());
        boolean compact = this.height < 285;

        // 1. Dimmed beatmap background (with sleek dark osu! gradient fallback)
        if (!OsuClientRuntime.getBackgroundCache().renderCover(g, summary, this.width, this.height, 0.74f)) {
            g.fillGradient(0, 0, this.width, this.height, 0xFF0A0D1A, 0xFF1A102B);
        }

        OsuSkin skin = OsuClientRuntime.getActiveSkin();
        int margin = compact ? 8 : 14;
        int topH = compact ? 36 : 42;

        // 2. Top Banner
        g.fillGradient(0, 0, this.width, topH, 0xEE16152B, 0xE40E1020);
        g.horizontalLine(0, this.width - 1, topH - 1, gradeCol);

        String titleText = summary != null
            ? summary.metadata().displayTitle() + " [" + summary.metadata().displayVersion() + "]"
            : result.beatmapId();
        String creator = (summary != null && !summary.metadata().creator().isBlank())
            ? summary.metadata().creator()
            : "MC osu!";
        String beatmapLine = summary != null
            ? ("Beatmap by " + creator + "  •  " + summary.metadata().displayArtist())
            : "Beatmap by " + creator;
        String playedByLine = "Played by " + playerName;

        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, titleText, this.width - 150), margin, compact ? 3 : 5, 0xFFFFFFFF, true
        );
        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, beatmapLine, this.width - 170), margin, compact ? 14 : 17, 0xFFB8C6E8, false
        );
        UiDrawHelper.drawText(
            g, this.font, UiDrawHelper.truncate(this.font, playedByLine, this.width - 170), margin, compact ? 24 : 29, 0xFF8CE6FF, false
        );

        UiDrawHelper.drawRightAlignedText(g, this.font, "RANKING", this.width - margin, compact ? 4 : 6, gradeCol, true);
        int badgeX = this.width - margin;
        int badgeY = compact ? 16 : 20;
        if (newPersonalBest) {
            String pbLbl = "NEW PERSONAL BEST!";
            int pw = this.font.width(pbLbl) + 10;
            badgeX -= pw;
            UiDrawHelper.drawPill(g, this.font, pbLbl, badgeX, badgeY, 5, 13, 0xCC4A360A, 0xFFFFDD44, 0xFFFFEE88);
            badgeX -= 5;
        }
        if (result.isFullCombo()) {
            String fcLbl = "FULL COMBO";
            int pw = this.font.width(fcLbl) + 10;
            badgeX -= pw;
            UiDrawHelper.drawPill(g, this.font, fcLbl, badgeX, badgeY, 5, 13, 0xCC12482A, 0xFF55EE88, 0xFFD8FFE6);
        }

        // 3. Main Content Area (Left glossy stats + UR graph, Right centered Grade medallion + map info)
        int footerH = compact ? 24 : 28;
        int footerY = this.height - (compact ? 6 : 10) - footerH;
        int bodyY = topH + (compact ? 6 : 10);
        int bodyH = Math.max(115, footerY - (compact ? 6 : 10) - bodyY);

        int leftW = Math.clamp((int) ((this.width - margin * 2) * 0.58), 215, 410);
        int rightX = margin + leftW + (compact ? 8 : 14);
        int rightW = Math.max(112, this.width - margin - rightX);

        renderLeftStatsColumn(g, skin, margin, bodyY, leftW, bodyH, compact, gradeCol);
        renderRightGradeColumn(g, skin, rightX, bodyY, rightW, bodyH, grade, gradeCol, compact);

        // 4. Bottom Action Bar (skin-aware menu-back on left, Retry + Back cleanly placed)
        if (skin.menuBack != null) {
            float backH = footerH;
            float backW = Math.clamp(backH * skin.menuBack.aspectRatio(), 64.0f, 128.0f);
            backBtnRect[0] = margin;
            backBtnRect[1] = footerY;
            backBtnRect[2] = Math.round(backW);
            backBtnRect[3] = footerH;

            boolean backHover = UiDrawHelper.hitTest(mouseX, mouseY, backBtnRect[0], backBtnRect[1], backBtnRect[2], backBtnRect[3]);
            UiDrawHelper.blitRect(
                g, skin.menuBack.textureId(), backBtnRect[0], backBtnRect[1], backW, backH,
                skin.menuBack.texWidth(), skin.menuBack.texHeight(), backHover ? 0xFFFFFFFF : 0xDDFFFFFF
            );

            int retryW = compact ? 112 : 140;
            retryBtnRect[0] = this.width - margin - retryW;
            retryBtnRect[1] = footerY;
            retryBtnRect[2] = retryW;
            retryBtnRect[3] = footerH;
            drawActionButton(g, retryBtnRect, "Retry (R)", mouseX, mouseY, 0xFFE59828, 0xFFA86414);
        } else {
            int btnW = compact ? 115 : 145;
            int btnGap = 14;
            int totalBtnW = btnW * 2 + btnGap;
            int bx = (this.width - totalBtnW) / 2;

            retryBtnRect[0] = bx;
            retryBtnRect[1] = footerY;
            retryBtnRect[2] = btnW;
            retryBtnRect[3] = footerH;

            backBtnRect[0] = bx + btnW + btnGap;
            backBtnRect[1] = footerY;
            backBtnRect[2] = btnW;
            backBtnRect[3] = footerH;

            drawActionButton(g, retryBtnRect, "Retry", mouseX, mouseY, 0xFFE59828, 0xFFA86414);
            drawActionButton(g, backBtnRect, "Back to Song Select", mouseX, mouseY, 0xFFFF4499, 0xFFBC1E6A);
        }
    }

    private void renderLeftStatsColumn(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        int x,
        int y,
        int w,
        int h,
        boolean compact,
        int gradeCol
    ) {
        int gap = compact ? 4 : 6;

        // 1. Glossy Score + Mod Icons Card
        int scoreH = compact ? 30 : 36;
        UiDrawHelper.drawAccentCard(g, x, y, w, scoreH, 0xE2171B30, 0xED101324, 0x668899CC, gradeCol, 3);
        UiDrawHelper.drawText(g, this.font, "SCORE", x + 9, y + 4, 0xFFA8B6DC, false);

        String scoreStr = String.format("%08d", Math.max(0L, result.score()));
        if (skin.hasScoreFont()) {
            float digitH = compact ? 16.0f : 20.0f;
            OsuPlayfieldRenderer.drawSkinnedScoreStringRight(
                g, skin, scoreStr, x + w - 9, y + (scoreH - digitH) * 0.5f, digitH, 0xFFFFFFFF
            );
        } else {
            float scoreScale = compact ? 1.45f : 1.85f;
            UiDrawHelper.drawScaledRightAlignedText(
                g, this.font, scoreStr, x + w - 9,
                y + (scoreH - this.font.lineHeight * scoreScale) * 0.5f + 1.0f,
                scoreScale, 0xFFFFFFFF, true
            );
        }

        ModSet mods = result.mods() != null ? result.mods() : ModSet.empty();
        int modX = x + 9;
        int modY = y + scoreH - 14;
        if (mods.isEmpty()) {
            UiDrawHelper.drawText(g, this.font, "No Mod", modX, modY + 2, 0xFF7A88AD, false);
        } else {
            for (Mod mod : mods.mods()) {
                OsuSkin.Sprite icon = skin.modIcon(mod);
                if (icon != null) {
                    float ih = 13.0f;
                    float iw = ih * Math.clamp(icon.aspectRatio(), 0.7f, 1.5f);
                    UiDrawHelper.blitRect(g, icon.textureId(), modX, modY - 1, iw, ih, icon.texWidth(), icon.texHeight(), 0xFFFFFFFF);
                    modX += Math.round(iw) + 3;
                } else {
                    modX += UiDrawHelper.drawPill(g, this.font, mod.shortName(), modX, modY, 4, 11, 0xCC301B46, 0xFFFF66AA, 0xFFFFFFFF) + 3;
                }
            }
        }

        // 2. 2x2 Hit Breakdown (ALWAYS non-blank via resultsHit300/100/50/Miss!)
        int gridY = y + scoreH + gap;
        int summaryH = compact ? 26 : 30;
        int graphH = compact ? 44 : 58;
        int gridH = Math.max(40, h - scoreH - summaryH - graphH - gap * 3);
        int cellW = (w - gap) / 2;
        int cellH = (gridH - gap) / 2;

        drawJudgementTile(g, skin.resultsHit300, x, gridY, cellW, cellH, "300", result.count300(), 0xFF55DDFF);
        drawJudgementTile(g, skin.resultsHit100, x + cellW + gap, gridY, cellW, cellH, "100", result.count100(), 0xFF66EE55);
        drawJudgementTile(g, skin.resultsHit50, x, gridY + cellH + gap, cellW, cellH, "50", result.count50(), 0xFFFFBB44);
        drawJudgementTile(g, skin.resultsHitMiss, x + cellW + gap, gridY + cellH + gap, cellW, cellH, "MISS", result.countMiss(), 0xFFFF4455);

        // 3. Accuracy (with fill bar) & Max Combo Row
        int sumY = gridY + gridH + gap;
        int halfW = (w - gap) / 2;

        UiDrawHelper.drawPanel(g, x, sumY, halfW, summaryH, 0xE015192E, 0xEB0E1120, 0x557788BB);
        UiDrawHelper.drawText(g, this.font, "ACCURACY", x + 7, sumY + 3, 0xFF9EACD4, false);
        UiDrawHelper.drawRightAlignedText(g, this.font, String.format("%.2f%%", result.accuracyPercent()), x + halfW - 7, sumY + 3, 0xFF77EEFF, true);
        UiDrawHelper.drawProgressBar(
            g, x + 7, sumY + summaryH - 8, halfW - 14, 4, result.accuracy(),
            0xAA090C18, 0xFF55DDFF, 0xFF2888CC, 0x44FFFFFF
        );

        int cbX = x + halfW + gap;
        UiDrawHelper.drawPanel(g, cbX, sumY, halfW, summaryH, 0xE015192E, 0xEB0E1120, 0x557788BB);
        UiDrawHelper.drawText(g, this.font, "MAX COMBO", cbX + 7, sumY + 3, 0xFF9EACD4, false);
        String comboStr = result.beatmapMaxCombo() > 0
            ? (result.maxCombo() + "x / " + result.beatmapMaxCombo() + "x")
            : (result.maxCombo() + "x");
        UiDrawHelper.drawRightAlignedText(g, this.font, comboStr, cbX + halfW - 7, sumY + 3, 0xFFFFDD77, true);
        double comboFill = result.beatmapMaxCombo() > 0 ? ((double) result.maxCombo() / result.beatmapMaxCombo()) : 1.0;
        UiDrawHelper.drawProgressBar(
            g, cbX + 7, sumY + summaryH - 8, halfW - 14, 4, comboFill,
            0xAA090C18, 0xFFFFCC44, 0xFFCC7718, 0x44FFFFFF
        );

        // 4. Performance & Chronological Hit Error Scatter Graph Panel
        int graphY = sumY + summaryH + gap;
        int actualGraphH = Math.max(38, y + h - graphY);
        renderTimingGraphPanel(g, x, graphY, w, actualGraphH);
    }

    private void renderTimingGraphPanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        UiDrawHelper.drawPanel(g, x, y, w, h, 0xE012162A, 0xEB0A0D1A, 0x557788BB);

        if (stats.hasTimingData()) {
            String urStr = String.format("UR: %.1f", stats.unstableRate());
            String avgStr = String.format("Avg: %+.1f ms", stats.avgErrorMs());
            String rangeStr = String.format("%.0f / %+.0f ms", stats.maxEarlyMs(), stats.maxLateMs());

            UiDrawHelper.drawText(g, this.font, urStr, x + 7, y + 4, 0xFF66EEFF, true);
            UiDrawHelper.drawCenteredText(g, this.font, avgStr, x + w / 2, y + 4, 0xFFFFDD77);
            UiDrawHelper.drawRightAlignedText(g, this.font, rangeStr, x + w - 7, y + 4, 0xFFAAB8DA, false);
        } else {
            UiDrawHelper.drawText(g, this.font, "TIMING GRAPH", x + 7, y + 4, 0xFF9EACD4, false);
            UiDrawHelper.drawRightAlignedText(g, this.font, "UR: --", x + w - 7, y + 4, 0xFF7A88AD, false);
        }

        int plotX = x + 7;
        int plotY = y + 16;
        int plotW = Math.max(40, w - 14);
        int plotH = Math.max(16, h - 21);
        int midY = plotY + plotH / 2;

        // Horizontal 50 (amber) / 100 (green) / 300 (cyan) timing bands around 0ms center
        double maxScaleMs = 150.0;
        int band100Half = Math.max(3, (int) Math.round((plotH * 0.5) * (95.0 / maxScaleMs)));
        int band300Half = Math.max(2, (int) Math.round((plotH * 0.5) * (45.0 / maxScaleMs)));

        g.fill(plotX, plotY, plotX + plotW, plotY + plotH, 0x26FFAA33);
        g.fill(plotX, midY - band100Half, plotX + plotW, midY + band100Half, 0x2E55EE66);
        g.fill(plotX, midY - band300Half, plotX + plotW, midY + band300Half, 0x3844DDFF);
        g.horizontalLine(plotX, plotX + plotW - 1, midY, 0xAAFFFFFF);
        g.outline(plotX, plotY, plotW, plotH, 0x446677AA);

        if (!stats.hasTimingData()) {
            UiDrawHelper.drawCenteredText(g, this.font, "No hit timing samples", plotX + plotW / 2, midY - 4, 0xFF7A88AD);
            return;
        }

        double[] samples = stats.errorSamplesMs();
        int n = samples.length;
        for (int i = 0; i < n; i++) {
            double err = samples[i];
            float fracX = n > 1 ? ((float) i / (n - 1)) : 0.5f;
            int px = plotX + 2 + Math.round(fracX * (plotW - 5));
            double normY = Math.clamp(err / maxScaleMs, -1.0, 1.0);
            int py = midY + (int) Math.round(normY * (plotH * 0.5 - 2.0));

            double abs = Math.abs(err);
            int dotCol = abs <= 45.0 ? 0xFF66EEFF : (abs <= 95.0 ? 0xFF66EE66 : 0xFFFFBB44);
            g.fill(px - 1, py - 1, px + 1, py + 1, dotCol);
        }
    }

    private void drawJudgementTile(
        GuiGraphicsExtractor g,
        OsuSkin.Sprite hitBadge,
        int x,
        int y,
        int w,
        int h,
        String label,
        int count,
        int accentArgb
    ) {
        UiDrawHelper.drawAccentCard(g, x, y, w, h, 0xDE15192D, 0xE80E1120, 0x556677AA, accentArgb, 3);
        int cy = y + (h - this.font.lineHeight) / 2 + 1;

        if (hitBadge != null && hitBadge.textureId() != null) {
            float badgeH = Math.min(h - 4.0f, 18.0f);
            float badgeW = badgeH * Math.clamp(hitBadge.aspectRatio(), 0.65f, 2.2f);
            float maxBadgeW = Math.max(18.0f, w * 0.45f);
            if (badgeW > maxBadgeW) {
                float s = maxBadgeW / badgeW;
                badgeW *= s;
                badgeH *= s;
            }
            float bx = x + 9.0f + badgeW * 0.5f;
            float by = y + h * 0.5f;
            UiDrawHelper.blitRect(
                g, hitBadge.textureId(), bx - badgeW * 0.5f, by - badgeH * 0.5f,
                badgeW, badgeH, hitBadge.texWidth(), hitBadge.texHeight(), 0xFFFFFFFF
            );
        } else {
            UiDrawHelper.drawText(g, this.font, label, x + 10, cy, accentArgb, true);
        }
        UiDrawHelper.drawRightAlignedText(g, this.font, count + "x", x + w - 8, cy, 0xFFFFFFFF, true);
    }

    private void renderRightGradeColumn(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        int x,
        int y,
        int w,
        int h,
        Grade grade,
        int gradeCol,
        boolean compact
    ) {
        UiDrawHelper.drawPanel(g, x, y, w, h, 0xBE14172C, 0xDC0D0F1E, UiDrawHelper.withAlpha(gradeCol, 0.60f));

        // Top local rank chip inside right panel
        String localRankText = computeLocalRankLabel();
        UiDrawHelper.drawCenteredText(
            g, this.font, localRankText, x + w / 2, y + 6,
            newPersonalBest ? 0xFFFFEE77 : 0xFFB8C6E8
        );

        float cx = x + w * 0.5f;
        float topArea = y + 18.0f;
        float botReserve = compact ? 38.0f : 48.0f;
        float availH = Math.max(52.0f, (y + h - botReserve) - topArea);
        float cy = topArea + availH * 0.5f;
        float medSize = Math.min(w - 18.0f, availH * 0.92f);

        // Cluster-cropped skin ranking-X/S/A/B/C/D emblem (or glowing procedural medallion)
        OsuSkin.Sprite customGrade = skin.rankingGradeSprite(grade);
        if (customGrade != null && customGrade.textureId() != null) {
            float drawH = medSize;
            float drawW = drawH * Math.clamp(customGrade.aspectRatio(), 0.35f, 1.85f);
            if (drawW > w - 16.0f) {
                float s = (w - 16.0f) / drawW;
                drawW *= s;
                drawH *= s;
            }
            UiDrawHelper.blitRect(
                g, customGrade.textureId(), cx - drawW * 0.5f, cy - drawH * 0.5f,
                drawW, drawH, customGrade.texWidth(), customGrade.texHeight(), 0xFFFFFFFF
            );
        } else {
            OsuTextureAtlas atlas = skin.fallbackAtlas();
            UiDrawHelper.blitCentered(
                g, atlas.softCircle, cx, cy, medSize * 1.12f, OsuTextureAtlas.SMALL_TEX_SIZE, UiDrawHelper.withAlpha(gradeCol, 0.16f)
            );
            UiDrawHelper.blitCentered(
                g, atlas.hitCircle, cx, cy, medSize * 0.88f, OsuTextureAtlas.CIRCLE_TEX_SIZE, UiDrawHelper.withAlpha(gradeCol, 0.25f)
            );
            UiDrawHelper.blitCentered(
                g, atlas.approachCircle, cx, cy, medSize * 0.98f, OsuTextureAtlas.CIRCLE_TEX_SIZE, UiDrawHelper.withAlpha(gradeCol, 0.90f)
            );

            float letterScale = Math.clamp(medSize / (grade.label().length() > 1 ? 22.0f : 16.0f), 2.5f, 6.0f);
            UiDrawHelper.drawScaledCenteredText(
                g, this.font, grade.label(), cx + 2.5f, cy + 3.0f, letterScale, 0xAA04050A, false
            );
            UiDrawHelper.drawScaledCenteredText(
                g, this.font, grade.label(), cx, cy, letterScale, gradeCol, true
            );
        }

        // Ribbon: skin ranking-perfect if FC, else clean status label
        int ribbonY = y + h - (compact ? 32 : 40);
        if (result.isFullCombo() && skin.rankingPerfect != null) {
            float rh = compact ? 15.0f : 19.0f;
            float rw = Math.min(w - 16.0f, rh * Math.clamp(skin.rankingPerfect.aspectRatio(), 1.2f, 5.0f));
            UiDrawHelper.blitRect(
                g, skin.rankingPerfect.textureId(), cx - rw * 0.5f, ribbonY,
                rw, rh, skin.rankingPerfect.texWidth(), skin.rankingPerfect.texHeight(), 0xFFFFFFFF
            );
        } else {
            UiDrawHelper.drawCenteredText(g, this.font, gradeSubtitle(grade), Math.round(cx), ribbonY + 3, 0xFFE6EEFF);
        }

        // Compact map summary strip at bottom of right panel
        if (summary != null) {
            ModSet mods = result.mods() != null ? result.mods() : ModSet.empty();
            String multStr = mods.isUnranked() ? "Unranked" : String.format("%.2fx", mods.scoreMultiplier());
            String mapMeta = String.format("★ %.2f • %s BPM • %s • %s", summary.starRating(), summary.formattedBpm(), summary.formattedLength(), multStr);
            UiDrawHelper.drawCenteredText(
                g, this.font, UiDrawHelper.truncate(this.font, mapMeta, w - 12),
                Math.round(cx), y + h - (compact ? 14 : 16), 0xFF9EB0DC
            );
        }
    }

    private String computeLocalRankLabel() {
        if (result.mods() != null && result.mods().isUnranked()) {
            return "Unranked Play (Auto)";
        }
        if (newPersonalBest) {
            return "#1 Local  •  NEW PB!";
        }
        if (summary != null && OsuClientRuntime.isInitialized()) {
            List<ScoreStore.LeaderboardEntry> lb = OsuClientRuntime.getScoreStore().getLeaderboard(summary.id());
            for (int i = 0; i < lb.size(); i++) {
                if (lb.get(i).score() <= result.score()) {
                    return "#" + (i + 1) + " Local";
                }
            }
        }
        return result.passed() ? "Stage Clear" : "Failed";
    }

    private void drawActionButton(
        GuiGraphicsExtractor g,
        int[] r,
        String label,
        int mouseX,
        int mouseY,
        int topCol,
        int botCol
    ) {
        boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, r[0], r[1], r[2], r[3]);
        int top = hover ? UiDrawHelper.brighten(topCol, 1.18f) : topCol;
        int bot = hover ? UiDrawHelper.brighten(botCol, 1.15f) : botCol;
        UiDrawHelper.drawPanel(g, r[0], r[1], r[2], r[3], top, bot, hover ? 0xFFFFFFFF : 0x99FFFFFF);
        UiDrawHelper.drawCenteredText(
            g, this.font, label, r[0] + r[2] / 2, r[1] + (r[3] - this.font.lineHeight) / 2 + 1, 0xFFFFFFFF
        );
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            if (UiDrawHelper.hitTest(mx, my, retryBtnRect[0], retryBtnRect[1], retryBtnRect[2], retryBtnRect[3])) {
                OsuClientRuntime.playUiClick();
                retry();
                return true;
            }
            if (UiDrawHelper.hitTest(mx, my, backBtnRect[0], backBtnRect[1], backBtnRect[2], backBtnRect[3])) {
                OsuClientRuntime.playUiClick();
                OsuClientRuntime.openSongSelect();
                return true;
            }
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int scancode = event.key();
        if (scancode == InputConstants.KEY_R) {
            OsuClientRuntime.playUiClick();
            retry();
            return true;
        }
        if (scancode == InputConstants.KEY_RETURN || scancode == InputConstants.KEY_ESCAPE) {
            OsuClientRuntime.playUiClick();
            OsuClientRuntime.openSongSelect();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        OsuClientRuntime.ensureOsCursorVisible();
        OsuClientRuntime.openSongSelect();
    }

    @Override
    public void removed() {
        OsuClientRuntime.ensureOsCursorVisible();
        super.removed();
    }

    private void retry() {
        if (summary != null) {
            OsuClientRuntime.startMap(summary, result.mods() != null ? result.mods() : ModSet.empty(), false);
        } else {
            OsuClientRuntime.openSongSelect();
        }
    }

    private static String gradeSubtitle(Grade grade) {
        return switch (grade) {
            case SS -> "PERFECT ACCURACY!";
            case S -> "EXCELLENT PLAY!";
            case A -> "GREAT PERFORMANCE!";
            case B -> "GOOD CLEAR";
            case C -> "STAGE CLEAR";
            case D -> "BARELY PASSED";
            case F -> "FAILED";
        };
    }
}
