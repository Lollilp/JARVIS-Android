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
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Private, bounded audit history. The on-disk state never grants authority to resume. */
final class LocalExecutionJournal implements Journal {
    private static final int FORMAT = 1;
    private static final int MAX_COMPLETED = 10;
    private static final int MAX_BYTES = 4096;
    private static final int DIGEST_BYTES = 32;
    private static final HashMap<Path, UUID> ACTIVE = new HashMap<>();
    private final Path path;

    LocalExecutionJournal(Path path) {
        this.path = path.toAbsolutePath().normalize();
    }

    @Override public boolean begin(Receipt receipt) throws IOException {
        synchronized (ACTIVE) {
            if (ACTIVE.containsKey(path)) return false;
            var history = new ArrayList<>(readHistory());
            history.add(receipt);
            write(history);
            ACTIVE.put(path, receipt.sessionId());
            return true;
        }
    }

    @Override public void replace(Receipt expected, Receipt next) throws IOException {
        synchronized (ACTIVE) {
            var history = new ArrayList<>(read());
            if (!expected.sessionId().equals(ACTIVE.get(path)) || history.isEmpty()
                    || !Objects.equals(history.get(history.size() - 1), expected)) {
                throw new IOException("Execution journal conflict");
            }
            history.set(history.size() - 1, next);
            write(history);
        }
    }

    @Override public void release(UUID id) {
        synchronized (ACTIVE) {
            ACTIVE.remove(path, id);
        }
    }

    List<Receipt> readHistory() throws IOException {
        synchronized (ACTIVE) {
            var rows = new ArrayList<Receipt>();
            for (var row : read()) {
                rows.add(row.status() == Status.RUNNING && !row.sessionId().equals(ACTIVE.get(path))
                        ? row.stop(Status.INTERRUPTED) : row);
            }
            return List.copyOf(rows);
        }
    }

    private void write(List<Receipt> history) throws IOException {
        int limit = history.get(history.size() - 1).status() == Status.RUNNING ? MAX_COMPLETED + 1 : MAX_COMPLETED;
        var retained = history.subList(Math.max(0, history.size() - limit), history.size());
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeByte(FORMAT);
            output.writeByte(retained.size());
            for (var row : retained) {
                writeId(output, row.sessionId());
                writeId(output, row.planId());
                output.writeLong(row.version());
                output.writeUTF(row.status().name());
                writeObservation(output, row.departure());
                writeObservation(output, row.battery());
                output.writeBoolean(row.cancelled());
            }
        }
        byte[] data = bytes.toByteArray();
        var temp = Files.createTempFile(path.getParent(), "predeparture-", ".pending");
        try {
            try (var file = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                var encoded = ByteBuffer.allocate(data.length + DIGEST_BYTES).put(data).put(digest(data));
                encoded.flip();
                while (encoded.hasRemaining()) file.write(encoded);
                file.force(true);
            }
            try (var directory = FileChannel.open(path.getParent(), StandardOpenOption.READ)) {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                directory.force(true);
            }
            if (!read().equals(retained)) throw new IOException("Execution journal readback changed");
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private List<Receipt> read() throws IOException {
        byte[] encoded;
        try (var file = Files.newInputStream(path)) {
            byte[] limit = new byte[MAX_BYTES + 1];
            int length = 0;
            int n;
            while (length < limit.length && (n = file.read(limit, length, limit.length - length)) != -1) {
                length += n;
            }
            encoded = Arrays.copyOf(limit, length);
        } catch (NoSuchFileException absent) {
            return List.of();
        }
        if (encoded.length <= DIGEST_BYTES || encoded.length > MAX_BYTES) throw new IOException("Journal size");
        int length = encoded.length - DIGEST_BYTES;
        var data = Arrays.copyOf(encoded, length);
        if (!MessageDigest.isEqual(Arrays.copyOfRange(encoded, length, encoded.length), digest(data))) {
            throw new IOException("Journal checksum");
        }
        try (var input = new DataInputStream(new ByteArrayInputStream(data))) {
            if (input.readUnsignedByte() != FORMAT) throw new IOException("Journal format");
            int count = input.readUnsignedByte();
            if (count == 0 || count > MAX_COMPLETED + 1) throw new IOException("Journal count");
            var receipts = new ArrayList<Receipt>(count);
            for (int i = 0; i < count; i++) {
                var receipt = new Receipt(readId(input), readId(input), input.readLong(),
                        Status.valueOf(input.readUTF()), readObservation(input, Source.DEVICE_CLOCK),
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

    private static void validate(Receipt row, boolean last) throws IOException {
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
        if (!valid || row.version() < 1 || row.cancelled() != (status == Status.CANCELLED)) {
            throw new IOException("Invalid journal state");
        }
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
