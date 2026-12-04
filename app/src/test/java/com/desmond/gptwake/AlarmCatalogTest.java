package com.desmond.gptwake;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
public class AlarmCatalogTest {
    static int value(AlarmCatalog c,String p){return c.value(c.match(p,p));}
    @Test public void boundsAndWholePhrase(){
        AlarmCatalog c=new AlarmCatalog(List.of(),w->true);
        assertEquals(1462,c.phrases().size());
        assertEquals(0,value(c,"джарвис будильник на ноль часов"));
        assertEquals(425,value(c,"джарвис будильник на семь часов пять минут"));
        assertEquals(1170,value(c,"джарвис будильник на девятнадцать часов тридцать минут"));
        assertEquals(1439,value(c,"джарвис будильник на двадцать три часа пятьдесят девять минут"));
        assertEquals(420,value(c,"джарвис разбуди меня в семь утра"));
        assertNull(c.match("джарвис будильник на семь","джарвис будильник на семь"));
        assertNull(c.match("джарвис будильник на двадцать четыре часа","джарвис будильник на двадцать четыре часа"));
        assertNull(c.match("джарвис будильник на семь часов шестьдесят минут","джарвис будильник на семь часов шестьдесят минут"));
        assertNull(c.match("джарвис будильник на семь утра","джарвис будильник на восемь утра"));
        assertFalse(AlarmCatalog.valid(-1));assertFalse(AlarmCatalog.valid(1440));
    }
    @Test public void conflictAndVocabulary(){
        var rule=CommandRegistry.make("a","джарвис будильник на семь утра",CommandRegistry.Action.READY,false,"");
        AlarmCatalog c=new AlarmCatalog(List.of(rule),w->!w.equals("разбуди"));
        assertEquals(1,c.conflicts);assertEquals(11,c.skipped);
        assertNull(c.match(rule.phrase,rule.phrase));assertNull(c.value("@alarm:unknown"));
    }
}
