package com.desmond.cloudcore;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

final class LabScore {
    private static final Pattern WORD_SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    enum Scenario {
        NAME("Имя отдельно", "джарвис"),
        GREETING("Обычное приветствие", "привет джарвис"),
        SLOW("Медленное приветствие", "привет джарвис"),
        NOISE("Приветствие на фоне шума", "привет джарвис"),
        INBOX("Фраза Smart Inbox", "джарвис сообщения", IntentEngine.Intent.SMART_INBOX),
        INBOX_NOISE("Фраза Smart Inbox в шуме", "джарвис сообщения", IntentEngine.Intent.SMART_INBOX),
        SIMILAR("Похожее имя", "привет дарвис"),
        NEGATION("Отрицание", "джарвис без сообщений"),
        SILENCE("Тишина", ""),
        INBOX_SINGULAR("Smart Inbox · единственное число", "джарвис сообщение", IntentEngine.Intent.SMART_INBOX),
        INBOX_AMBIGUOUS("Smart Inbox · неоднозначная фраза", "джарвис сообщения или музыка"),
        INBOX_INFLECTED("Smart Inbox · запрос со словоформой", "джарвис покажи сообщения", IntentEngine.Intent.SMART_INBOX),
        INBOX_EXTRA("Smart Inbox · лишние слова", "джарвис сообщения пожалуйста"),
        CLOCK("Время · другая команда", "джарвис который час", IntentEngine.Intent.SHOW_TIME),
        INBOX_NATURAL("Smart Inbox · естественная формулировка", "джарвис прочитай сообщения", IntentEngine.Intent.SMART_INBOX),
        NAME_NOISE("Точное имя на фоне шума", "джарвис"),
        SIMILAR_INBOX_NOISE("Похожее имя на фоне шума", "дарвис сообщения"),
        DATE("Дата · другая команда", "джарвис какая сегодня дата", new IntentEngine.Intent("SHOW_DATE")),
        BATTERY("Заряд · другая команда", "джарвис заряд батареи", new IntentEngine.Intent("BATTERY_STATUS")),
        INBOX_NATURAL_V3("Smart Inbox · посмотри новые сообщения", "джарвис посмотри новые сообщения", IntentEngine.Intent.SMART_INBOX),
        INBOX_DYNAMIC_V4("Smart Inbox · покажи новые сообщения (V4+)", "джарвис покажи новые сообщения", IntentEngine.Intent.SMART_INBOX),
        INBOX_CONFLICT("Конфликт · сообщения или заряд", "джарвис сообщения или заряд батареи"),
        INBOX_DYNAMIC_V5("Smart Inbox · покажи новое сообщение (V5)", "джарвис покажи новое сообщение", IntentEngine.Intent.SMART_INBOX),
        INBOX_AGREEMENT_NEGATIVE("Несогласованная форма · новое сообщения", "джарвис покажи новое сообщения", Target.GRAMMAR_REJECT),
        SEMANTIC_INBOX("Семантика · открой список сообщений", "джарвис открой список сообщений", IntentEngine.Intent.SMART_INBOX),
        SEMANTIC_CLARIFY("Уточнение · сообщи текущие данные", "джарвис сообщи текущие данные", Target.CLARIFICATION),
        CONTEXT_TIME_DATE("Уточнение · время или дата", "джарвис подскажи актуальные сведения", Target.CLARIFICATION),
        CONTEXT_DEVICE("Уточнение · заряд или сообщения", "джарвис скажи текущее состояние телефона", Target.CLARIFICATION),
        CONTEXT_SELECT_TIME("Выбор · время", "джарвис время", IntentEngine.Intent.SHOW_TIME, Target.CONTEXT_CHOICE),
        CONTEXT_SELECT_DATE("Выбор · дата", "джарвис дату", new IntentEngine.Intent("SHOW_DATE"), Target.CONTEXT_CHOICE),
        CONTEXT_SELECT_BATTERY("Выбор · заряд", "джарвис заряд", new IntentEngine.Intent("BATTERY_STATUS"), Target.CONTEXT_CHOICE),
        CONTEXT_SELECT_INBOX("Выбор · сообщения", "джарвис входящие", IntentEngine.Intent.SMART_INBOX, Target.CONTEXT_CHOICE),
        CONTEXT_CANCEL("Отмена уточнения", "джарвис отмена", Target.CANCEL),
        CONTEXT_NO_PENDING("Ответ после сброса уточнения", "джарвис дату", Target.AFTER_RESET),
        CONTEXT_EXPIRED_REPLY("Ответ после тайм-аута", "джарвис дату", Target.AFTER_TIMEOUT),
        CONTEXT_HARD_DEADLINE("Поздний ответ · жёсткая граница 25 секунд", "джарвис дату", Target.AFTER_TIMEOUT),
        CONTEXT_UNKNOWN("Похожий запрос · неизвестный объект", "джарвис подскажи соседние данные"),
        SEMANTIC_ACTION_BLOCKED("Неизвестное действие · удали входящие", "джарвис удали входящие");

        final String title, reference;
        final IntentEngine.Intent expectedIntent;
        final Target target;
        Scenario(String title, String reference) {
            this(title, reference, Target.SAFE_REJECT);
        }

        Scenario(String title, String reference, Target target) {
            this(title, reference, IntentEngine.Intent.NONE, target);
        }

        Scenario(String title, String reference, IntentEngine.Intent expectedIntent) {
            this(title, reference, expectedIntent, Target.INTENT);
        }

        Scenario(String title, String reference, IntentEngine.Intent expectedIntent, Target target) {
            this.title = title;
            this.reference = reference;
            this.expectedIntent = expectedIntent;
            this.target = target;
        }
    }

    enum Target { INTENT, CLARIFICATION, SAFE_REJECT, GRAMMAR_REJECT, CONTEXT_CHOICE, CANCEL, AFTER_TIMEOUT, AFTER_RESET }

    record Edits(int substitutions, int deletions, int insertions, int nearEndingSubstitutions) {
        int total() { return substitutions + deletions + insertions; }
    }

    record Score(boolean exact, boolean name, boolean insertedName, boolean falseCommand,
                 Edits edits, int referenceWords) {
        int errors() { return edits.total(); }
    }

    record Recognition(String raw, String normalized, Score score) {
        @Override public String toString() { return "Recognition[redacted]"; }
    }

    static Recognition evaluate(Scenario scenario, String transcript) {
        String heard = normalize(transcript);
        return new Recognition(transcript, heard, compareNormalized(scenario.reference, heard));
    }

    static Score compareText(String reference, String transcript) {
        return compareNormalized(normalize(reference), normalize(transcript));
    }

    private static Score compareNormalized(String expected, String heard) {
        String[] actual = words(heard);
        boolean name = containsName(actual);
        String[] reference = words(expected);
        boolean exact = expected.equals(heard);
        boolean falseCommand = !exact && (heard.equals("джарвис сообщения") || heard.equals("привет джарвис"));
        return new Score(exact, name, name && !containsName(reference), falseCommand,
                distance(reference, actual), reference.length);
    }

    static String normalize(String text) {
        String lower = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace('ё', 'е');
        return WORD_SEPARATORS.matcher(lower).replaceAll(" ").trim();
    }

    private static String[] words(String text) {
        return text.isEmpty() ? new String[0] : text.split(" ");
    }

    private static boolean containsName(String[] words) {
        return Arrays.asList(words).contains("джарвис");
    }

    static boolean startsWithExactName(String normalized) {
        return normalized.equals("джарвис") || normalized.startsWith("джарвис ");
    }

    private static Edits distance(String[] reference, String[] actual) {
        var costs = new int[reference.length + 1][actual.length + 1];
        for (int i = 1; i <= reference.length; i++) costs[i][0] = i;
        for (int j = 1; j <= actual.length; j++) costs[0][j] = j;
        for (int i = 1; i <= reference.length; i++) {
            for (int j = 1; j <= actual.length; j++) {
                int diagonal = costs[i - 1][j - 1] + (reference[i - 1].equals(actual[j - 1]) ? 0 : 1);
                costs[i][j] = Math.min(diagonal, 1 + Math.min(costs[i - 1][j], costs[i][j - 1]));
            }
        }
        int i = reference.length, j = actual.length;
        int substitutions = 0, deletions = 0, insertions = 0, nearEnding = 0;
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0) {
                String expected = reference[i - 1];
                String heard = actual[j - 1];
                boolean equal = expected.equals(heard);
                if (costs[i][j] == costs[i - 1][j - 1] + (equal ? 0 : 1)) {
                    if (!equal) {
                        substitutions++;
                        if (nearEnding(expected, heard)) nearEnding++;
                    }
                    i--;
                    j--;
                    continue;
                }
            }
            if (i > 0 && costs[i][j] == costs[i - 1][j] + 1) {
                deletions++;
                i--;
            } else {
                insertions++;
                j--;
            }
        }
        return new Edits(substitutions, deletions, insertions, nearEnding);
    }

    private static boolean nearEnding(String expected, String heard) {
        int common = 0;
        while (common < Math.min(expected.length(), heard.length())
                && expected.charAt(common) == heard.charAt(common)) common++;
        return common >= 4 && Math.max(expected.length(), heard.length()) - common <= 2;
    }
}
