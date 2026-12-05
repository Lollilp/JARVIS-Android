package com.desmond.cloudcore;

import java.util.List;

final class EngineTestLibrary {
    static final IntentEngine ENGINE = new IntentEngine(1, List.of(
            inbox("сообщения", IntentEngine.Reason.ALLOWED_PHRASE, true),
            inbox("сообщение", IntentEngine.Reason.ALLOWED_PHRASE, true),
            inbox("покажи сообщения", IntentEngine.Reason.INFLECTED_FORM, false),
            inbox("входящие", IntentEngine.Reason.SYNONYM, true),
            inbox("проверь сообщения", IntentEngine.Reason.ALTERNATIVE, false),
            inbox("саобщения", IntentEngine.Reason.PHONETIC_FORM, false),
            new IntentEngine.Phrase("который час", IntentEngine.Intent.SHOW_TIME, IntentEngine.Reason.ALLOWED_PHRASE, false)));

    static IntentEngine.Phrase inbox(String phrase, IntentEngine.Reason reason, boolean fuzzy) {
        return new IntentEngine.Phrase(phrase, IntentEngine.Intent.SMART_INBOX, reason, fuzzy);
    }
}
