package com.desmond.cloudcore;

import java.util.UUID;

/** Session-only metadata. IDs identify an aggregate series, never a device. */
record TestSeries(UUID id, Environment environment, Speech speech, int libraryVersion) {
    enum Environment {
        UNCONFIRMED("Фон не подтверждён"), QUIET("Тихая обстановка"),
        STEADY_NOISE("Ровный фоновый шум"), BACKGROUND_SPEECH("Посторонняя речь");
        final String title;
        Environment(String title) { this.title = title; }
    }

    enum Speech {
        UNCONFIRMED("Манера речи не подтверждена"), NATURAL("Обычная речь"), QUIET("Тихая речь"), SLOW("Медленная речь");
        final String title;
        Speech(String title) { this.title = title; }
    }

    static TestSeries start(Environment environment, Speech speech, int libraryVersion) {
        return new TestSeries(UUID.randomUUID(), environment, speech, libraryVersion);
    }
}
