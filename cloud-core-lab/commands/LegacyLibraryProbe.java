package com.desmond.cloudcore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;

/** Runs with the archived 0.1.5 parser, matcher, verifier and update store. */
final class LegacyLibraryProbe {
    public static void main(String[] args) throws Exception {
        IntentEngine builtIn;
        try (var input = Files.newInputStream(Path.of(args[0]))) {
            builtIn = CommandLibrary.load(input);
        }
        Path directory = Path.of(args[3]);
        byte[] v4 = Files.readAllBytes(Path.of(args[1])), v5 = Files.readAllBytes(Path.of(args[2]));
        var store = new LanguageLibraryStore(directory, builtIn, SignedLibraryUpdate.trustedKey());
        store.install(v4);
        String singular = "джарвис покажи новое сообщение";
        String plural = "джарвис покажи новые сообщения";
        check(store.current().engine().evaluate(singular, 85)[1].decision().reason() == IntentEngine.Reason.EXTRA_WORDS,
                "V4 regression was not reproduced in the archived matcher");
        check(store.current().engine().evaluate(plural, 85)[1].decision().intent().equals(IntentEngine.Intent.SMART_INBOX),
                "V4 must accept the original plural");
        store.install(v5);
        var restarted = new LanguageLibraryStore(directory, builtIn, SignedLibraryUpdate.trustedKey());
        check(restarted.current().engine().libraryVersion == 5, "V5 was not retained across restart");
        for (String phrase : new String[]{singular, plural}) {
            var outcomes = restarted.current().engine().evaluate(phrase, 85);
            check(outcomes[0].decision().intent().equals(IntentEngine.Intent.NONE), "Strict routes changed");
            check(outcomes[1].decision().intent().equals(IntentEngine.Intent.SMART_INBOX)
                    && outcomes[1].decision().reason() == IntentEngine.Reason.INFLECTED_FORM,
                    "V5 did not recognize the exact agreed phrase");
        }
        for (String invalid : new String[]{"дарвис покажи новое сообщение", "джарвис покажи новое сообщения",
                "джарвис не покажи новое сообщение", "джарвис покажи новые сообщения заряд батареи"}) {
            for (var outcome : restarted.current().engine().evaluate(invalid, 85)) {
                check(outcome.decision().intent().equals(IntentEngine.Intent.NONE), "Negative phrase was admitted");
            }
        }
        check(restarted.rollback().engine().libraryVersion == 4 && restarted.current().highest() == 5,
                "Rollback must retain the replay floor");
        try {
            restarted.install(v5);
            throw new AssertionError("Previously accepted V5 was installed again");
        } catch (GeneralSecurityException expected) {
            check(restarted.current().engine().libraryVersion == 4, "Replay changed the active library");
        }
        System.out.println("Archived 0.1.5: V4 miss reproduced, V5 accepted both forms, negatives and replay rejected.");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
