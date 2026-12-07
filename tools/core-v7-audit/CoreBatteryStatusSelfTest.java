package com.desmond.gptwake;

public final class CoreBatteryStatusSelfTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Battery policy failed");
    }
    public static void main(String[] args) {
        int cases = 0;
        for (int n = 0; n <= 100; n++) {
            check(CoreBatteryStatus.capacity(n).orElse(-1) == n);
            String spoken = CoreBatteryStatus.speech(n);
            check(spoken.startsWith("Заряд батареи — ") && spoken.endsWith(", сэр."));
            check(spoken.codePoints().noneMatch(Character::isDigit));
            cases++;
        }
        for (int n : new int[]{Integer.MIN_VALUE, -100, -1, 101, 200, Integer.MAX_VALUE}) {
            check(CoreBatteryStatus.capacity(n).isEmpty());
            check(CoreBatteryStatus.speech(n).equals("Не удалось определить заряд батареи, сэр."));
            cases++;
        }
        int[] values = {0, 1, 2, 4, 5, 11, 14, 21, 22, 64, 70, 89, 91, 99, 100};
        String[] expected = {"ноль процентов", "один процент", "два процента", "четыре процента", "пять процентов", "одиннадцать процентов", "четырнадцать процентов", "двадцать один процент", "двадцать два процента", "шестьдесят четыре процента", "семьдесят процентов", "восемьдесят девять процентов", "девяносто один процент", "девяносто девять процентов", "сто процентов"};
        for (int i = 0; i < values.length; i++) {
            check(CoreBatteryStatus.speech(values[i]).equals("Заряд батареи — " + expected[i] + ", сэр."));
            cases++;
        }
        System.out.println("PASS " + cases + " battery value/format cases");
    }
}
