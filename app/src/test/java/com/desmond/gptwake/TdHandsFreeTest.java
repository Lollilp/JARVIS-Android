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
    @Test public void revisionBindsRecipient(){
        TdMessages.Snapshot a=new TdMessages.Snapshot(1,2,3,"","",TdMessages.Phase.READY);
        assertTrue(TdHandsFree.same(a,a));assertFalse(TdHandsFree.same(a,new TdMessages.Snapshot(2,2,3,"","",TdMessages.Phase.READY)));
        assertFalse(TdHandsFree.same(a,new TdMessages.Snapshot(1,2,4,"","",TdMessages.Phase.READY)));
    }
}
