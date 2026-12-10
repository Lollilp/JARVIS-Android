package com.desmond.gptwake;

import com.desmond.gptwake.GoalExperience.History;
import com.desmond.gptwake.GoalExperience.Rating;
import com.desmond.gptwake.GoalExperience.Result;
import com.desmond.gptwake.LocalExecutionEngine.Source;
import com.desmond.gptwake.LocalExecutionEngine.Status;
import com.desmond.gptwake.OutcomeEvaluation.Criteria;
import com.desmond.gptwake.OutcomeEvaluation.Evaluation;
import com.desmond.gptwake.OutcomeEvaluation.Measurement;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/** Bounded codec and atomic writes for the experience portion of CoreGoalMemory. */
final class GoalExperienceStore {
    static final String FILE_NAME = "core_goal_experience_v1";
    private static final int VERSION = 1;
    private static final int MAX_ENTRIES = 10;
    private static final int MAX_BYTES = 16 * 1024;
    private static final int HASH_BYTES = 32;
    private final Path target;
    private final LocalExecutionJournal.FileCommit commit;

    GoalExperienceStore(Path target, LocalExecutionJournal.FileCommit commit) {
        this.target = target;
        this.commit = commit;
    }

    History visible(long now) throws IOException {
        var history = read();
        return new History(history.revision(), history.entries().stream().filter(entry -> entry.current(now)).collect(Collectors.toList()));
    }

    Result save(long expected, Evaluation evaluation, Rating rating, long now, BooleanSupplier permitted)
            throws IOException {
        var old = read();
        for (var entry : old.entries()) {
            if (entry.evaluation().criteria().sessionId().equals(evaluation.criteria().sessionId())) {
                var saved = entry.evaluation();
                boolean same = saved.criteria().equals(evaluation.criteria()) && saved.status() == evaluation.status()
                        && Objects.equals(saved.time(), evaluation.time())
                        && Objects.equals(saved.battery(), evaluation.battery());
                return same && entry.rating() == rating ? Result.UNCHANGED : Result.CONFLICT;
            }
        }
        // Creation uses only a still-valid freshly evaluated terminal receipt.
        if (old.revision() != expected) return Result.CONFLICT;
        if (!old.entries().isEmpty() && now < old.entries().get(old.entries().size() - 1).savedAtMs()) {
            return Result.CONFLICT;
        }
        long revision = nextRevision(old);
        var entries = new ArrayList<>(old.entries().stream().filter(entry -> entry.current(now)).collect(Collectors.toList()));
        entries.add(new GoalExperience(revision, now, evaluation, rating, rating == Rating.NONE ? 0 : now));
        if (entries.size() > MAX_ENTRIES) entries.remove(0);
        return write(new History(revision, entries), permitted) ? Result.SAVED : Result.DENIED;
    }

    Result edit(GoalExperience expected, Rating rating, long now, BooleanSupplier permitted) throws IOException {
        var old = read();
        var entries = new ArrayList<>(old.entries());
        int index = entries.indexOf(expected);
        if (index < 0) return Result.CONFLICT;
        if (rating == expected.rating()) return Result.UNCHANGED;
        if (!expected.current(now) || now < expected.ratedAtMs()) return Result.CONFLICT;
        long revision = nextRevision(old);
        entries.set(index, new GoalExperience(revision, expected.savedAtMs(), expected.evaluation(),
                rating, rating == Rating.NONE ? 0 : now));
        entries.removeIf(entry -> !entry.current(now));
        return write(new History(revision, entries), permitted) ? Result.SAVED : Result.DENIED;
    }

    Result delete(GoalExperience expected, BooleanSupplier permitted) throws IOException {
        var old = read();
        var entries = new ArrayList<>(old.entries());
        if (!entries.remove(expected)) return Result.CONFLICT;
        return write(new History(nextRevision(old), entries), permitted) ? Result.DELETED : Result.DENIED;
    }

    Result clear(long expected, BooleanSupplier permitted) throws IOException {
        var old = read();
        if (old.revision() != expected) return Result.CONFLICT;
        if (old.entries().isEmpty()) return Result.UNCHANGED;
        return write(new History(nextRevision(old), List.of()), permitted) ? Result.DELETED : Result.DENIED;
    }

    private static long nextRevision(History old) throws IOException {
        if (old.revision() == Long.MAX_VALUE) throw new IOException("Experience revision exhausted");
        return old.revision() + 1;
    }

    static final class Uncertain extends IOException {
        Uncertain(Throwable cause) { super("Experience publication could not be confirmed", cause); }
    }

    private boolean write(History next, BooleanSupplier permitted) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "goal-experience-", ".pending");
        try {
            var data = encode(next);
            var bytes = ByteBuffer.allocate(data.length + HASH_BYTES).put(data).put(digest(data));
            bytes.flip();
            commit.stage(temp, bytes);
            if (!permitted.getAsBoolean()) return false;
            try {
                commit.replace(temp, target);
                if (!next.equals(read())) throw new IOException("Experience readback mismatch");
            } catch (IOException | RuntimeException unconfirmed) {
                throw new Uncertain(unconfirmed);
            }
            return true;
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | SecurityException ignored) {
                // The canonical reader never uses staging paths.
            }
        }
    }

    private History read() throws IOException {
        byte[] encoded;
        try (var stream = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            byte[] limit = new byte[MAX_BYTES + 1];
            int length = 0;
            int n;
            while (length < limit.length && (n = stream.read(limit, length, limit.length - length)) != -1) {
                length += n;
            }
            encoded = Arrays.copyOf(limit, length);
        } catch (NoSuchFileException absent) {
            return new History(0, List.of());
        }
        if (encoded.length <= HASH_BYTES || encoded.length > MAX_BYTES) throw new IOException("Experience file size");
        int size = encoded.length - HASH_BYTES;
        byte[] data = Arrays.copyOf(encoded, size);
        if (!MessageDigest.isEqual(digest(data), Arrays.copyOfRange(encoded, size, encoded.length))) {
            throw new IOException("Experience checksum");
        }
        try (var input = new DataInputStream(new ByteArrayInputStream(data))) {
            if (input.readUnsignedByte() != VERSION) throw new IOException("Experience format");
            long revision = input.readLong();
            int count = input.readUnsignedByte();
            if (revision < 1 || count > MAX_ENTRIES) throw new IOException("Experience bounds");
            var entries = new ArrayList<GoalExperience>(count);
            var sessions = new HashSet<UUID>();
            var revisions = new HashSet<Long>();
            long priorSaved = 0;
            for (int i = 0; i < count; i++) {
                var entry = entry(input);
                if (entry.revision() > revision || !revisions.add(entry.revision())
                        || !sessions.add(entry.evaluation().criteria().sessionId()) || entry.savedAtMs() < priorSaved) {
                    throw new IOException("Experience entry ordering or duplicate");
                }
                entries.add(entry);
                priorSaved = entry.savedAtMs();
            }
            if (input.read() != -1) throw new IOException("Trailing experience data");
            return new History(revision, entries);
        } catch (IllegalArgumentException | DateTimeException invalid) {
            throw new IOException("Invalid experience data", invalid);
        }
    }

    private static GoalExperience entry(DataInputStream input) throws IOException {
        long revision = input.readLong();
        long saved = input.readLong();
        var goal = CoreGoalSession.Goal.valueOf(input.readUTF());
        var plan = UUID.fromString(input.readUTF());
        long version = input.readLong();
        var session = UUID.fromString(input.readUTF());
        var route = StrategyEvaluationEngine.Route.valueOf(input.readUTF());
        var criteria = new Criteria(goal, plan, version, session, route, ZonedDateTime.parse(input.readUTF()),
                input.readInt(), input.readInt(), input.readLong());
        var status = Status.valueOf(input.readUTF());
        var evaluation = new Evaluation(criteria, status, input.readLong(),
                measurement(input, Source.DEVICE_CLOCK), measurement(input, Source.BATTERY_MANAGER), false, false);
        return new GoalExperience(revision, saved, evaluation, Rating.valueOf(input.readUTF()), input.readLong());
    }

    private static byte[] encode(History history) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeByte(VERSION);
            output.writeLong(history.revision());
            output.writeByte(history.entries().size());
            for (var entry : history.entries()) {
                var evaluation = entry.evaluation();
                var criteria = evaluation.criteria();
                output.writeLong(entry.revision());
                output.writeLong(entry.savedAtMs());
                output.writeUTF(criteria.goal().name());
                output.writeUTF(criteria.planId().toString());
                output.writeLong(criteria.version());
                output.writeUTF(criteria.sessionId().toString());
                output.writeUTF(criteria.route().name());
                output.writeUTF(criteria.departure().toString());
                output.writeInt(criteria.minimum());
                output.writeInt(criteria.reviewMinutes());
                output.writeLong(criteria.capturedAtMs());
                output.writeUTF(evaluation.status().name());
                output.writeLong(evaluation.evaluatedAtMs());
                measurement(output, evaluation.time());
                measurement(output, evaluation.battery());
                output.writeUTF(entry.rating().name());
                output.writeLong(entry.ratedAtMs());
            }
        }
        if (bytes.size() + HASH_BYTES > MAX_BYTES) throw new IOException("Experience size");
        return bytes.toByteArray();
    }

    private static Measurement measurement(DataInputStream input, Source source) throws IOException {
        return input.readBoolean() ? new Measurement(source, input.readLong(), input.readLong()) : null;
    }

    private static void measurement(DataOutputStream output, Measurement measurement) throws IOException {
        output.writeBoolean(measurement != null);
        if (measurement != null) {
            output.writeLong(measurement.receivedAtMs());
            output.writeLong(measurement.value());
        }
    }

    private static byte[] digest(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
