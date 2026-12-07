package com.desmond.gptwake;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

/** The paused profile must refuse integration entry points even with old preferences. */
@RunWith(RobolectricTestRunner.class)
public class CoreTelegramPauseTest {
    @Test public void coreProfileRefusesTelegramBeforeAccessingContext() {
        assumeFalse(BuildConfig.TELEGRAM_ENABLED);
        assertFalse(TelegramTargets.enabled(null));
        assertFalse(TelegramTargets.setEnabled(null, true));
        assertFalse(TdAuthorization.INSTANCE.start(null, 0, "", true));
        assertFalse(TdHandsFree.arm(null, null));
        assertFalse(TdHandsFree.armInbox(null));
        assertFalse(TdHandsFree.keep(null));
        assertFalse(TdHandsFree.allowed(null));
    }
}
