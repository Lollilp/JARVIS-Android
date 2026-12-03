package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
public class DeviceCommandGateTest {
 @Test public void exactAllowlist() {
  for(String phrase:RussianWakeGate.DEVICE) {
   assertTrue(RussianWakeGate.local(phrase));
   assertEquals(phrase,RussianWakeGate.command(phrase,phrase));
   assertNull(RussianWakeGate.command(phrase,phrase+" сейчас"));
   assertNull(RussianWakeGate.command(phrase+" сейчас",phrase+" сейчас"));
  }
  assertNull(RussianWakeGate.command("джарвис включи телефон","джарвис включи телефон"));
  assertTrue(RussianWakeGate.standbyAllows(RussianWakeGate.ACTIVATE));
  assertFalse(RussianWakeGate.standbyAllows(RussianWakeGate.TARGET));
  assertFalse(RussianWakeGate.standbyAllows(RussianWakeGate.TORCH_ON));
 }
}
