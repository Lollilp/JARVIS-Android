package com.desmond.gptwake;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.os.PowerManager;
import android.os.UserManager;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.function.BooleanSupplier;

/** An explicit local preference. The file stores only a version and a closed enum value. */
public final class CoreAddressMemory {
    static final String FILE_NAME = "core_address_preference";
    private static final byte VERSION = 1;

    public enum Form {
        SIR(1), NEUTRAL(2);
        private final byte code;
        Form(int code) { this.code = (byte) code; }
    }
    public enum State { DEFAULT, SAVED, INVALID, UNAVAILABLE }
    public enum Change { DONE, DENIED, FAILED }
    public record Snapshot(State state, Form form) {}

    private CoreAddressMemory() {}

    public static boolean enabled() {
        return BuildConfig.CORE_MEMORY && !BuildConfig.TELEGRAM_ENABLED;
    }

    public static Snapshot view(Activity activity) {
        if (!foregroundUnlocked(activity)) return new Snapshot(State.UNAVAILABLE, null);
        return read(activity);
    }

    public static Change save(Activity activity, Form form) {
        if (!mayEdit(activity)) return Change.DENIED;
        var target = location(activity);
        return target == null ? Change.FAILED : saveAt(target, form, () -> mayEdit(activity));
    }

    public static Change clear(Activity activity) {
        if (!mayEdit(activity)) return Change.DENIED;
        var target = location(activity);
        if (target == null) return Change.FAILED;
        if (!mayEdit(activity)) return Change.DENIED;
        try {
            Files.deleteIfExists(pendingFile(target));
            if (!mayEdit(activity)) return Change.DENIED;
            Files.deleteIfExists(target);
            return Change.DONE;
        } catch (IOException | SecurityException failure) {
            return Change.FAILED;
        }
    }

    static String batterySpeech(Context context, int level) {
        if (!enabled()) return CoreBatteryStatus.speech(level);
        return CoreBatteryStatus.speech(level, read(context).form() != Form.NEUTRAL);
    }

    static Form contextAddressForm(Context context) {
        if (!enabled()) return Form.SIR;
        Snapshot preference = read(context);
        return preference.state() == State.SAVED && preference.form() == Form.NEUTRAL
                ? Form.NEUTRAL : Form.SIR;
    }

    private static Snapshot read(Context context) {
        var target = location(context);
        return target == null ? new Snapshot(State.UNAVAILABLE, null) : readAt(target);
    }

    private static Path location(Context context) {
        if (!enabled() || context == null) return null;
        try {
            if (context.isDeviceProtectedStorage() || DeviceActions.locked(context)) return null;
            var user = context.getSystemService(UserManager.class);
            if (user == null || !user.isUserUnlocked()) return null;
            var directory = context.getNoBackupFilesDir();
            return directory != null && directory.isDirectory() ? directory.toPath().resolve(FILE_NAME) : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean foregroundUnlocked(Activity activity) {
        if (!enabled() || !(activity instanceof LifecycleOwner owner)) return false;
        try {
            if (activity.isFinishing() || activity.isDestroyed()
                    || !owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                    || DeviceActions.locked(activity)) return false;
            var power = activity.getSystemService(PowerManager.class);
            return power != null && power.isInteractive();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean mayEdit(Activity activity) {
        return Looper.myLooper() == Looper.getMainLooper()
                && foregroundUnlocked(activity) && activity.hasWindowFocus();
    }

    static Snapshot readAt(Path target) {
        try (var input = Files.newInputStream(target)) {
            // The schema is exactly two bytes. A third byte must be EOF.
            // InputStream.readNBytes(int) is not available on our minSdk 32.
            int version = input.read();
            int code = input.read();
            int trailing = input.read();
            if (version == VERSION && trailing == -1) {
                for (var form : Form.values()) {
                    if (code == form.code) return new Snapshot(State.SAVED, form);
                }
            }
            return new Snapshot(State.INVALID, null);
        } catch (NoSuchFileException absent) {
            return new Snapshot(State.DEFAULT, null);
        } catch (IOException | SecurityException failure) {
            return new Snapshot(State.UNAVAILABLE, null);
        }
    }

    static Change saveAt(Path target, Form form, BooleanSupplier mayCommit) {
        if (form == null) return Change.FAILED;
        if (!mayCommit.getAsBoolean()) return Change.DENIED;
        Path pending = pendingFile(target);
        try {
            try (var file = FileChannel.open(pending, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                var data = ByteBuffer.wrap(new byte[]{VERSION, form.code});
                while (data.hasRemaining()) file.write(data);
                file.force(true);
            }
            if (!mayCommit.getAsBoolean()) return Change.DENIED;
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return Change.DONE;
        } catch (IOException | SecurityException failure) {
            return Change.FAILED;
        } finally {
            try { Files.deleteIfExists(pending); }
            catch (IOException | SecurityException ignored) { /* The pending file is never read. */ }
        }
    }

    private static Path pendingFile(Path target) {
        return target.resolveSibling(target.getFileName() + ".pending");
    }
}
