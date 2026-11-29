package com.mcosu.core.model;

import java.util.List;

/**
 * Sealed hierarchy of osu!standard hit objects (HitCircle, SliderObject, SpinnerObject).
 */
public sealed interface HitObject permits HitObject.HitCircle, HitObject.SliderObject, HitObject.SpinnerObject {
    int index();
    double startTimeMs();
    double endTimeMs();
    Vec2 startPos();
    Vec2 endPos();
    boolean newCombo();
    int comboNumber();
    int comboColorIndex();
    int hitSound();

    record HitCircle(
        int index,
        double startTimeMs,
        Vec2 startPos,
        boolean newCombo,
        int comboNumber,
        int comboColorIndex,
        int hitSound
    ) implements HitObject {
        @Override
        public double endTimeMs() {
            return startTimeMs;
        }

        @Override
        public Vec2 endPos() {
            return startPos;
        }
    }

    record SliderObject(
        int index,
        double startTimeMs,
        double endTimeMs,
        Vec2 startPos,
        Vec2 endPos,
        boolean newCombo,
        int comboNumber,
        int comboColorIndex,
        int hitSound,
        CurveType curveType,
        List<Vec2> controlPoints,
        int slides,
        double pixelLength,
        double spanDurationMs,
        SliderPath path,
        List<SliderTick> ticks,
        List<Integer> edgeSounds
    ) implements HitObject {
        public SliderObject {
            controlPoints = controlPoints == null ? List.of() : List.copyOf(controlPoints);
            ticks = ticks == null ? List.of() : List.copyOf(ticks);
            edgeSounds = edgeSounds == null ? List.of() : List.copyOf(edgeSounds);
            slides = Math.max(1, slides);
        }

        /**
         * Returns the hitSound bitmask for edge index 0..slides (head, repeats, tail).
         */
        public int edgeSound(int edgeIndex) {
            if (edgeIndex >= 0 && edgeIndex < edgeSounds.size()) {
                return edgeSounds.get(edgeIndex);
            }
            return hitSound;
        }

        /**
         * Total scoring checkpoints: head + ticks + repeats + tail.
         */
        public int totalCheckpoints() {
            return 1 + ticks.size() + Math.max(0, slides - 1) + 1;
        }
    }

    record SpinnerObject(
        int index,
        double startTimeMs,
        double endTimeMs,
        boolean newCombo,
        int comboNumber,
        int comboColorIndex,
        int hitSound
    ) implements HitObject {
        @Override
        public Vec2 startPos() {
            return Vec2.PLAYFIELD_CENTER;
        }

        @Override
        public Vec2 endPos() {
            return Vec2.PLAYFIELD_CENTER;
        }
    }
}
