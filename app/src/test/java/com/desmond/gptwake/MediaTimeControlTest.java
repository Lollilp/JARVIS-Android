package com.desmond.gptwake;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import android.provider.AlarmClock;
import android.view.KeyEvent;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class MediaTimeControlTest {
    @Test public void mediaActions(){
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY,MediaTimeControl.mediaKey(CommandRegistry.Action.MEDIA_PLAY));
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE,MediaTimeControl.mediaKey(CommandRegistry.Action.MEDIA_PAUSE));
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT,MediaTimeControl.mediaKey(CommandRegistry.Action.MEDIA_NEXT));
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS,MediaTimeControl.mediaKey(CommandRegistry.Action.MEDIA_PREVIOUS));
        assertThrows(IllegalArgumentException.class,()->MediaTimeControl.mediaKey(CommandRegistry.Action.TIME));
    }
    @Test public void timerExtras(){
        var i=MediaTimeControl.timerIntent(300);
        assertEquals(AlarmClock.ACTION_SET_TIMER,i.getAction());
        assertEquals(300,i.getIntExtra(AlarmClock.EXTRA_LENGTH,0));
        assertFalse(i.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI,true));
        assertThrows(IllegalArgumentException.class,()->MediaTimeControl.timerIntent(-1));
    }
}
