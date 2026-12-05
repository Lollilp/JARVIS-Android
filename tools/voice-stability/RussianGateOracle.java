package com.desmond.gptwake;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;

/** Test-only model of pre-dispatch routing with custom commands and dictation absent. */
public final class RussianGateOracle {
    public static void main(String[] args) throws Exception {
        // Verbatim built-in grammar is loaded from the Android engine; only org.json is supplied
        // by the host. No Android or Vosk instance is constructed in this bridge.
        System.out.println(grammar());
        System.out.println(String.join("|", TdHandsFree.PHRASES));

        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String vocabulary = input.readLine();
        Set<String> inboxWords = vocabulary.isEmpty() ? Set.of() : Set.of(vocabulary.split("\\|"));
        Set<String> telegram = TdHandsFree.supported(inboxWords::contains);
        for (String line; (line = input.readLine()) != null;) {
            String[] fields = line.split("\t", -1);
            String free = decode(fields[1]);
            if (fields[0].equals("candidate")) {
                System.out.println(candidate(free, telegram));
            } else {
                System.out.println(match(candidate(free, telegram), free, decode(fields[2]), telegram));
            }
        }
    }

    static String grammar() throws ReflectiveOperationException {
        var field = RussianWakeEngine.class.getDeclaredField("GRAMMAR");
        field.setAccessible(true);
        return (String) field.get(null);
    }

    static String candidate(String free, Set<String> telegram) {
        return candidate(free, telegram, true, true);
    }

    static String candidate(String free, Set<String> telegram, boolean armed, boolean inbox) {
        if (telegram.contains(free) && (!TdHandsFree.alias(free) || armed)) return "telegram";
        if (RussianWakeGate.allowed(free)) return "built-in";
        return inbox && !telegram.contains(free) && TdHandsFree.inboxReadCandidate(free)
                ? "fallback" : "none";
    }

    static String match(String route, String free, String restricted, Set<String> telegram) {
        return match(route, free, restricted, telegram, true);
    }

    static String match(String route, String free, String restricted, Set<String> telegram, boolean inbox) {
        String hit = switch (route) {
            case "built-in" -> RussianWakeGate.command(free, restricted);
            case "telegram" -> {
                String exact = TdHandsFree.match(free, restricted);
                if (exact == null && inbox && TdHandsFree.CHECK.equals(TdHandsFree.canonical(free))
                        && !RussianWakeGate.allowed(restricted)) {
                    yield TdHandsFree.inboxReadMatch(free, restricted);
                }
                yield exact;
            }
            case "fallback" -> inbox && telegram.contains(restricted) && !RussianWakeGate.allowed(restricted)
                    ? TdHandsFree.inboxReadMatch(free, restricted) : null;
            default -> null;
        };
        if (hit == null) return "none";
        if (RussianWakeGate.TARGET.equals(hit)) return "wake";
        return TdHandsFree.CHECK.equals(hit) ? "inbox" : "other";
    }

    private static String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
