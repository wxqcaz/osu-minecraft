package com.mcosu.core.model;

/**
 * Precomputed scoring tick along a slider span.
 */
public record SliderTick(double timeMs, Vec2 position, int spanIndex) {}
