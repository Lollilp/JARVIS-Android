package com.desmond.gptwake;

import java.util.*;
import java.util.function.Predicate;

/** Session-local immutable mapping. Opaque tokens keep user phrases out of application logs. */
final class CommandSnapshot {
    private static final String PREFIX="@custom:";
    private final Map<String,String> tokensByPhrase;
    private final Map<String,CommandRegistry.Rule> rulesByToken;
    private final int skipped;
    CommandSnapshot(List<CommandRegistry.Rule> rules,Predicate<String> inVocabulary){
        Map<String,String> phrases=new LinkedHashMap<>();
        Map<String,CommandRegistry.Rule> tokens=new LinkedHashMap<>();
        int rejected=0;
        for(CommandRegistry.Rule rule:CommandRegistry.validate(rules)){
            if(!rule.enabled)continue;
            boolean known=true;
            for(String word:rule.phrase.split(" "))if(!inVocabulary.test(word)){known=false;break;}
            if(!known){rejected++;continue;}
            String token=PREFIX+tokens.size();
            phrases.put(rule.phrase,token);tokens.put(token,rule);
        }
        tokensByPhrase=Collections.unmodifiableMap(phrases);
        rulesByToken=Collections.unmodifiableMap(tokens);
        skipped=rejected;
    }
    static CommandSnapshot empty(){return new CommandSnapshot(List.of(),w->false);}
    Set<String> phrases(){return tokensByPhrase.keySet();}
    int skipped(){return skipped;}
    boolean candidate(String text){return text!=null&&tokensByPhrase.containsKey(text);}
    CommandRegistry.Rule candidateRule(String phrase){return rule(tokensByPhrase.get(phrase));}
    String match(String free,String restricted){
        return free!=null&&free.equals(restricted)?tokensByPhrase.get(free):null;
    }
    CommandRegistry.Rule rule(String token){return rulesByToken.get(token);}
    static boolean isCustom(String token){return token!=null&&token.startsWith(PREFIX);}
    static String answer(CommandRegistry.Rule rule,boolean ok,String fallback){
        return ok&&rule!=null&&rule.action.customReply&&!rule.reply.isEmpty()?rule.reply:fallback;
    }
}
