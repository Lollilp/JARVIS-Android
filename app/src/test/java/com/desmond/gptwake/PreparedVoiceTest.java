package com.desmond.gptwake;

import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class PreparedVoiceTest {
    @Test public void disabledProfileDoesNotLookUpResources() {
        assertEquals(0, PreparedVoice.greeting(false, name -> { throw new AssertionError(); }));
        assertNull(PreparedVoice.clock(false, 0, 0, name -> { throw new AssertionError(); }));
    }
    @Test public void greetingIsOptional() {
        assertEquals(7, PreparedVoice.greeting(true, name -> name.equals("denis_jarvis_greeting") ? 7 : 0));
        assertEquals(0, PreparedVoice.greeting(true, name -> 0));
    }
    @Test public void clockPairsAreAtomicAndUseCorrectNames() {
        for (int h = 0; h < 24; h++) for (int m = 0; m < 60; m++) {
            String hour = String.format(Locale.ROOT, "denis_clock_h%02d", h);
            String minute = String.format(Locale.ROOT, "denis_clock_m%02d", m);
            assertArrayEquals(new int[]{1, 2},
                    PreparedVoice.clock(true, h, m, n -> n.equals(hour) ? 1 : n.equals(minute) ? 2 : 0));
            assertNull(PreparedVoice.clock(true, h, m, n -> n.equals(hour) ? 1 : 0));
            assertNull(PreparedVoice.clock(true, h, m, n -> n.equals(minute) ? 2 : 0));
        }
    }
    @Test public void invalidTimeDoesNotLookUpResources() {
        for (int[] time : new int[][]{{-1, 0}, {24, 0}, {0, -1}, {0, 60}})
            assertNull(PreparedVoice.clock(true, time[0], time[1], n -> { throw new AssertionError(); }));
    }
}
