package com.desmond.cloudcore;

import java.util.Arrays;
import java.util.Locale;

final class LabScore {
    enum Scenario {
        NAME("Имя отдельно", "джарвис"),
        GREETING("Обычное приветствие", "привет джарвис"),
        SLOW("Медленное приветствие", "привет джарвис"),
        NOISE("Приветствие на фоне шума", "привет джарвис"),
        INBOX("Фраза Smart Inbox", "джарвис сообщения"),
        INBOX_NOISE("Фраза Smart Inbox в шуме", "джарвис сообщения"),
        SIMILAR("Похожее имя", "привет дарвис"),
        NEGATION("Отрицание", "джарвис без сообщений"),
        SILENCE("Тишина", "");

        final String title, reference;
        Scenario(String title, String reference) {
            this.title = title;
            this.reference = reference;
        }
    }

    record Score(boolean exact, boolean name, boolean insertedName, boolean falseCommand,
                 int errors, int referenceWords) {}

    static Score score(Scenario scenario, String transcript) {
        String expected = scenario.reference;
        String heard = transcript.toLowerCase(Locale.ROOT).replace('ё', 'е')
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        String[] actual = words(heard);
        boolean name = containsName(actual);
        String[] reference = words(expected);
        boolean exact = expected.equals(heard);
        boolean falseCommand = !exact && (heard.equals("джарвис сообщения") || heard.equals("привет джарвис"));
        return new Score(exact, name, name && !containsName(reference), falseCommand,
                distance(reference, actual), reference.length);
    }

    private static String[] words(String text) {
        return text.isEmpty() ? new String[0] : text.split(" ");
    }

    private static boolean containsName(String[] words) {
        return Arrays.asList(words).contains("джарвис");
    }

    private static int distance(String[] reference, String[] actual) {
        int[] row = new int[reference.length + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        int seen = 0;
        for (String word : actual) {
            int previous = row[0];
            row[0] = ++seen;
            for (int j = 1; j < row.length; j++) {
                int old = row[j];
                int replace = previous + (reference[j - 1].equals(word) ? 0 : 1);
                row[j] = Math.min(replace, Math.min(old + 1, row[j - 1] + 1));
                previous = old;
            }
        }
        return row[reference.length];
    }
}
