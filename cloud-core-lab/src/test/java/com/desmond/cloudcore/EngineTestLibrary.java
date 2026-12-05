package com.desmond.cloudcore;

import java.util.List;

final class EngineTestLibrary {
    static final IntentEngine ENGINE = new IntentEngine(2, List.of(
            inbox("сообщения", IntentEngine.Reason.ALLOWED_PHRASE, true),
            inbox("сообщение", IntentEngine.Reason.ALLOWED_PHRASE, true),
            inbox("покажи сообщения", IntentEngine.Reason.INFLECTED_FORM, false),
            inbox("входящие", IntentEngine.Reason.SYNONYM, true),
            inbox("проверь сообщения", IntentEngine.Reason.ALTERNATIVE, false),
            inbox("саобщения", IntentEngine.Reason.PHONETIC_FORM, false),
            inbox("прочитай сообщения", IntentEngine.Reason.INFLECTED_FORM, false),
            inbox("посмотри новые сообщения", IntentEngine.Reason.ALTERNATIVE, false),
            inbox("покажи новые сообщения", IntentEngine.Reason.ALTERNATIVE, false),
            inbox("покажи новое сообщение", IntentEngine.Reason.INFLECTED_FORM, false),
            new IntentEngine.Phrase("который час", IntentEngine.Intent.SHOW_TIME, IntentEngine.Reason.ALLOWED_PHRASE, false),
            new IntentEngine.Phrase("какая сегодня дата", new IntentEngine.Intent("SHOW_DATE"),
                    IntentEngine.Reason.ALLOWED_PHRASE, false),
            new IntentEngine.Phrase("заряд батареи", new IntentEngine.Intent("BATTERY_STATUS"),
                    IntentEngine.Reason.ALLOWED_PHRASE, false)));

    static IntentEngine.Phrase inbox(String phrase, IntentEngine.Reason reason, boolean fuzzy) {
        return new IntentEngine.Phrase(phrase, IntentEngine.Intent.SMART_INBOX, reason, fuzzy);
    }
}
