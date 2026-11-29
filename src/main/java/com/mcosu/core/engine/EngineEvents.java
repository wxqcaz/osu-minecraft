package com.mcosu.core.engine;

import com.mcosu.core.model.Judgement;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.model.Vec2;

/**
 * Gameplay event callbacks emitted by the pure-Java engine to audio and UI hosts.
 */
public interface EngineEvents {
    EngineEvents NOOP = new EngineEvents() {};

    default void onHitSounds(int hitSoundMask, float volume) {}

    default void onSliderTick(float volume) {}

    default void onSliderSlideActive(boolean active, float volume) {}

    default void onComboBreak() {}

    default void onSpinnerBonus() {}

    default void onJudgement(int objectIndex, Judgement judgement, Vec2 position, double timingErrorMs) {}

    default void onFail() {}

    default void onComplete(PlayResult result) {}
}
