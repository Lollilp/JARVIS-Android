package com.desmond.gptwake;

import android.content.Context;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class PreparedVoiceProfileTest {
    @Test public void profileAvailabilityAndRollback() {
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("wake_feedback", Context.MODE_PRIVATE).edit().clear().commit();
        assertEquals(BuildConfig.DENIS_RESEARCH_ENABLED, WakeFeedback.preparedVoiceAvailable(context));
        assertEquals(BuildConfig.DENIS_RESEARCH_ENABLED, WakeFeedback.preparedVoiceSelected(context));
        WakeFeedback.setPreparedVoiceSelected(context, false);
        assertFalse(WakeFeedback.preparedVoiceSelected(context));
        WakeFeedback.setPreparedVoiceSelected(context, true);
        assertEquals(BuildConfig.DENIS_RESEARCH_ENABLED, WakeFeedback.preparedVoiceSelected(context));
    }
}
