package com.desmond.gptwake;

final class RussianSpeechText {
    private static final String[] SMALL={"ноль","один","два","три","четыре","пять","шесть","семь","восемь","девять","десять","одиннадцать","двенадцать","тринадцать","четырнадцать","пятнадцать","шестнадцать","семнадцать","восемнадцать","девятнадцать"};
    private static final String[] TENS={"","","двадцать","тридцать","сорок","пятьдесят"};
    private RussianSpeechText(){}
    static String number(int n,boolean female) {
        if(n<0||n>59)throw new IllegalArgumentException("Number");
        if(n<20)return female&&n==1?"одна":female&&n==2?"две":SMALL[n];
        return TENS[n/10]+(n%10==0?"":" "+number(n%10,female));
    }
    static String noun(int n,String one,String few,String many) {
        return n%100>=11&&n%100<=14?many:n%10==1?one:n%10>=2&&n%10<=4?few:many;
    }
    static String time(int hour,int minute) {
        if(hour<0||hour>23||minute<0||minute>59)throw new IllegalArgumentException("Clock");
        return "Сейчас "+number(hour,false)+" "+noun(hour,"час","часа","часов")+" "
            +number(minute,true)+" "+noun(minute,"минута","минуты","минут")+", сэр.";
    }
    private static final String[] DAYS = {"", "первое", "второе", "третье", "четвёртое", "пятое", "шестое",
        "седьмое", "восьмое", "девятое", "десятое", "одиннадцатое", "двенадцатое", "тринадцатое",
        "четырнадцатое", "пятнадцатое", "шестнадцатое", "семнадцатое", "восемнадцатое", "девятнадцатое", "двадцатое"};
    private static final java.time.format.DateTimeFormatter RUSSIAN_MONTH =
            java.time.format.DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.forLanguageTag("ru"));
    static String date(java.time.LocalDate date) {
        int day = date.getDayOfMonth();
        String ordinal = day <= 20 ? DAYS[day] : day < 30 ? "двадцать " + DAYS[day - 20]
                : day == 30 ? "тридцатое" : "тридцать первое";
        String dayAndMonth = date.format(RUSSIAN_MONTH);
        return "Сегодня " + ordinal + dayAndMonth.substring(dayAndMonth.indexOf(' ')) + ", сэр.";
    }
    static String ready(int variant) {
        return new String[]{"Да, сэр. Слушаю вас.","К вашим услугам, сэр.","Разумеется, сэр. Я на связи."}[Math.floorMod(variant,3)];
    }
    static String dismiss(int variant) {
        return new String[]{"Как пожелаете, сэр.","Принято, сэр. Ожидаю указаний.","Хорошо, сэр."}[Math.floorMod(variant,3)];
    }
}
