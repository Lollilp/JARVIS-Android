package com.desmond.gptwake;
import android.media.MediaRecorder;
import org.junit.Test;
import static org.junit.Assert.*;
public class AcousticProfileTest {
    @Test public void sourcesDoNotUseCommunicationMode(){
        assertEquals(MediaRecorder.AudioSource.MIC,AcousticProfile.STANDARD.source());
        assertEquals(MediaRecorder.AudioSource.MIC,AcousticProfile.EFFECTS.source());
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION,AcousticProfile.SPEECH.source());
    }
}
