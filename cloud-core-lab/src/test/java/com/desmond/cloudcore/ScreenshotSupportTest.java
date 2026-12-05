package com.desmond.cloudcore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.AlertDialog;
import android.os.Looper;
import android.text.method.PasswordTransformationMethod;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Button;
import android.view.ViewGroup;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class ScreenshotSupportTest {
    @Test public void onlyTokenEditorBlocksScreenshotsAndMainScreenShowsFixedMask() {
        try (var controller = Robolectric.buildActivity(CloudLabActivity.class).setup()) {
            var activity = controller.get();
            assertFalse(isSecure(activity.getWindow()));

            selectCloud(activity);
            assertFalse(isSecure(activity.getWindow()));
            assertEquals("Токен шлюза не задан", status(activity));
            assertTrue(activity.findViewById(R.id.gateway_token_edit).performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            EditText input = dialog.findViewById(R.id.gateway_token_input);
            assertTrue(isSecure(dialog.getWindow()));
            assertTrue(input.getTransformationMethod() instanceof PasswordTransformationMethod);
            input.setText("ab".repeat(32));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();

            assertFalse(dialog.isShowing());
            assertEquals(0, input.length());
            assertFalse(isSecure(activity.getWindow()));
            assertEquals("Токен шлюза: ••••••••", status(activity));

            EditText origin = activity.findViewById(R.id.gateway_origin);
            origin.setText("https://another.example");
            assertEquals("Токен шлюза не задан", status(activity));
        }
    }

    @Test public void pausingDismissesTheSecureEditorAndClearsUnsubmittedInput() {
        try (var controller = Robolectric.buildActivity(CloudLabActivity.class).setup()) {
            var activity = controller.get();
            selectCloud(activity);
            assertTrue(activity.findViewById(R.id.gateway_token_edit).performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            EditText input = dialog.findViewById(R.id.gateway_token_input);
            input.setText("ef".repeat(32));
            controller.pause();
            shadowOf(Looper.getMainLooper()).idle();

            assertFalse(dialog.isShowing());
            assertEquals(0, input.length());
            controller.resume();
            assertFalse(isSecure(activity.getWindow()));
            assertEquals("Токен шлюза не задан", status(activity));
        }
    }

    @Test public void lastTrialTextIsProtectedAndDiscardedWhenTheActivityPauses() {
        try (var controller = Robolectric.buildActivity(CloudLabActivity.class).setup()) {
            var activity = controller.get();
            Button open = activity.findViewById(R.id.last_transcript);
            assertFalse(open.isEnabled());
            var scenario = LabScore.Scenario.INBOX;
            ReflectionHelpers.setField(activity, "lastScenario", scenario);
            IntentEngine engine = ReflectionHelpers.getField(activity, "intentEngine");
            assertEquals(3, engine.libraryVersion);
            TrialRunner.Result[] rows = ReflectionHelpers.getField(activity, "lastResults");
            rows[0] = TrialRunner.Result.recognized(null, LabScore.evaluate(scenario, "Джарвис, сообщения!"), 10, null, engine, 85);
            rows[1] = TrialRunner.Result.recognized(TrialRunner.Variant.NONE,
                    LabScore.evaluate(scenario, "Джарвис, без сообщений"), 10,
                    new TrialRunner.CloudReplyTimes(true, 0, 0, 0, false, 0), engine, 85);
            ReflectionHelpers.callInstanceMethod(activity, "render");
            assertTrue(open.isEnabled());
            assertTrue(open.performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(isSecure(dialog.getWindow()));
            assertFalse(isSecure(activity.getWindow()));
            assertTrue(hasText(dialog.getWindow().getDecorView(), "Джарвис, сообщения!"));
            assertTrue(hasText(dialog.getWindow().getDecorView(), "джарвис сообщения"));
            assertTrue(hasText(dialog.getWindow().getDecorView(), "Строгий · Принято для диагностики · SMART_INBOX"));
            assertTrue(hasText(dialog.getWindow().getDecorView(), "Строгий · Отклонено"));
            assertTrue(hasText(dialog.getWindow().getDecorView(), "Обнаружено отрицание."));
            controller.pause();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing());
            assertFalse(hasText(dialog.getWindow().getDecorView(), "Джарвис, сообщения!"));
            controller.resume();
            assertFalse(open.isEnabled());
        }
    }

    @Test public void optionalDialogueLosesItsChoicesWhenTheActivityPauses() throws Exception {
        try (var controller = Robolectric.buildActivity(CloudLabActivity.class).setup()) {
            var activity = controller.get();
            android.widget.CheckBox toggle = ReflectionHelpers.getField(activity, "useContext");
            assertFalse(toggle.isChecked());
            var scenario = LabScore.Scenario.CONTEXT_TIME_DATE;
            var engine = ContextualDialogueTest.activeV7();
            ReflectionHelpers.setField(activity, "intentEngine", engine);
            var result = TrialRunner.Result.recognized(null,
                    LabScore.evaluate(scenario, scenario.reference), 10, null, engine, 85);
            ContextualDialogue dialogue = ReflectionHelpers.getField(activity, "dialogue");
            ReflectionHelpers.callInstanceMethod(activity, "update",
                    ReflectionHelpers.ClassParameter.from(LabScore.Scenario.class, scenario),
                    ReflectionHelpers.ClassParameter.from(TrialRunner.Result.class, result));
            assertTrue(dialogue.offered(android.os.SystemClock.elapsedRealtime()).isEmpty());

            toggle.setChecked(true);
            ReflectionHelpers.callInstanceMethod(activity, "update",
                    ReflectionHelpers.ClassParameter.from(LabScore.Scenario.class, scenario),
                    ReflectionHelpers.ClassParameter.from(TrialRunner.Result.class, result));
            assertEquals(2, dialogue.offered(android.os.SystemClock.elapsedRealtime()).size());
            ReflectionHelpers.callInstanceMethod(activity, "clearLastTrial");
            assertEquals(2, dialogue.offered(android.os.SystemClock.elapsedRealtime()).size());
            controller.pause();
            assertTrue(dialogue.offered(android.os.SystemClock.elapsedRealtime()).isEmpty());
            assertEquals(null, ReflectionHelpers.getField(activity, "lastContextual"));
        }
    }

    private static boolean hasText(android.view.View root, String expected) {
        if (root instanceof TextView label) return expected.contentEquals(label.getText());
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), expected)) return true;
            }
        }
        return false;
    }

    private static void selectCloud(CloudLabActivity activity) {
        Spinner mode = activity.findViewById(R.id.lab_mode);
        mode.setSelection(1);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static String status(CloudLabActivity activity) {
        TextView label = activity.findViewById(R.id.gateway_token_status);
        return label.getText().toString();
    }

    private static boolean isSecure(Window window) {
        return (window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
    }
}
