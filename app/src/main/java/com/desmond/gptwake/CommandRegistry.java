package com.desmond.gptwake;

import java.util.*;
import java.util.regex.Pattern;

/** Closed registry for the editor alpha. Not connected to execution. */
public final class CommandRegistry {
    public static final int MAX_RULES=32, MAX_PHRASE=80, MAX_REPLY=120;
    private static final Pattern PHRASE=Pattern.compile("джарвис(?: [а-яё]+){1,6}");
    private static final Pattern ID=Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private static final Set<String> SERVICE=Set.of("джарвис","привет джарвис",
        "привет как дела","добрый вечер джарвис","привет друг","привет джарвис включи музыку",
        "привет жарко","привет алекс","привет сервис","что нового","доброе утро","привет","[unk]");
    public enum Action {
        TIME(RussianWakeGate.TIME,false), TORCH_ON(RussianWakeGate.TORCH_ON,true),
        TORCH_OFF(RussianWakeGate.TORCH_OFF,true), QUIETER(RussianWakeGate.QUIETER,true),
        LOUDER(RussianWakeGate.LOUDER,true), DIAGNOSTIC(RussianWakeGate.DIAGNOSTIC,false),
        READY(RussianWakeGate.READY,true);
        public final String canonical;
        public final boolean customReply;
        Action(String canonical,boolean customReply){this.canonical=canonical;this.customReply=customReply;}
    }
    public static final class Rule {
        public final String id,phrase,reply;
        public final Action action;
        public final boolean enabled;
        public Rule(String id,String phrase,Action action,boolean enabled,String reply){
            this.id=id;this.phrase=phrase;this.action=action;this.enabled=enabled;this.reply=reply;
        }
    }
    public enum Error { PHRASE, RESERVED, DUPLICATE, LIMIT, REPLY, ACTION, DATA, ACTIVE, STORAGE }
    public static final class Invalid extends IllegalArgumentException {
        public final Error error;
        public Invalid(Error error){super(error.name());this.error=error;}
    }
    private CommandRegistry(){}
    public static String normalize(String raw){
        if(raw==null || raw.length()>256)throw new Invalid(Error.PHRASE);
        return raw.strip().toLowerCase(Locale.ROOT).replaceFirst("^джарвис\\s*,\\s*","джарвис ")
            .replaceAll("\\s+"," ").strip();
    }
    private static String key(String s){return s.replace('ё','е');}
    private static boolean reserved(String s){
        String k=key(s);
        if(SERVICE.contains(k)||RussianWakeGate.allowed(k))return true;
        for(String p:RussianWakeGate.DEVICE)if(key(p).equals(k))return true;
        for(String p:RussianWakeGate.GPT_PHRASES)if(key(p).equals(k))return true;
        return false;
    }
    public static Rule make(String id,String raw,Action action,boolean enabled,String reply){
        String p=normalize(raw);
        if(p.length()>MAX_PHRASE||!PHRASE.matcher(p).matches())throw new Invalid(Error.PHRASE);
        if(reserved(p))throw new Invalid(Error.RESERVED);
        if(id==null||!ID.matcher(id).matches())throw new Invalid(Error.DATA);
        if(action==null)throw new Invalid(Error.ACTION);
        if(reply==null||reply.length()>MAX_REPLY||reply.codePoints().anyMatch(Character::isISOControl))
            throw new Invalid(Error.REPLY);
        String r=reply.strip();
        if(!action.customReply&&!r.isEmpty())throw new Invalid(Error.REPLY);
        return new Rule(id,p,action,enabled,r);
    }
    /** Defensive immutable snapshot; disabled rules also reserve their phrases. */
    public static List<Rule> validate(List<Rule> rules){
        if(rules==null)throw new Invalid(Error.DATA);
        if(rules.size()>MAX_RULES)throw new Invalid(Error.LIMIT);
        Set<String> ids=new HashSet<>(),phrases=new HashSet<>();
        List<Rule> out=new ArrayList<>();
        for(Rule r:rules){
            if(r==null)throw new Invalid(Error.DATA);
            Rule checked=make(r.id,r.phrase,r.action,r.enabled,r.reply);
            if(!ids.add(checked.id)||!phrases.add(key(checked.phrase)))throw new Invalid(Error.DUPLICATE);
            out.add(checked);
        }
        return List.copyOf(out);
    }
    public static List<Rule> upsert(List<Rule> existing,Rule rule){
        List<Rule> next=new ArrayList<>(validate(existing));
        boolean found=false;
        for(int i=0;i<next.size();i++)if(next.get(i).id.equals(rule.id)){
            next.set(i,rule);found=true;break;
        }
        if(!found)next.add(rule);
        return validate(next);
    }
    public static List<Rule> remove(List<Rule> existing,String id){
        List<Rule> next=new ArrayList<>(validate(existing));
        next.removeIf(r->r.id.equals(id));
        return validate(next);
    }
    public static Map<String,Rule> snapshot(List<Rule> existing){
        Map<String,Rule> active=new LinkedHashMap<>();
        for(Rule r:validate(existing))if(r.enabled)active.put(r.phrase,r);
        return Collections.unmodifiableMap(active);
    }
}
