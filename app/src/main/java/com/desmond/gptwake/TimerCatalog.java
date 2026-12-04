package com.desmond.gptwake;

import java.util.*;
import java.util.function.Predicate;

/** Bounded exact phrases, independent of the established built-in and custom grammars. */
public final class TimerCatalog {
    private static final String[] SMALL={"","один","два","три","четыре","пять","шесть","семь","восемь","девять","десять","одиннадцать","двенадцать","тринадцать","четырнадцать","пятнадцать","шестнадцать","семнадцать","восемнадцать","девятнадцать"};
    private static final String[] TENS={"","","двадцать","тридцать","сорок","пятьдесят","шестьдесят"};
    private static final Map<String,Integer> ALL=build();
    private final Map<String,String> tokens;
    private final Map<String,Integer> seconds;
    final int conflicts,skipped;
    static String feminine(int n){
        if(n<1||n>60)throw new IllegalArgumentException("Range");
        if(n==1)return "одну";
        if(n==2)return "две";
        if(n<20)return SMALL[n];
        return TENS[n/10]+(n%10==0?"":" "+feminine(n%10));
    }
    private static String unit(int n,boolean minutes){
        int last=n%10;
        int form=n%100>=11&&n%100<=14?2:last==1?0:last>=2&&last<=4?1:2;
        return (minutes?new String[]{"минуту","минуты","минут"}:new String[]{"секунду","секунды","секунд"})[form];
    }
    private static Map<String,Integer> build(){
        Map<String,Integer> out=new LinkedHashMap<>();
        for(String prefix:List.of("джарвис поставь таймер на ","джарвис таймер на "))
            for(int n=1;n<=60;n++)for(boolean minutes:new boolean[]{false,true})
                out.put(prefix+feminine(n)+" "+unit(n,minutes),n*(minutes?60:1));
        return Collections.unmodifiableMap(out);
    }
    private static String key(String s){return s.replace('ё','е');}
    public static boolean reservedPhrase(String s){return ALL.containsKey(key(s));}
    public static int conflictCount(List<CommandRegistry.Rule> rules){
        int n=0;for(CommandRegistry.Rule r:rules)if(reservedPhrase(r.phrase))n++;return n;
    }
    TimerCatalog(List<CommandRegistry.Rule> rules,Predicate<String> known){
        Set<String> blocked=new HashSet<>();
        for(CommandRegistry.Rule r:CommandRegistry.validate(rules))blocked.add(key(r.phrase));
        Map<String,String> p=new LinkedHashMap<>();Map<String,Integer> v=new LinkedHashMap<>();
        int c=0,s=0;
        for(Map.Entry<String,Integer> entry:ALL.entrySet()){
            String phrase=entry.getKey();
            if(blocked.contains(key(phrase))||RussianWakeGate.allowed(phrase)){c++;continue;}
            boolean ok=true;
            for(String w:phrase.split(" "))if(!known.test(w)){ok=false;break;}
            if(!ok){s++;continue;}
            String token="@timer:"+UUID.randomUUID().toString();
            p.put(phrase,token);v.put(token,entry.getValue());
        }
        tokens=Collections.unmodifiableMap(p);seconds=Collections.unmodifiableMap(v);
        conflicts=c;skipped=s;
    }
    static TimerCatalog empty(){return new TimerCatalog(List.of(),w->false);}
    Set<String> phrases(){return tokens.keySet();}
    boolean candidate(String s){return s!=null&&tokens.containsKey(s);}
    String match(String free,String limited){return free!=null&&free.equals(limited)?tokens.get(free):null;}
    Integer value(String token){return seconds.get(token);}
    static boolean isToken(String s){return s!=null&&s.startsWith("@timer:");}
    static boolean validSeconds(int seconds){return seconds>=1&&seconds<=3600&&(seconds<=60||seconds%60==0);}
}
