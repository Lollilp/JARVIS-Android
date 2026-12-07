package com.desmond.gptwake;

/** Standalone Java 17 policy test; does not exercise Android or ASR. */
public final class CoreReadOnlyAliasesSelfTest {
    public static void main(String[] args) {
        String[] phrases = {"джарвис скажи точное время", "джарвис подскажи сегодняшнюю дату",
            null, "", "джарвис сообщения", "джарвис заряд батареи", "скажи точное время",
            "джарвис не говори время", "джарвис скажи точное время и дату",
            "джарвис скажи точное время ", "привет джарвис", "джарвис который час"};
        int cases = 0;
        for (int f = 0; f < phrases.length; f++) for (int r = 0; r < phrases.length; r++) {
            for (int flags = 0; flags < 32; flags++) {
                boolean enabled = (flags & 1) != 0, telegram = (flags & 2) != 0;
                boolean conflict = (flags & 4) != 0, unlocked = (flags & 8) != 0;
                boolean current = (flags & 16) != 0;
                CoreReadOnlyAliases.Intent expected = null;
                if (flags == 25 && f == r && f < 2) expected = f == 0
                    ? CoreReadOnlyAliases.Intent.SHOW_TIME : CoreReadOnlyAliases.Intent.SHOW_DATE;
                var actual = CoreReadOnlyAliases.evaluate(enabled, telegram, conflict, unlocked,
                    current, phrases[f], phrases[r]);
                if (actual != expected) throw new AssertionError("Unexpected result at case " + cases);
                cases++;
            }
        }
        System.out.println("PASS " + cases + " policy cases (no Android execution)");
    }
}
