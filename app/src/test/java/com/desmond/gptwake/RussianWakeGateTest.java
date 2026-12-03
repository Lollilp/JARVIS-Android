package com.desmond.gptwake;

import org.junit.Test;
import static org.junit.Assert.*;

public class RussianWakeGateTest {
    @Test public void bothMustAgree() {
        assertTrue(RussianWakeGate.matches("привет джарвис", "привет джарвис"));
        assertFalse(RussianWakeGate.matches("привет джарвис", "привет"));
        assertFalse(RussianWakeGate.matches("привет", "привет джарвис"));
    }
    @Test public void rejectExtraWordsAndUnknowns() {
        for (String phrase : new String[]{"", "джарвис", "привет", "привет борис",
                "привет джарвис включи музыку", "привет джарвис [unk]",
                "добрый вечер джарвис", "привет жарвис"}) {
            assertFalse(RussianWakeGate.matches(phrase, phrase));
        }
        assertFalse(RussianWakeGate.matches(null, RussianWakeGate.TARGET));
        assertFalse(RussianWakeGate.matches(RussianWakeGate.TARGET, null));
    }
}
