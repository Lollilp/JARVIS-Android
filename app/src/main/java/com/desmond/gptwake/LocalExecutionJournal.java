package com.desmond.gptwake;

import static com.desmond.gptwake.LocalExecutionEngine.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Private, bounded audit history. The on-disk state never grants authority to resume. */
final class LocalExecutionJournal implements Journal {
    private static final int LEGACY_FORMAT = 1;
    private static final int ORCHESTRATION_FORMAT = 2;
    private static final int MAX_COMPLETED = 10;
    private static final int MAX_BYTES = 4096;
    private static final int DIGEST_BYTES = 32;
    private static final HashMap<Path, UUID> ACTIVE = new HashMap<>();
    private final Path path;
    private final Path lease;
    private final boolean orchestrated;
    private final FileCommit fileCommit;

    enum Fault { READ, CONFLICT, STAGE, REPLACEMENT, READBACK }

    static final class JournalFailure extends IOException {
        final Fault fault;

        JournalFailure(Fault fault, Throwable cause) {
            super("Execution journal " + fault, cause);
            this.fault = fault;
        }
    }

    /** Staging and publication are separate so a failed write never truncates the canonical file. */
    static class FileCommit {
        void stage(Path temp, ByteBuffer data) throws IOException {
            try (var file = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                while (data.hasRemaining()) file.write(data);
                file.force(true);
            }
        }

        void replace(Path temp, Path target) throws IOException {
            try (var directory = FileChannel.open(target.getParent(), StandardOpenOption.READ)) {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                directory.force(true);
            }
        }
    }

    LocalExecutionJournal(Path path) {
        this(path, false);
    }

    LocalExecutionJournal(Path path, boolean orchestrated) {
        this(path, orchestrated, new FileCommit());
    }

    LocalExecutionJournal(Path path, boolean orchestrated, FileCommit fileCommit) {
        this.fileCommit = fileCommit;
        this.path = path.toAbsolutePath().normalize();
        this.orchestrated = orchestrated;
        // Both versions represent the same local execution scope.
        this.lease = orchestrated ? this.path.resolveSibling("predeparture-v1.bin") : this.path;
    }

    @Override public boolean begin(Receipt receipt) throws IOException {
        synchronized (ACTIVE) {
            if (ACTIVE.containsKey(lease)) return false;
            List<Receipt> history;
            try {
                history = new ArrayList<>(readHistory());
            } catch (IOException | RuntimeException failure) {
                throw new JournalFailure(Fault.READ, failure);
            }
            history.add(receipt);
            write(history);
            ACTIVE.put(lease, receipt.sessionId());
            return true;
        }
    }

    @Override public void replace(Receipt expected, Receipt next) throws IOException {
        synchronized (ACTIVE) {
            List<Receipt> history;
            try {
                history = new ArrayList<>(read());
            } catch (IOException | RuntimeException failure) {
                throw new JournalFailure(Fault.READ, failure);
            }
            if (!expected.sessionId().equals(ACTIVE.get(lease)) || history.isEmpty()
                    || !Objects.equals(history.get(history.size() - 1), expected)) {
                throw new JournalFailure(Fault.CONFLICT, null);
            }
            history.set(history.size() - 1, next);
            write(history);
        }
    }

    @Override public void release(UUID id) {
        synchronized (ACTIVE) {
            ACTIVE.remove(lease, id);
        }
    }

    @Override public void verify(Receipt acknowledged, boolean requireHistory) throws IOException {
        synchronized (ACTIVE) {
            if (ACTIVE.containsKey(lease)) throw new JournalFailure(Fault.CONFLICT, null);
            var history = read();
            if (requireHistory && history.isEmpty()) throw new JournalFailure(Fault.CONFLICT, null);
            if (acknowledged == null) return;
            for (var row : history) {
                if (row.sessionId().equals(acknowledged.sessionId()) && row.planId().equals(acknowledged.planId())
                        && row.version() == acknowledged.version() && keepsCompleted(row, acknowledged)) return;
            }
            throw new JournalFailure(Fault.CONFLICT, null);
        }
    }

    private static boolean keepsCompleted(Receipt row, Receipt acknowledged) {
        for (int i = 0; i < acknowledged.operations().size(); i++) {
            var operation = acknowledged.operations().get(i);
            if (operation.state() == OperationState.COMPLETED && !Objects.equals(row.operations().get(i), operation)) {
                return false;
            }
        }
        return true;
    }

    List<Receipt> readHistory() throws IOException {
        synchronized (ACTIVE) {
            var rows = new ArrayList<Receipt>();
            for (var row : read()) {
                rows.add(row.status() == Status.RUNNING && !row.sessionId().equals(ACTIVE.get(lease))
                        ? row.stop(Status.INTERRUPTED) : row);
            }
            return List.copyOf(rows);
        }
    }

    private void write(List<Receipt> history) throws IOException {
        var fault = Fault.STAGE;
        Path temp = null;
        try {
            int limit = history.get(history.size() - 1).status() == Status.RUNNING ? MAX_COMPLETED + 1 : MAX_COMPLETED;
            var retained = history.subList(Math.max(0, history.size() - limit), history.size());
            byte[] data = encode(retained);
            temp = Files.createTempFile(path.getParent(), "predeparture-", ".pending");
            var encoded = ByteBuffer.allocate(data.length + DIGEST_BYTES).put(data).put(digest(data));
            encoded.flip();
            fileCommit.stage(temp, encoded);
            fault = Fault.REPLACEMENT;
            fileCommit.replace(temp, path);
            fault = Fault.READBACK;
            if (!read().equals(retained)) throw new IOException("Execution journal readback changed");
        } catch (IOException | RuntimeException failure) {
            throw new JournalFailure(fault, failure);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException | SecurityException unavailable) {
                    // Temporary files never supply data to the canonical reader.
                }
            }
        }
    }

    private byte[] encode(List<Receipt> retained) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeByte(orchestrated ? ORCHESTRATION_FORMAT : LEGACY_FORMAT);
            output.writeByte(retained.size());
            for (int i = 0; i < retained.size(); i++) {
                var row = retained.get(i);
                if (row.orchestrated() != orchestrated) throw new IOException("Journal mode mismatch");
                validate(row, i == retained.size() - 1);
                writeId(output, row.sessionId());
                writeId(output, row.planId());
                output.writeLong(row.version());
                output.writeUTF(row.status().name());
                if (orchestrated) {
                    for (var operation : row.operations()) {
                        output.writeUTF(operation.check().name());
                        output.writeUTF(operation.state().name());
                        output.writeLong(operation.startedAtMs());
                        writeObservation(output, operation.observation());
                    }
                } else {
                    writeObservation(output, row.departure());
                    writeObservation(output, row.battery());
                }
                output.writeBoolean(row.cancelled());
            }
        }
        byte[] data = bytes.toByteArray();
        if (data.length + DIGEST_BYTES > maxBytes()) throw new IOException("Journal size");
        return data;
    }

    private List<Receipt> read() throws IOException {
        byte[] encoded;
        try (var file = Files.newInputStream(path)) {
            byte[] limit = new byte[maxBytes() + 1];
            int length = 0;
            int n;
            while (length < limit.length && (n = file.read(limit, length, limit.length - length)) != -1) {
                length += n;
            }
            encoded = Arrays.copyOf(limit, length);
        } catch (NoSuchFileException absent) {
            return List.of();
        }
        if (encoded.length <= DIGEST_BYTES || encoded.length > maxBytes()) throw new IOException("Journal size");
        int length = encoded.length - DIGEST_BYTES;
        var data = Arrays.copyOf(encoded, length);
        if (!MessageDigest.isEqual(Arrays.copyOfRange(encoded, length, encoded.length), digest(data))) {
            throw new IOException("Journal checksum");
        }
        try (var input = new DataInputStream(new ByteArrayInputStream(data))) {
            int format = orchestrated ? ORCHESTRATION_FORMAT : LEGACY_FORMAT;
            if (input.readUnsignedByte() != format) throw new IOException("Journal format");
            int count = input.readUnsignedByte();
            if (count == 0 || count > MAX_COMPLETED + 1) throw new IOException("Journal count");
            var receipts = new ArrayList<Receipt>(count);
            var ids = new HashSet<UUID>();
            for (int i = 0; i < count; i++) {
                var id = readId(input);
                if (orchestrated && !ids.add(id)) throw new IOException("Repeated session");
                var plan = readId(input);
                long version = input.readLong();
                var status = Status.valueOf(input.readUTF());
                var receipt = orchestrated ? new Receipt(id, plan, version, status, List.of(
                        readOperation(input, Check.DEPARTURE_TIME, Source.DEVICE_CLOCK),
                        readOperation(input, Check.BATTERY, Source.BATTERY_MANAGER),
                        readOperation(input, Check.VERIFY_LOCAL_EVIDENCE, Source.LOCAL_JOURNAL)), input.readBoolean())
                        : new Receipt(id, plan, version, status, readObservation(input, Source.DEVICE_CLOCK),
                                readObservation(input, Source.BATTERY_MANAGER), input.readBoolean());
                validate(receipt, i == count - 1);
                receipts.add(receipt);
            }
            if (input.read() != -1) throw new IOException("Trailing journal data");
            return receipts;
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid journal entry", malformed);
        }
    }

    private int maxBytes() { return orchestrated ? MAX_BYTES * 2 : MAX_BYTES; }

    private static Operation readOperation(DataInputStream input, Check check, Source source) throws IOException {
        if (!input.readUTF().equals(check.name())) throw new IOException("Invalid operation order");
        var state = OperationState.valueOf(input.readUTF());
        return new Operation(check, state, input.readLong(), readObservation(input, source));
    }

    private static void validate(Receipt row, boolean last) throws IOException {
        if (row.version() < 1 || row.cancelled() != (row.status() == Status.CANCELLED)) {
            throw new IOException("Invalid journal state");
        }
        if (row.orchestrated()) {
            validateOrchestration(row, last);
            return;
        }
        var time = row.departure().result();
        var battery = row.battery().result();
        var status = row.status();
        boolean valid = switch (status) {
            case RUNNING -> last && ((time == Result.PENDING || time == Result.IN_PROGRESS) && battery == Result.PENDING
                    || time == Result.VERIFIED && (battery == Result.PENDING || battery == Result.IN_PROGRESS));
            case CHECKS_PASSED -> time == Result.VERIFIED && battery == Result.VERIFIED;
            case DEADLINE_BLOCKED -> time == Result.BLOCKED && battery == Result.PENDING;
            case CHARGE_BLOCKED -> time == Result.VERIFIED && battery == Result.BLOCKED;
            case CANCELLED, PLAN_CHANGED, STALE, ANDROID_UNAVAILABLE, CLOCK_UNAVAILABLE,
                    CHARGE_UNAVAILABLE, INTERRUPTED ->
                    (time == Result.PENDING || time == Result.UNCONFIRMED || time == Result.VERIFIED)
                            && (battery == Result.PENDING || time == Result.VERIFIED && battery == Result.UNCONFIRMED);
            default -> false;
        };
        if (!valid) throw new IOException("Invalid journal state");
    }

    private static void validateOrchestration(Receipt row, boolean last) throws IOException {
        Operation frontier = null;
        long previous = 0;
        int index = 0;
        for (var operation : row.operations()) {
            if (operation.check().ordinal() != index++) throw new IOException("Invalid operation order");
            validateObservation(operation);
            if (operation.startedAtMs() != 0 && operation.startedAtMs() < previous) {
                throw new IOException("Invalid observation order");
            }
            if (operation.state() == OperationState.COMPLETED && frontier == null) {
                previous = operation.observation().receivedAtMs();
                continue;
            }
            if (frontier == null) frontier = operation;
            else if (operation.state() != OperationState.PENDING) throw new IOException("Operation beyond frontier");
        }
        var state = frontier == null ? OperationState.COMPLETED : frontier.state();
        boolean valid = switch (row.status()) {
            case RUNNING -> last && (state == OperationState.READY || state == OperationState.RUNNING);
            case CHECKS_PASSED -> state == OperationState.COMPLETED;
            case DEADLINE_BLOCKED -> state == OperationState.BLOCKED && frontier.check() == Check.DEPARTURE_TIME
                    && frontier.observation().result() == Result.BLOCKED;
            case CHARGE_BLOCKED -> state == OperationState.BLOCKED && frontier.check() == Check.BATTERY
                    && frontier.observation().result() == Result.BLOCKED;
            case CANCELLED -> state == OperationState.CANCELLED;
            case PLAN_CHANGED, STALE, ANDROID_UNAVAILABLE -> state == OperationState.BLOCKED
                    && frontier.observation().result() != Result.BLOCKED;
            case CLOCK_UNAVAILABLE, INTERRUPTED -> state == OperationState.FAILED;
            case CHARGE_UNAVAILABLE -> state == OperationState.FAILED && frontier.check() == Check.BATTERY;
            default -> false;
        };
        if (!valid) throw new IOException("Invalid orchestration state");
    }

    private static void validateObservation(Operation operation) throws IOException {
        var value = operation.observation();
        long start = operation.startedAtMs();
        boolean noResult = value.source() == null && value.receivedAtMs() == 0 && value.value() == 0;
        boolean noObservation = noResult && value.result() == (start == 0 ? Result.PENDING : Result.UNCONFIRMED);
        var source = switch (operation.check()) {
            case DEPARTURE_TIME -> Source.DEVICE_CLOCK;
            case BATTERY -> Source.BATTERY_MANAGER;
            case VERIFY_LOCAL_EVIDENCE -> Source.LOCAL_JOURNAL;
        };
        boolean measured = start > 0 && value.source() == source && value.receivedAtMs() >= start
                && (source != Source.BATTERY_MANAGER || CoreBatteryStatus.capacity((int) value.value()).isPresent()
                    && value.value() == (int) value.value())
                && (source != Source.LOCAL_JOURNAL || value.value() == 0);
        boolean valid = switch (operation.state()) {
            case PENDING, READY -> start == 0 && noObservation;
            case RUNNING -> start > 0 && noResult && value.result() == Result.IN_PROGRESS;
            case COMPLETED -> measured && value.result() == Result.VERIFIED;
            case BLOCKED -> (measured && value.result() == Result.BLOCKED) || noObservation;
            case CANCELLED, FAILED -> noObservation;
        };
        if (start < 0 || !valid) throw new IOException("Invalid operation result");
    }

    private static void writeObservation(DataOutputStream output, Observation value) throws IOException {
        output.writeUTF(value.result().name());
        output.writeLong(value.receivedAtMs());
        output.writeLong(value.value());
    }

    private static Observation readObservation(DataInputStream input, Source source) throws IOException {
        var result = Result.valueOf(input.readUTF());
        long at = input.readLong();
        long value = input.readLong();
        if (result == Result.VERIFIED || result == Result.BLOCKED) {
            if (at <= 0 || source == Source.BATTERY_MANAGER && (value < 0 || value > 100)) {
                throw new IOException("Invalid observation");
            }
            return new Observation(result, source, at, value);
        }
        if (at != 0 || value != 0) throw new IOException("Unexpected observation");
        return new Observation(result, null, 0, 0);
    }

    private static void writeId(DataOutputStream stream, UUID id) throws IOException {
        stream.writeLong(id.getMostSignificantBits());
        stream.writeLong(id.getLeastSignificantBits());
    }

    private static UUID readId(DataInputStream stream) throws IOException {
        return new UUID(stream.readLong(), stream.readLong());
    }

    private static byte[] digest(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
