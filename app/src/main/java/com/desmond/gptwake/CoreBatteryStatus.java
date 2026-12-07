package com.desmond.gptwake;

import java.util.OptionalInt;

/** Read-only value policy. No Android permissions, I/O or command dispatch. */
final class CoreBatteryStatus {
    private static final String[] SMALL = {"ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять", "десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать", "девятнадцать"};
    private static final String[] TENS = {"", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят", "восемьдесят", "девяносто"};
    private CoreBatteryStatus() {}

    static OptionalInt capacity(int raw) {
        return raw >= 0 && raw <= 100 ? OptionalInt.of(raw) : OptionalInt.empty();
    }

    private static String number(int n) {
        if (n == 100) return "сто";
        if (n < 20) return SMALL[n];
        return TENS[n / 10] + (n % 10 == 0 ? "" : " " + SMALL[n % 10]);
    }

    static String speech(int raw) {
        return speech(raw, true);
    }

    static String speech(int raw, boolean salute) {
        String ending = salute ? ", сэр." : ".";
        if (capacity(raw).isEmpty()) return "Не удалось определить заряд батареи" + ending;
        int tail = raw % 100;
        String unit = tail >= 11 && tail <= 14 ? "процентов"
                : raw % 10 == 1 ? "процент" : raw % 10 >= 2 && raw % 10 <= 4 ? "процента" : "процентов";
        return "Заряд батареи — " + number(raw) + " " + unit + ending;
    }
}
