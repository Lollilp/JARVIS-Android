package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.PowerManager;
import android.os.UserManager;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static com.desmond.gptwake.CoreAddressMemory.Change.*;
import static com.desmond.gptwake.CoreAddressMemory.Form.*;
import static com.desmond.gptwake.CoreAddressMemory.State.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreAddressMemoryTest {
    private final KeyguardManager keyguard = mock(KeyguardManager.class);
    private final PowerManager power = mock(PowerManager.class);
    private final UserManager user = mock(UserManager.class);
    private Path target;
    private Path pending;

    private record Ui(ComponentActivity activity, LifecycleRegistry lifecycle) {}

    @Before public void setup() throws Exception {
        when(power.isInteractive()).thenReturn(true);
        when(user.isUserUnlocked()).thenReturn(true);
        target = RuntimeEnvironment.getApplication().getNoBackupFilesDir().toPath()
                .resolve(CoreAddressMemory.FILE_NAME);
        pending = target.resolveSibling(CoreAddressMemory.FILE_NAME + ".pending");
        Files.deleteIfExists(target);
    }

    @After public void cleanup() throws Exception {
        if (target != null) Files.deleteIfExists(target);
        if (pending != null) {
            if (Files.isDirectory(pending)) Files.deleteIfExists(pending.resolve("blocker"));
            Files.deleteIfExists(pending);
        }
    }

    private Ui newUi() {
        var activity = mock(ComponentActivity.class);
        var lifecycle = LifecycleRegistry.createUnsafe(activity);
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.getLifecycle()).thenReturn(lifecycle);
        when(activity.hasWindowFocus()).thenReturn(true);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(activity.getSystemService(PowerManager.class)).thenReturn(power);
        when(activity.getSystemService(UserManager.class)).thenReturn(user);
        when(activity.getNoBackupFilesDir()).thenReturn(target.getParent().toFile());
        return new Ui(activity, lifecycle);
    }

    @Test public void disabledDoesNotReadOrMutateEvenWithASavedPreference() throws Exception {
        assumeFalse(BuildConfig.CORE_MEMORY);
        Files.write(target, new byte[]{1, 2});
        var ui = newUi().activity();
        assertFalse(CoreAddressMemory.enabled());
        assertEquals(UNAVAILABLE, CoreAddressMemory.view(ui).state());
        assertEquals(CoreBatteryStatus.speech(21), CoreAddressMemory.batterySpeech(ui, 21));
        assertEquals(SIR, CoreAddressMemory.contextAddressForm(ui));
        assertEquals(DENIED, CoreAddressMemory.save(ui, SIR));
        assertEquals(DENIED, CoreAddressMemory.clear(ui));
        verify(ui, never()).getNoBackupFilesDir();
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target));
    }

    @Test public void saveEditAndClearAreExplicitAndSurviveANewReader() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        var first = newUi().activity();
        assertEquals(new CoreAddressMemory.Snapshot(DEFAULT, null), CoreAddressMemory.view(first));
        assertEquals(SIR, CoreAddressMemory.contextAddressForm(first));
        assertEquals("Заряд батареи — двадцать один процент, сэр.", CoreAddressMemory.batterySpeech(first, 21));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(pending));

        assertEquals(DONE, CoreAddressMemory.save(first, NEUTRAL));
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target));
        assertFalse(Files.exists(pending));
        var reopened = newUi().activity();
        assertNotSame(first, reopened);
        assertEquals(new CoreAddressMemory.Snapshot(SAVED, NEUTRAL), CoreAddressMemory.view(reopened));
        assertEquals(NEUTRAL, CoreAddressMemory.contextAddressForm(reopened));
        assertEquals("Заряд батареи — двадцать один процент.", CoreAddressMemory.batterySpeech(reopened, 21));
        assertEquals("Заряд батареи — двадцать два процента.", CoreAddressMemory.batterySpeech(reopened, 22));
        assertEquals("Заряд батареи — одиннадцать процентов.", CoreAddressMemory.batterySpeech(reopened, 11));
        assertEquals("Не удалось определить заряд батареи.", CoreAddressMemory.batterySpeech(reopened, -1));

        assertEquals(DONE, CoreAddressMemory.save(reopened, SIR));
        assertEquals(new CoreAddressMemory.Snapshot(SAVED, SIR), CoreAddressMemory.view(newUi().activity()));
        assertEquals(SIR, CoreAddressMemory.contextAddressForm(reopened));
        assertArrayEquals(new byte[]{1, 1}, Files.readAllBytes(target));
        assertEquals(DONE, CoreAddressMemory.clear(reopened));
        var clean = newUi().activity();
        assertEquals(new CoreAddressMemory.Snapshot(DEFAULT, null), CoreAddressMemory.view(clean));
        assertEquals(SIR, CoreAddressMemory.contextAddressForm(clean));
        assertEquals("Не удалось определить заряд батареи, сэр.", CoreAddressMemory.batterySpeech(clean, -1));
        assertFalse(Files.exists(target));
    }

    @Test public void invalidSchemaAndValuesRemainVisibleAndAreNeverAppliedOrRewritten() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        var ui = newUi().activity();
        for (byte[] bad : new byte[][]{{}, {1}, {2, 2}, {1, 3}, {1, 2, 0}, new byte[1024]}) {
            Files.write(target, bad);
            assertEquals(new CoreAddressMemory.Snapshot(INVALID, null), CoreAddressMemory.view(ui));
            assertEquals(SIR, CoreAddressMemory.contextAddressForm(ui));
            assertEquals(CoreBatteryStatus.speech(63), CoreAddressMemory.batterySpeech(ui, 63));
            assertArrayEquals(bad, Files.readAllBytes(target));
        }
        assertEquals(DONE, CoreAddressMemory.clear(ui));
        assertFalse(Files.exists(target));
    }

    @Test public void lockedStoppedUnfocusedAndNonInteractiveUiCannotChangeStorage() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        var ui = newUi();
        Files.write(target, new byte[]{1, 2});
        when(keyguard.isDeviceLocked()).thenReturn(true);
        assertEquals(SIR, CoreAddressMemory.contextAddressForm(ui.activity()));
        verify(ui.activity(), never()).getNoBackupFilesDir();
        assertDenied(ui.activity());
        when(keyguard.isDeviceLocked()).thenReturn(false);
        ui.lifecycle().setCurrentState(Lifecycle.State.STARTED);
        assertDenied(ui.activity());
        ui.lifecycle().setCurrentState(Lifecycle.State.RESUMED);
        when(ui.activity().hasWindowFocus()).thenReturn(false);
        assertDenied(ui.activity());
        when(ui.activity().hasWindowFocus()).thenReturn(true);
        when(power.isInteractive()).thenReturn(false);
        assertDenied(ui.activity());
    }

    @Test public void unavailableCredentialStorageDoesNotOpenThePreference() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        var ui = newUi().activity();
        Files.write(target, new byte[]{1, 2});
        when(user.isUserUnlocked()).thenReturn(false);
        assertEquals(UNAVAILABLE, CoreAddressMemory.view(ui).state());
        assertEquals(SIR, CoreAddressMemory.contextAddressForm(ui));
        assertEquals(CoreBatteryStatus.speech(21), CoreAddressMemory.batterySpeech(ui, 21));
        assertEquals(FAILED, CoreAddressMemory.save(ui, SIR));
        assertEquals(FAILED, CoreAddressMemory.clear(ui));
        when(user.isUserUnlocked()).thenReturn(true);
        when(ui.isDeviceProtectedStorage()).thenReturn(true);
        assertEquals(CoreBatteryStatus.speech(21), CoreAddressMemory.batterySpeech(ui, 21));
        verify(ui, never()).getNoBackupFilesDir();
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target));
    }

    @Test public void failedWritePreservesTheLastSavedValue() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        var ui = newUi().activity();
        assertEquals(DONE, CoreAddressMemory.save(ui, SIR));
        Files.createDirectory(pending);
        Files.write(pending.resolve("blocker"), new byte[]{0});
        assertEquals(FAILED, CoreAddressMemory.save(ui, NEUTRAL));
        assertEquals(FAILED, CoreAddressMemory.clear(ui));
        assertEquals(new CoreAddressMemory.Snapshot(SAVED, SIR), CoreAddressMemory.view(ui));
    }

    @Test public void pendingWriteDoesNotCountAsSavedAndResetRemovesIt() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        var ui = newUi().activity();
        Files.write(pending, new byte[]{1, 2});
        assertEquals(DEFAULT, CoreAddressMemory.view(ui).state());
        assertEquals(CoreBatteryStatus.speech(21), CoreAddressMemory.batterySpeech(ui, 21));
        assertEquals(DONE, CoreAddressMemory.clear(ui));
        assertFalse(Files.exists(pending));
    }

    @Test public void guardIsCheckedAgainBeforeAtomicReplacement() throws Exception {
        var checks = new AtomicInteger();
        Files.write(target, new byte[]{1, 1});
        assertEquals(DENIED, CoreAddressMemory.saveAt(target, NEUTRAL, () -> checks.incrementAndGet() == 1));
        assertEquals(2, checks.get());
        assertEquals(SIR, CoreAddressMemory.readAt(target).form());
        assertFalse(Files.exists(pending));
    }

    @Test public void contextQuestionUsesExistingNeuralSpeechWithCurrentPreference() throws Exception {
        assumeTrue(BuildConfig.CORE_CONTEXT_DIALOGUE);
        var activity = newUi().activity();
        var application = RuntimeEnvironment.getApplication();
        var audio = mock(AudioManager.class);
        var notifications = mock(NotificationManager.class);
        when(activity.getApplicationContext()).thenReturn(activity);
        when(activity.getSharedPreferences("wake_feedback", Context.MODE_PRIVATE))
                .thenReturn(application.getSharedPreferences("wake_feedback", Context.MODE_PRIVATE));
        when(activity.getCacheDir()).thenReturn(application.getCacheDir());
        when(activity.getSystemService(AudioManager.class)).thenReturn(audio);
        when(activity.getSystemService(NotificationManager.class)).thenReturn(notifications);
        when(audio.getRingerMode()).thenReturn(AudioManager.RINGER_MODE_NORMAL);
        when(audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)).thenReturn(1);
        when(notifications.getCurrentInterruptionFilter()).thenReturn(NotificationManager.INTERRUPTION_FILTER_ALL);
        Files.write(target, new byte[]{1, 2});
        var feedback = new WakeFeedback(activity);
        try (var neural = mockStatic(NeuralSpeech.class)) {
            neural.when(() -> NeuralSpeech.available(activity)).thenReturn(true);
            // A failed render must still fail the prompt, and allows inspection without playing any audio.
            assertFalse(feedback.speakContextQuestion(() -> false, null));
            String savedPrompt = BuildConfig.CORE_MEMORY ? "Время или дату?" : "Время или дату, сэр?";
            neural.verify(() -> NeuralSpeech.render(eq(activity), eq(savedPrompt), any(), any(), isNull()));
            neural.clearInvocations();
            Files.delete(target);
            assertFalse(feedback.speakContextQuestion(() -> false, null));
            neural.verify(() -> NeuralSpeech.render(eq(activity), eq("Время или дату, сэр?"), any(), any(), isNull()));
        }
        if (!BuildConfig.CORE_MEMORY) verify(activity, never()).getNoBackupFilesDir();
    }

    private void assertDenied(ComponentActivity activity) throws Exception {
        assertEquals(DENIED, CoreAddressMemory.save(activity, SIR));
        assertEquals(DENIED, CoreAddressMemory.clear(activity));
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target));
    }
}
