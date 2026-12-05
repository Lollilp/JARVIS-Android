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
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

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
