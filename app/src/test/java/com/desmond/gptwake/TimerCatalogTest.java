package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;
public class TimerCatalogTest {
    private static int value(TimerCatalog c,String p){return c.value(c.match(p,p));}
    @Test public void grammarAndRanges(){
        TimerCatalog c=new TimerCatalog(List.of(),w->true);
        assertEquals(240,c.phrases().size());
        assertEquals(1,value(c,"джарвис таймер на одну секунду"));
        assertEquals(120,value(c,"джарвис таймер на две минуты"));
        assertEquals(300,value(c,"джарвис поставь таймер на пять минут"));
        assertEquals(660,value(c,"джарвис таймер на одиннадцать минут"));
        assertEquals(1260,value(c,"джарвис таймер на двадцать одну минуту"));
        assertEquals(3540,value(c,"джарвис таймер на пятьдесят девять минут"));
        assertEquals(3600,value(c,"джарвис таймер на шестьдесят минут"));
        for(String p:List.of("джарвис таймер на ноль секунд","джарвис не ставь таймер на пять минут","джарвис таймер на шестьдесят одну минуту","таймер на пять минут","джарвис таймер на пять","джарвис таймер на пять минут пожалуйста"))
            assertNull(c.match(p,p));
        assertNull(c.match("джарвис таймер на пять минут","джарвис таймер на шесть минут"));
        assertFalse(TimerCatalog.validSeconds(0));assertFalse(TimerCatalog.validSeconds(61));assertFalse(TimerCatalog.validSeconds(3601));
    }
    @Test public void conflictsAndUnknownWords(){
        String phrase="джарвис таймер на пять минут";
        var rule=CommandRegistry.make("a",phrase,CommandRegistry.Action.READY,false,"");
        var c=new TimerCatalog(List.of(rule),w->!w.equals("поставь"));
        assertEquals(1,c.conflicts);assertEquals(120,c.skipped);assertEquals(119,c.phrases().size());
        assertNull(c.match(phrase,phrase));assertNull(c.value("@timer:fake"));
    }
}
