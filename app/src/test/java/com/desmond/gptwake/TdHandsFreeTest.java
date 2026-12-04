package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
public class TdHandsFreeTest {
    @Test public void exactAgreement(){
        assertEquals(TdHandsFree.CONFIRM,TdHandsFree.match(TdHandsFree.CONFIRM,TdHandsFree.CONFIRM));
        assertNull(TdHandsFree.match("подтверждаю",TdHandsFree.CONFIRM));
        assertNull(TdHandsFree.match(TdHandsFree.CONFIRM,TdHandsFree.CANCEL));
        assertNull(TdHandsFree.match(TdHandsFree.CONFIRM,null));
    }
    @Test public void aliasesRequireIdenticalFinalResults(){
        assertEquals(TdHandsFree.CHECK,TdHandsFree.match("джарвис сообщения","джарвис сообщения"));
        assertEquals(TdHandsFree.REPLY,TdHandsFree.match("джарвис ответ","джарвис ответ"));
        assertNull(TdHandsFree.match("джарвис ответ","джарвис ответь"));
        assertNull(TdHandsFree.match("джарвис ответь пожалуйста","джарвис ответь"));
        assertNull(TdHandsFree.match("джарвис подтверждаю","джарвис подтверждаю"));
    }
    @Test public void vocabularyExcludesUnknownWords(){
        var words=TdHandsFree.supported(w->!w.equals("телеграм"));
        assertFalse(words.contains(TdHandsFree.REPLY));assertTrue(words.contains("джарвис ответь"));
        assertTrue(words.contains(TdHandsFree.CHECK));
    }
    @Test public void inboxReadFallbackIsReadOnly(){
        assertEquals(TdHandsFree.CHECK,TdHandsFree.inboxReadMatch("джарвис сообщение","джарвис сообщения"));
        assertEquals(TdHandsFree.CHECK,TdHandsFree.inboxReadMatch("джарвис со общения","джарвис сообщения"));
        assertEquals(TdHandsFree.CHECK,TdHandsFree.inboxReadMatch("джарвис сообшения","джарвис сообщения"));
        assertEquals(TdHandsFree.CHECK,TdHandsFree.match("джарвис почта","джарвис почта"));
        assertNull(TdHandsFree.inboxReadMatch("сообщения","джарвис сообщения"));
        assertNull(TdHandsFree.inboxReadMatch("джарвис не сообщения","джарвис сообщения"));
        assertNull(TdHandsFree.inboxReadMatch("джарвис сколько времени","джарвис сообщения"));
        assertNull(TdHandsFree.inboxReadMatch("джарвис ответь","джарвис сообщения"));
        assertNull(TdHandsFree.inboxReadMatch("джарвис сообщения",TdHandsFree.CONFIRM));
        assertNull(TdHandsFree.inboxReadMatch("джарвис сообщения",TdHandsFree.REPLY));
        assertNull(TdHandsFree.inboxReadMatch("джарвис сообщения",null));
        assertNull(TdHandsFree.match("джарвис подтверждаю",TdHandsFree.CONFIRM));
    }
    @Test public void inactiveGuardReturnsTheSameDecisionWithCollectionEnabled(){
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        assertFalse(TdHandsFree.armed());
        assertFalse(TdHandsFree.allowed(null));
        assertFalse(TdHandsFree.allowed(null, diagnostics.session()));
        assertEquals(1, diagnostics.snapshot().count(VoiceDiagnostics.Event.INBOX_DISABLED));
    }

    @Test public void revisionBindsRecipient(){
        TdMessages.Snapshot a=new TdMessages.Snapshot(1,2,3,"","",TdMessages.Phase.READY);
        assertTrue(TdHandsFree.same(a,a));assertFalse(TdHandsFree.same(a,new TdMessages.Snapshot(2,2,3,"","",TdMessages.Phase.READY)));
        assertFalse(TdHandsFree.same(a,new TdMessages.Snapshot(1,2,4,"","",TdMessages.Phase.READY)));
    }
}
