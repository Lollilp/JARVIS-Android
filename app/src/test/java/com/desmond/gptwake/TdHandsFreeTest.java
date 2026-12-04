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
    @Test public void revisionBindsRecipient(){
        TdMessages.Snapshot a=new TdMessages.Snapshot(1,2,3,"","",TdMessages.Phase.READY);
        assertTrue(TdHandsFree.same(a,a));assertFalse(TdHandsFree.same(a,new TdMessages.Snapshot(2,2,3,"","",TdMessages.Phase.READY)));
        assertFalse(TdHandsFree.same(a,new TdMessages.Snapshot(1,2,4,"","",TdMessages.Phase.READY)));
    }
}
