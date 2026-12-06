package com.desmond.gptwake;

import java.util.*;
import java.util.regex.Pattern;

/** Closed, typed command registry. */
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
        READY(RussianWakeGate.READY,true),
        OPEN_APP("@action:open_app",false), BRIGHTNESS_UP("@action:brightness_up",true),
        BRIGHTNESS_DOWN("@action:brightness_down",true), BRIGHTNESS_LOW("@action:brightness_low",true),
        BRIGHTNESS_MEDIUM("@action:brightness_medium",true), BRIGHTNESS_HIGH("@action:brightness_high",true),
        MEDIA_PLAY("@action:media_play",false),MEDIA_PAUSE("@action:media_pause",false),
        MEDIA_NEXT("@action:media_next",false),MEDIA_PREVIOUS("@action:media_previous",false), CALL_CONTACT("@action:call_contact",false), TELEGRAM_CHAT("@action:telegram_chat",false);
        public boolean media(){return this==MEDIA_PLAY||this==MEDIA_PAUSE||this==MEDIA_NEXT||this==MEDIA_PREVIOUS;}
        public boolean systemControl(){return canonical.startsWith("@action:");}
        public final String canonical;
        public final boolean customReply;
        Action(String canonical,boolean customReply){this.canonical=canonical;this.customReply=customReply;}
    }
    public static final class Rule {
        public final String id,phrase,reply,target;
        public final Action action;
        public final boolean enabled;
        public Rule(String id,String phrase,Action action,boolean enabled,String reply){
            this(id,phrase,action,enabled,reply,"");
        }
        public Rule(String id,String phrase,Action action,boolean enabled,String reply,String target){
            this.id=id;this.phrase=phrase;this.action=action;this.enabled=enabled;this.reply=reply;this.target=target;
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
        return raw.trim().toLowerCase(Locale.ROOT).replaceFirst("^джарвис\\s*,\\s*","джарвис ")
            .replaceAll("\\s+"," ").trim();
    }
    private static String key(String s){return s.replace('ё','е');}
    private static boolean reserved(String s){
        String k=key(s);
        // Beta 6.0 allowed this phrase in saved custom rules. Keep those rules usable on update.
        if (RussianWakeGate.DATE.equals(k)) return false;
        if(SERVICE.contains(k)||RussianWakeGate.allowed(k))return true;
        for(String p:RussianWakeGate.DEVICE)if(key(p).equals(k))return true;
        for(String p:RussianWakeGate.GPT_PHRASES)if(key(p).equals(k))return true;
        return false;
    }
    public static Rule make(String id,String raw,Action action,boolean enabled,String reply){
        return make(id,raw,action,enabled,reply,"");
    }
    public static Rule make(String id,String raw,Action action,boolean enabled,String reply,String target){
        String p=normalize(raw);
        if(p.length()>MAX_PHRASE||!PHRASE.matcher(p).matches())throw new Invalid(Error.PHRASE);
        if(reserved(p))throw new Invalid(Error.RESERVED);
        if(id==null||!ID.matcher(id).matches())throw new Invalid(Error.DATA);
        if(action==null)throw new Invalid(Error.ACTION);
        if(reply==null||reply.length()>MAX_REPLY||reply.codePoints().anyMatch(Character::isISOControl))
            throw new Invalid(Error.REPLY);
        String r=reply.trim();
        if(!action.customReply&&!r.isEmpty())throw new Invalid(Error.REPLY);
        if(target==null||target.length()>255)throw new Invalid(Error.ACTION);
        if(action==Action.OPEN_APP){
            if(target.isEmpty()){if(enabled)throw new Invalid(Error.ACTION);}
            else if(!target.matches("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+"))throw new Invalid(Error.ACTION);
        }else if(action==Action.CALL_CONTACT){
            if(target.isEmpty()){if(enabled)throw new Invalid(Error.ACTION);}
            else if(!CallTargets.valid(target))throw new Invalid(Error.ACTION);
        }else if(action==Action.TELEGRAM_CHAT){
            if(target.isEmpty()){if(enabled)throw new Invalid(Error.ACTION);}
            else if(!TelegramTargets.valid(target))throw new Invalid(Error.ACTION);
        }else if(!target.isEmpty())throw new Invalid(Error.ACTION);
        return new Rule(id,p,action,enabled,r,target);
    }
    /** Defensive immutable snapshot; disabled rules also reserve their phrases. */
    public static List<Rule> validate(List<Rule> rules){
        if(rules==null)throw new Invalid(Error.DATA);
        if(rules.size()>MAX_RULES)throw new Invalid(Error.LIMIT);
        Set<String> ids=new HashSet<>(),phrases=new HashSet<>();
        List<Rule> out=new ArrayList<>();
        for(Rule r:rules){
            if(r==null)throw new Invalid(Error.DATA);
            Rule checked=make(r.id,r.phrase,r.action,r.enabled,r.reply,r.target);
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
