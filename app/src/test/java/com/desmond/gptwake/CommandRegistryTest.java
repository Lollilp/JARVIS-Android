package com.desmond.gptwake;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;

public class CommandRegistryTest {
    private CommandRegistry.Rule rule(String id,String p,boolean enabled){
        return CommandRegistry.make(id,p,CommandRegistry.Action.TORCH_ON,enabled,"Готово, сэр.");
    }
    private void reject(CommandRegistry.Error expected,Runnable r){
        try{r.run();fail("Expected "+expected);}
        catch(CommandRegistry.Invalid e){assertEquals(expected,e.error);}
    }
    @Test public void normalizeAndCrud(){
        CommandRegistry.Rule r=rule("a"," Джарвис,  дай свет ",true);
        assertEquals("джарвис дай свет",r.phrase);
        var rules=CommandRegistry.upsert(List.of(),r);
        assertEquals(1,rules.size());
        rules=CommandRegistry.upsert(rules,rule("a","джарвис дай свет",false));
        assertTrue(CommandRegistry.snapshot(rules).isEmpty());
        assertTrue(CommandRegistry.remove(rules,"a").isEmpty());
        assertEquals(1,CommandRegistry.snapshot(List.of(r)).size());
    }
    @Test public void reservedAndInvalid(){
        for(String p:List.of("джарвис включи фонарь","джарвис отбой","джарвис запусти чат","джарвис режим ожидания"))
            reject(CommandRegistry.Error.RESERVED,()->rule("a",p,true));
        for(String p:List.of("дай свет","джарвис 123","джарвис abc","джарвис","джарвис один два три четыре пять шесть семь"))
            reject(CommandRegistry.Error.PHRASE,()->rule("a",p,true));
        reject(CommandRegistry.Error.REPLY,()->CommandRegistry.make("a","джарвис время",CommandRegistry.Action.TIME,true,"Неверное время"));
        reject(CommandRegistry.Error.REPLY,()->ruleWithReply("строка\nстрока"));
        reject(CommandRegistry.Error.REPLY,()->ruleWithReply("а".repeat(121)));
    }
    private void ruleWithReply(String reply){CommandRegistry.make("a","джарвис дай свет",CommandRegistry.Action.READY,true,reply);}
    @Test public void duplicateAndLimit(){
        reject(CommandRegistry.Error.DUPLICATE,()->CommandRegistry.validate(List.of(rule("a","джарвис огонёк",false),rule("b","джарвис огонек",true))));
        reject(CommandRegistry.Error.DUPLICATE,()->CommandRegistry.validate(List.of(rule("a","джарвис дай свет",true),rule("a","джарвис свет сюда",true))));
        var rules=new ArrayList<CommandRegistry.Rule>();
        for(int i=0;i<33;i++)rules.add(rule("a"+i,"джарвис свет "+(char)('а'+i%32)+(i<32?"":"а"),true));
        reject(CommandRegistry.Error.LIMIT,()->CommandRegistry.validate(rules));
    }
    @Test public void immutableSnapshot(){
        var snap=CommandRegistry.snapshot(List.of(rule("a","джарвис дай свет",true)));
        assertThrows(UnsupportedOperationException.class,()->snap.clear());
    }
}
