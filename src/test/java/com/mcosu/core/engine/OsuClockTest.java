package com.mcosu.core.engine;

import org.junit.jupiter.api.Test;

import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

class OsuClockTest {
    private static final long MS_TO_NS = 1_000_000L;

    @Test
    void leadInMinimumAndCustomLeadIn() {
        OsuClock defaultLead = new OsuClock(0, 1.0, 0.0);
        assertEquals(-1500.0, defaultLead.getLeadInStartMs(), 1e-6);

        OsuClock longLead = new OsuClock(2500, 1.0, 0.0);
        assertEquals(-2500.0, longLead.getLeadInStartMs(), 1e-6);
    }

    @Test
    void clockRateScalingForNormalDoubleTimeAndHalfTime() {
        OsuClock nm = new OsuClock(0, 1.0, 0.0);
        OsuClock dt = new OsuClock(0, 1.5, 0.0);
        OsuClock ht = new OsuClock(0, 0.75, 0.0);

        long t0 = 10_000L * MS_TO_NS;
        nm.start(t0);
        dt.start(t0);
        ht.start(t0);

        long t1 = t0 + 1000L * MS_TO_NS;
        assertEquals(-500.0, nm.update(t1, OptionalDouble.empty()), 1e-6);
        assertEquals(0.0, dt.update(t1, OptionalDouble.empty()), 1e-6);
        assertEquals(-750.0, ht.update(t1, OptionalDouble.empty()), 1e-6);
    }

    @Test
    void pauseAndResumeFreezeSongTimeAccurately() {
        OsuClock clock = new OsuClock(0, 1.0, 0.0);
        long t0 = 0L;
        clock.start(t0);

        assertEquals(-1000.0, clock.update(500L * MS_TO_NS, OptionalDouble.empty()), 1e-6);
        clock.pause(700L * MS_TO_NS);
        assertTrue(clock.isPaused());
        assertEquals(-800.0, clock.getSongTimeMs(), 1e-6);

        // Advancing time while paused must not move songTimeMs
        assertEquals(-800.0, clock.update(5000L * MS_TO_NS, OptionalDouble.of(2000.0)), 1e-6);

        clock.resume(5000L * MS_TO_NS);
        assertFalse(clock.isPaused());
        assertEquals(-700.0, clock.update(5100L * MS_TO_NS, OptionalDouble.empty()), 1e-6);
    }

    @Test
    void pllDeadbandPullAndSnapWithAudioOffset() {
        OsuClock clock = new OsuClock(0, 1.0, 10.0); // +10ms universal offset
        long t0 = 0L;
        clock.start(t0);
        // Move to songTimeMs = +100.0
        long t1 = 1600L * MS_TO_NS;
        assertEquals(100.0, clock.update(t1, OptionalDouble.empty()), 1e-6);

        // Deadband: audio=91ms + offset 10ms = 101ms -> drift = +1.0ms (< 2ms deadband -> ignored)
        long t2 = t1 + 10L * MS_TO_NS;
        assertEquals(110.0, clock.update(t2, OptionalDouble.of(101.0)), 1e-6);

        // Smooth pull: current will be 120ms, audio=120ms + offset 10ms = 130ms -> drift = +10ms -> pull +1.0ms -> 121.0ms
        long t3 = t2 + 10L * MS_TO_NS;
        assertEquals(121.0, clock.update(t3, OptionalDouble.of(120.0)), 1e-6);

        // Snap: current will be 131ms, audio=200ms + offset 10ms = 210ms -> drift = +79ms (> 35ms) -> snaps to 210.0ms
        long t4 = t3 + 10L * MS_TO_NS;
        assertEquals(210.0, clock.update(t4, OptionalDouble.of(200.0)), 1e-6);
    }
}
