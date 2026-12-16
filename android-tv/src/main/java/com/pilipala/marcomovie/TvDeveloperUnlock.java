package com.pilipala.marcomovie;

/** Version taps are local to the visible About page. This is a UI preference, not authorization. */
final class TvDeveloperUnlock {
    private int taps;
    private long previous;

    int tap(long now) {
        if (now - previous > 2000 || now < previous) taps = 0;
        previous = now;
        if (++taps == 7) {
            taps = 0;
            return 0;
        }
        return 7 - taps;
    }
}
