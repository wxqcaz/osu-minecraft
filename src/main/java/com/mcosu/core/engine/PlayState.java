package com.mcosu.core.engine;

/**
 * Lifecycle state of an active osu! gameplay session.
 */
public enum PlayState {
    READY,
    PLAYING,
    PAUSED,
    FAILED,
    COMPLETED
}
