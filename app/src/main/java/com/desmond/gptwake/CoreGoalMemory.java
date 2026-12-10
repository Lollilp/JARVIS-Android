package com.desmond.gptwake;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.PowerManager;
import android.os.UserManager;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.Objects;

/** The private, explicitly saved minimum for the single PREPARE_PHONE goal. */
public final class CoreGoalMemory {
    static final String FILE_NAME = "core_goal_memory_v1";
    static final long MAX_AGE_MS = Duration.ofDays(90).toMillis();
    private static final int VERSION = 1;
    private static final int NO_MINIMUM = -1;
    private static final Object FILE_LOCK = new Object();
    private static final AtomicLong LATEST_WALL_TIME = new AtomicLong();

    public enum Status { EMPTY, CURRENT, STALE, UNAVAILABLE }
    public enum Change { SAVED, UNCHANGED, DELETED, CONFLICT, DENIED, UNAVAILABLE }

    public record Snapshot(long revision, int minimum, long confirmedAt) {}

    private final Path file;
    private final Clock clock;
    private final AtomicLong latestWallTime;
    private final BooleanSupplier mayAccess;
    private final boolean experienceEnabled;
    private final GoalExperienceStore experience;

    CoreGoalMemory(Path file, Clock clock, AtomicLong latestWallTime, BooleanSupplier mayAccess) {
        this(file, clock, latestWallTime, mayAccess, experienceEnabled(), new LocalExecutionJournal.FileCommit());
    }

    CoreGoalMemory(Path file, Clock clock, AtomicLong latestWallTime, BooleanSupplier mayAccess,
                   boolean experienceEnabled, LocalExecutionJournal.FileCommit commit) {
        this.file = file;
        this.clock = clock;
        this.latestWallTime = latestWallTime;
        this.mayAccess = mayAccess;
        this.experienceEnabled = experienceEnabled;
        this.experience = experienceEnabled ? new GoalExperienceStore(file.resolveSibling(GoalExperienceStore.FILE_NAME), commit) : null;
    }

    public static boolean enabled() {
        return BuildConfig.CORE_MEMORY_INTEGRATION && CoreAddressMemory.enabled()
                && CorePhonePlanning.goalSessionEnabled();
    }

    public static boolean experienceEnabled() {
        return BuildConfig.CORE_OUTCOME_EXPERIENCE && enabled() && LocalExecutionEngine.recoveryEnabled();
    }

    public GoalExperience.History readExperiences() {
        synchronized (FILE_LOCK) {
            if (!experienceEnabled || !mayAccess.getAsBoolean()) return null;
            try {
                var history = experience.visible(checkedWallTime());
                return mayAccess.getAsBoolean() ? history : null;
            } catch (IOException | RuntimeException unavailable) {
                return null;
            }
        }
    }

    public GoalExperience.Result saveExperience(long expected, OutcomeEvaluation.Evaluation evidence,
                                                GoalExperience.Rating rating, BooleanSupplier confirmed) {
        Objects.requireNonNull(rating);
        return changeExperience(confirmed, permitted -> {
            long now = checkedWallTime();
            if (evidence == null || !evidence.saveable() || !experienceEvidenceFresh(evidence, now)) {
                return GoalExperience.Result.CONFLICT;
            }
            return experience.save(expected, evidence, rating, now, () -> {
                long beforePublish = checkedWallTime();
                return permitted.getAsBoolean() && beforePublish >= now && experienceEvidenceFresh(evidence, beforePublish);
            });
        });
    }

    private static boolean experienceEvidenceFresh(OutcomeEvaluation.Evaluation evidence, long now) {
        var criteria = evidence.criteria();
        return now >= evidence.evaluatedAtMs() && now - criteria.capturedAtMs() < CoreGoalSession.MAX_AGE_MS
                && !CoreGoalSession.crossedPlanningBoundary(criteria.capturedAtMs(), criteria.departure(), now);
    }

    public GoalExperience.Result editExperience(GoalExperience expected, GoalExperience.Rating rating,
                                                BooleanSupplier confirmed) {
        Objects.requireNonNull(expected);
        Objects.requireNonNull(rating);
        return changeExperience(confirmed, permitted ->
                experience.edit(expected, rating, checkedWallTime(), permitted));
    }

    public GoalExperience.Result deleteExperience(GoalExperience expected, BooleanSupplier confirmed) {
        Objects.requireNonNull(expected);
        return changeExperience(confirmed, permitted -> experience.delete(expected, permitted));
    }

    public GoalExperience.Result clearExperiences(long expected, BooleanSupplier confirmed) {
        return changeExperience(confirmed, permitted -> experience.clear(expected, permitted));
    }

    @FunctionalInterface
    private interface ExperienceChange {
        GoalExperience.Result run(BooleanSupplier permitted) throws IOException;
    }

    private GoalExperience.Result changeExperience(BooleanSupplier confirmed, ExperienceChange change) {
        synchronized (FILE_LOCK) {
            BooleanSupplier permitted = () -> experienceEnabled && confirmed.getAsBoolean() && mayAccess.getAsBoolean();
            try {
                if (!permitted.getAsBoolean()) return GoalExperience.Result.DENIED;
                var result = change.run(permitted);
                if (!permitted.getAsBoolean() && (result == GoalExperience.Result.SAVED
                        || result == GoalExperience.Result.DELETED)) return GoalExperience.Result.UNCERTAIN;
                return result;
            } catch (GoalExperienceStore.Uncertain failure) {
                return GoalExperience.Result.UNCERTAIN;
            } catch (IOException | RuntimeException failure) {
                return GoalExperience.Result.UNAVAILABLE;
            }
        }
    }

    /** Open only from the foreground Goal Session. The caller revokes its scope on exit. */
    public static CoreGoalMemory open(Activity activity, BooleanSupplier inScope) {
        if (!enabled() || !inScope.getAsBoolean() || !CorePhonePlanning.goalSessionAvailable(activity)) return null;
        Context context = activity.getApplicationContext();
        try {
            if (!unlocked(context)) return null;
            Path file = context.getNoBackupFilesDir().toPath().resolve(FILE_NAME);
            return new CoreGoalMemory(file, Clock.systemUTC(), LATEST_WALL_TIME,
                    () -> inScope.getAsBoolean() && unlocked(context));
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean unlocked(Context context) {
        try {
            if (context.isDeviceProtectedStorage()) return false;
            var user = context.getSystemService(UserManager.class);
            var power = context.getSystemService(PowerManager.class);
            var keyguard = context.getSystemService(KeyguardManager.class);
            return user != null && user.isUserUnlocked() && power != null && power.isInteractive()
                    && keyguard != null && !keyguard.isDeviceLocked() && !keyguard.isKeyguardLocked();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public static Integer parseMinimum(String text) {
        if (text == null || !text.matches("[0-9]{1,3}")) return null;
        int value = Integer.parseInt(text);
        return CoreBatteryStatus.capacity(value).isPresent() ? value : null;
    }

    public Status status(Snapshot snapshot) {
        if (snapshot == null) return Status.UNAVAILABLE;
        if (snapshot.minimum() == NO_MINIMUM) return Status.EMPTY;
        long now = checkedWallTime();
        return now < snapshot.confirmedAt() || now - snapshot.confirmedAt() >= MAX_AGE_MS
                ? Status.STALE : Status.CURRENT;
    }

    private long checkedWallTime() {
        long now = clock.millis();
        long previous = latestWallTime.getAndAccumulate(now, Math::max);
        return now > 0 && now >= previous ? now : 0;
    }

    public Snapshot read() {
        synchronized (FILE_LOCK) {
            if (!mayAccess.getAsBoolean()) return null;
            try {
                Snapshot snapshot = readFile();
                return mayAccess.getAsBoolean() ? snapshot : null;
            } catch (IOException | SecurityException unavailable) {
                return null;
            }
        }
    }

    /** Re-read before use so a deleted, replaced or expired suggestion cannot fill the draft. */
    public boolean canUse(Snapshot offered, String draftMinimum, BooleanSupplier stillCurrent) {
        synchronized (FILE_LOCK) {
            if (!draftMinimum.isEmpty() || !stillCurrent.getAsBoolean()
                    || status(offered) != Status.CURRENT) return false;
            Snapshot current = read();
            return offered.equals(current) && stillCurrent.getAsBoolean()
                    && status(current) == Status.CURRENT;
        }
    }

    /** The caller invokes this after a separate confirmation. A null value represents deletion. */
    public Change change(Snapshot expected, Integer minimum, BooleanSupplier confirmed) {
        synchronized (FILE_LOCK) {
            if (!confirmed.getAsBoolean() || !mayAccess.getAsBoolean()) return Change.DENIED;
            if (expected == null || (minimum != null && CoreBatteryStatus.capacity(minimum).isEmpty())) {
                return Change.UNAVAILABLE;
            }
            Path pending = null;
            try {
                Snapshot existing = readFile();
                if (!existing.equals(expected)) return Change.CONFLICT;
                int value = minimum == null ? NO_MINIMUM : minimum;
                long now = value == NO_MINIMUM ? 0 : checkedWallTime();
                if (value != NO_MINIMUM && (now == 0 || now < existing.confirmedAt())) {
                    return Change.UNAVAILABLE;
                }
                if (existing.minimum() == value && (value == NO_MINIMUM
                        || now - existing.confirmedAt() < MAX_AGE_MS)) return Change.UNCHANGED;
                if (existing.revision() == Long.MAX_VALUE) return Change.UNAVAILABLE;
                if (!mayAccess.getAsBoolean()) return Change.DENIED;
                pending = file.resolveSibling(FILE_NAME + ".pending");
                try (FileChannel data = FileChannel.open(pending, StandardOpenOption.WRITE,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                     var output = new DataOutputStream(Channels.newOutputStream(data))) {
                    output.writeByte(VERSION);
                    output.writeLong(existing.revision() + 1);
                    output.writeInt(value);
                    output.writeLong(now);
                    output.flush();
                    data.force(true);
                }
                try (FileChannel directory = FileChannel.open(file.getParent(), StandardOpenOption.READ)) {
                    if (!confirmed.getAsBoolean() || !mayAccess.getAsBoolean()) return Change.DENIED;
                    Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    directory.force(true);
                }
                return value == NO_MINIMUM ? Change.DELETED : Change.SAVED;
            } catch (IOException | SecurityException unavailable) {
                return Change.UNAVAILABLE;
            } finally {
                if (pending != null) {
                    try { Files.deleteIfExists(pending); }
                    catch (IOException | SecurityException ignored) { /* Never read pending files. */ }
                }
            }
        }
    }

    private Snapshot readFile() throws IOException {
        try (var input = new DataInputStream(Files.newInputStream(file))) {
            if (input.readUnsignedByte() != VERSION) throw new IOException("Unexpected memory version");
            long revision = input.readLong();
            int minimum = input.readInt();
            long confirmedAt = input.readLong();
            boolean valid = minimum == NO_MINIMUM ? confirmedAt == 0
                    : CoreBatteryStatus.capacity(minimum).isPresent() && confirmedAt > 0;
            if (revision <= 0 || !valid || input.read() != -1) throw new IOException("Invalid memory entry");
            return new Snapshot(revision, minimum, confirmedAt);
        } catch (NoSuchFileException absent) {
            return new Snapshot(0, NO_MINIMUM, 0);
        }
    }
}
