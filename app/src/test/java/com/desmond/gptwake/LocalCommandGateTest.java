package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.util.zip.*;

public class LocalCommandGateTest {
    @Test public void allowOnlyExactFullAgreement() {
        for(String p:new String[]{RussianWakeGate.TARGET,RussianWakeGate.READY,RussianWakeGate.DIAGNOSTIC,RussianWakeGate.DISMISS}) {
            assertEquals(p,RussianWakeGate.command(p,p));
            assertNull(RussianWakeGate.command(p,p+" еще"));
            assertNull(RussianWakeGate.command(p+" еще",p));
        }
        for(String p:new String[]{"джарвис","диагностика","отбой","привет друг","джарвис выключи телефон","[unk]"}) {
            assertNull(RussianWakeGate.command(p,p));
        }
        assertNull(RussianWakeGate.command(RussianWakeGate.READY,RussianWakeGate.DISMISS));
    }
    @Test public void invalidArchiveRejected() throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("../greeting.wav"));
            zip.write(1);
        }
        try {
            LocalVoicePack.readApproved(new ByteArrayInputStream(bytes.toByteArray()));
            fail("unexpected archive accepted");
        } catch(IOException expected) { }
    }
}
