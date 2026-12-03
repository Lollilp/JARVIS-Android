package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
public class ExplicitGptGateTest {
 @Test public void greetingIsNotLaunch() {
    assertTrue(RussianWakeGate.local(RussianWakeGate.TARGET));
    assertFalse(RussianWakeGate.launchesGpt(RussianWakeGate.TARGET));
 }
 @Test public void onlyCompleteAgreedGptPhrases() {
    for(String phrase:RussianWakeGate.GPT_PHRASES) {
        assertTrue(RussianWakeGate.launchesGpt(phrase));
        assertFalse(RussianWakeGate.local(phrase));
        assertEquals(phrase,RussianWakeGate.command(phrase,phrase));
        assertNull(RussianWakeGate.command(phrase,phrase+" сейчас"));
        assertNull(RussianWakeGate.command(phrase+" сейчас",phrase+" сейчас"));
        assertNull(RussianWakeGate.command(phrase,RussianWakeGate.TARGET));
    }
    assertFalse(RussianWakeGate.launchesGpt("джарвис запусти"));
    assertFalse(RussianWakeGate.standbyAllows(RussianWakeGate.GPT_PHRASES[0]));
 }
}
