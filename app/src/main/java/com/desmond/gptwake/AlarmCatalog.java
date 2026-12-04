package com.desmond.gptwake;
import java.util.*;
import java.util.function.Predicate;

/** Bounded, exact 24-hour grammar. No inferred dates or times. */
public final class AlarmCatalog {
    private static final String[] HOURS={"ноль","один","два","три","четыре","пять","шесть","семь","восемь","девять","десять","одиннадцать","двенадцать","тринадцать","четырнадцать","пятнадцать","шестнадцать","семнадцать","восемнадцать","девятнадцать","двадцать","двадцать один","двадцать два","двадцать три"};
    private static final Map<String,Integer> ALL=build();
    private final Map<String,String> tokens;
    private final Map<String,Integer> values;
    final int skipped,conflicts;
    private static int form(int n){return n%100>=11&&n%100<=14?2:n%10==1?0:n%10>=2&&n%10<=4?1:2;}
    private static Map<String,Integer> build(){
        Map<String,Integer> out=new LinkedHashMap<>();
        for(int h=0;h<24;h++){
            String prefix="джарвис будильник на "+HOURS[h]+" "+new String[]{"час","часа","часов"}[form(h)];
            out.put(prefix,h*60);
            for(int m=1;m<60;m++)out.put(prefix+" "+TimerCatalog.feminine(m)+" "+new String[]{"минуту","минуты","минут"}[form(m)],h*60+m);
        }
        for(int h=1;h<12;h++){
            out.put("джарвис будильник на "+HOURS[h]+" утра",h*60);
            out.put("джарвис разбуди меня в "+HOURS[h]+" утра",h*60);
        }
        return Collections.unmodifiableMap(out);
    }
    private static String key(String s){return s.replace('ё','е');}
    public static int conflictCount(List<CommandRegistry.Rule> rules){
        int n=0;for(CommandRegistry.Rule r:rules)if(ALL.containsKey(key(r.phrase)))n++;return n;
    }
    AlarmCatalog(List<CommandRegistry.Rule> rules,Predicate<String> known){
        Set<String> blocked=new HashSet<>();
        for(CommandRegistry.Rule r:CommandRegistry.validate(rules))blocked.add(key(r.phrase));
        Map<String,String> p=new LinkedHashMap<>();Map<String,Integer> v=new LinkedHashMap<>();
        Map<String,Boolean> vocabulary=new HashMap<>();
        int c=0,s=0;
        for(Map.Entry<String,Integer> entry:ALL.entrySet()){
            String phrase=entry.getKey();
            if(blocked.contains(key(phrase))||RussianWakeGate.allowed(phrase)){c++;continue;}
            boolean ok=true;
            for(String w:phrase.split(" "))if(!vocabulary.computeIfAbsent(w,known::test)){ok=false;break;}
            if(!ok){s++;continue;}
            String token="@alarm:"+UUID.randomUUID();
            p.put(phrase,token);v.put(token,entry.getValue());
        }
        tokens=Collections.unmodifiableMap(p);values=Collections.unmodifiableMap(v);
        skipped=s;conflicts=c;
    }
    static AlarmCatalog empty(){return new AlarmCatalog(List.of(),w->false);}
    Set<String> phrases(){return tokens.keySet();}
    boolean candidate(String s){return s!=null&&tokens.containsKey(s);}
    String match(String free,String limited){return free!=null&&free.equals(limited)?tokens.get(free):null;}
    Integer value(String token){return values.get(token);}
    static boolean isToken(String s){return s!=null&&s.startsWith("@alarm:");}
    static boolean valid(int minuteOfDay){return minuteOfDay>=0&&minuteOfDay<1440;}
}
