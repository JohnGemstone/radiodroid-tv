package net.programmierecke.radiodroid2.visualizer;

/**
 * Works out which part of the tapped audio is coming out of the speakers right now.
 *
 * {@link AudioTap} is handed audio in bursts and ahead of time: the player decodes it some
 * fraction of a second before it is heard. A visualiser that simply drew "the newest samples"
 * would jump forward in steps and run ahead of the music, so this follows the tap with its own
 * steady clock, nudged towards "what was written {@link #OUTPUT_LATENCY_SECONDS} ago".
 *
 * Not thread-safe: use one cursor per drawing thread.
 */
final class AudibleCursor {
    /** Roughly how far the audio we are handed runs ahead of what the speakers play. */
    static final float OUTPUT_LATENCY_SECONDS = 0.30f;
    /** With no fresh audio for this long, the tap counts as silent (paused, buffering). */
    static final long STALE_NANOS = 700_000_000L;

    private final AudioTap tap;
    private double position = -1;

    AudibleCursor(AudioTap tap) {
        this.tap = tap;
    }

    /** Forget where we were, e.g. after the visualiser was off screen. */
    void reset() {
        position = -1;
    }

    /**
     * Moves the cursor on by one frame.
     *
     * @param dt  seconds since the previous call
     * @param now System.nanoTime() of this frame
     * @return true while audio is arriving; {@link #getPosition()} is then where to read up to
     */
    boolean advance(float dt, long now) {
        final long lastWrite = tap.getLastWriteNanos();
        if (lastWrite == 0 || now - lastWrite >= STALE_NANOS) {
            position = -1;
            return false;
        }

        final int sampleRate = tap.getSampleRate();
        final long written = tap.getWritePosition();
        final double target = written - OUTPUT_LATENCY_SECONDS * sampleRate;
        if (position < 0 || Math.abs(target - position) > sampleRate * 0.5) {
            position = target;
        } else {
            position += dt * sampleRate;
            position += (target - position) * Math.min(1.0, dt * 2.0);
        }
        if (position > written) {
            position = written;
        }
        return true;
    }

    /** End (exclusive) of the samples that are audible now, for {@link AudioTap#read}. */
    long getPosition() {
        return Math.max(0L, (long) position);
    }
}
