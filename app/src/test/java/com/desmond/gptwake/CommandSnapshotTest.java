package com.desmond.gptwake;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
public class CommandSnapshotTest {
    private CommandRegistry.Rule rule(String id,String p,boolean enabled,CommandRegistry.Action action,String reply){
        return CommandRegistry.make(id,p,action,enabled,reply);
    }
    @Test public void exactAgreementAndVocabulary(){
        CommandSnapshot s=new CommandSnapshot(List.of(
            rule("one","джарвис дай свет",true,CommandRegistry.Action.TORCH_ON,"Готово"),
            rule("two","джарвис погаси свет",false,CommandRegistry.Action.TORCH_OFF,""),
            rule("three","джарвис неизвестность",true,CommandRegistry.Action.READY,"")),w->!w.equals("неизвестность"));
        assertEquals(1,s.skipped());assertEquals(1,s.phrases().size());
        assertNull(s.match("джарвис дай свет","джарвис свет"));
        assertNull(s.match("джарвис дай свет",null));
        assertNull(s.match("джарвис погаси свет","джарвис погаси свет"));
        assertNull(s.match("джарвис неизвестность","джарвис неизвестность"));
        String token=s.match("джарвис дай свет","джарвис дай свет");
        assertTrue(CommandSnapshot.isCustom(token));assertFalse(token.contains("свет"));
        var r=s.rule(token);assertEquals(RussianWakeGate.TORCH_ON,r.action.canonical);
        assertFalse(RussianWakeGate.standbyAllows(r.action.canonical));
        assertEquals("Готово",CommandSnapshot.answer(r,true,"Стандарт"));
        assertEquals("Ошибка",CommandSnapshot.answer(r,false,"Ошибка"));
        assertNull(s.rule("@custom:99"));
    }
    @Test public void builtinsNotAliases(){
        CommandSnapshot s=CommandSnapshot.empty();
        assertNull(s.match(RussianWakeGate.TARGET,RussianWakeGate.TARGET));
        assertEquals(RussianWakeGate.TARGET,RussianWakeGate.command(RussianWakeGate.TARGET,RussianWakeGate.TARGET));
    }
}
