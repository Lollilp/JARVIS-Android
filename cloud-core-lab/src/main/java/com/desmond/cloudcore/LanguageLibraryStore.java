package com.desmond.cloudcore;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import org.json.JSONException;

/** Durable, private library slots. The journal commit is the only point at which activation changes. */
final class LanguageLibraryStore {
    private static final Object LOCK = new Object();
    private static final int JOURNAL_MAGIC = 0x4a4c5331; // JLS1
    private static final int JOURNAL_DATA_BYTES = 4 * Integer.BYTES;
    private static final int JOURNAL_BYTES = JOURNAL_DATA_BYTES + 32;
    private record Journal(int highest, int active, int previous) {}
    record Selection(IntentEngine engine, int highest, boolean canRollback, boolean usingFallback, boolean damaged) {}
    interface Source { byte[] fetch() throws IOException; }

    private final Path directory;
    private final IntentEngine builtIn;
    private final byte[] key;

    LanguageLibraryStore(Path directory, IntentEngine builtIn, byte[] key) {
        this.directory = directory;
        this.builtIn = builtIn;
        this.key = key.clone();
    }

    Selection current() {
        synchronized (LOCK) {
            try {
                return select(readJournal());
            } catch (IOException | GeneralSecurityException badJournal) {
                return new Selection(builtIn, builtIn.libraryVersion, false, true, true);
            }
        }
    }

    Selection update(Source source) throws GeneralSecurityException, JSONException, IOException {
        return install(source.fetch());
    }

    Selection install(byte[] bytes) throws GeneralSecurityException, JSONException, IOException {
        if (bytes.length > SignedLibraryUpdate.MAX_BUNDLE_BYTES) throw new IOException("Library bundle too large");
        byte[] snapshot = bytes.clone();
        var candidate = SignedLibraryUpdate.verify(key, snapshot, builtIn);
        synchronized (LOCK) {
            var journal = readJournal();
            int version = candidate.libraryVersion;
            if (version <= Math.max(journal.highest(), builtIn.libraryVersion)) {
                throw new GeneralSecurityException("Library version already seen");
            }
            var selected = select(journal);
            if (!Files.exists(journalPath())) saveJournal(journal);
            persist(versionPath(version), snapshot);
            int previous = selected.engine().libraryVersion > builtIn.libraryVersion
                    ? selected.engine().libraryVersion : 0;
            saveJournal(new Journal(version, version, previous));
            clean(version, previous);
            return new Selection(candidate, version, true, false, false);
        }
    }

    Selection rollback() throws IOException, GeneralSecurityException {
        synchronized (LOCK) {
            var state = readJournal();
            if (state.active() == 0) return select(state);
            var previous = verifiedSlot(state.previous());
            if (previous == null) previous = builtIn;
            int version = previous.libraryVersion > builtIn.libraryVersion ? previous.libraryVersion : 0;
            saveJournal(new Journal(state.highest(), version, 0));
            clean(version, 0);
            return new Selection(previous, Math.max(state.highest(), builtIn.libraryVersion), version > 0, false, false);
        }
    }

    private Selection select(Journal journal) {
        IntentEngine active = verifiedSlot(journal.active());
        if (active == null) active = verifiedSlot(journal.previous());
        int highest = Math.max(journal.highest(), builtIn.libraryVersion);
        boolean fallback = journal.active() > builtIn.libraryVersion
                && (active == null || journal.active() != active.libraryVersion);
        return new Selection(active == null ? builtIn : active, highest,
                journal.active() > builtIn.libraryVersion, fallback, false);
    }

    private IntentEngine verifiedSlot(int version) {
        if (version <= builtIn.libraryVersion) return null;
        try (var input = Files.newInputStream(versionPath(version))) {
            var engine = SignedLibraryUpdate.verify(key, readLimited(input, SignedLibraryUpdate.MAX_BUNDLE_BYTES), builtIn);
            return engine.libraryVersion == version ? engine : null;
        } catch (IOException | JSONException | GeneralSecurityException corrupted) {
            return null;
        }
    }

    private Journal readJournal() throws IOException, GeneralSecurityException {
        if (!Files.exists(journalPath())) {
            if (Files.isDirectory(directory)) {
                try (var files = Files.newDirectoryStream(directory, "v*.jarlib")) {
                    if (files.iterator().hasNext()) throw new IOException("Missing library journal");
                }
            }
            return new Journal(builtIn.libraryVersion, 0, 0);
        }
        byte[] bytes;
        try (var input = Files.newInputStream(journalPath())) {
            bytes = readLimited(input, JOURNAL_BYTES);
        }
        if (bytes.length != JOURNAL_BYTES) throw new IOException("Incomplete library journal");
        byte[] data = Arrays.copyOf(bytes, JOURNAL_DATA_BYTES);
        if (!MessageDigest.isEqual(SignedLibraryUpdate.sha256(data), Arrays.copyOfRange(bytes, JOURNAL_DATA_BYTES, bytes.length))) {
            throw new IOException("Library journal integrity check failed");
        }
        var buffer = ByteBuffer.wrap(data);
        int magic = buffer.getInt(), highest = buffer.getInt(), active = buffer.getInt(), previous = buffer.getInt();
        if (magic != JOURNAL_MAGIC || highest < 0 || active < 0 || previous < 0 || active > highest
                || previous > highest || (previous != 0 && previous >= active)) throw new IOException("Invalid library journal");
        return new Journal(highest, active, previous);
    }

    private void saveJournal(Journal journal) throws IOException, GeneralSecurityException {
        byte[] data = ByteBuffer.allocate(JOURNAL_DATA_BYTES).putInt(JOURNAL_MAGIC)
                .putInt(journal.highest()).putInt(journal.active()).putInt(journal.previous()).array();
        persist(journalPath(), ByteBuffer.allocate(JOURNAL_BYTES).put(data).put(SignedLibraryUpdate.sha256(data)).array());
    }

    private void persist(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(directory);
        Path staging = Files.createTempFile(directory, "stage-", ".tmp");
        try {
            try (var out = new FileOutputStream(staging.toFile())) {
                out.write(bytes);
                out.getFD().sync();
            }
            Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private void clean(int active, int previous) {
        try (var files = Files.newDirectoryStream(directory, "v*.jarlib")) {
            for (var file : files) {
                if (!file.equals(versionPath(active)) && !file.equals(versionPath(previous))) Files.deleteIfExists(file);
            }
        } catch (IOException cleanup) {
            // Orphaned files are never selected without a journal reference.
        }
    }

    private Path journalPath() { return directory.resolve("library-state"); }
    private Path versionPath(int version) { return directory.resolve("v" + version + ".jarlib"); }

    static byte[] readLimited(InputStream input, int limit) throws IOException {
        var result = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (count == 0 || count > limit - result.size()) throw new IOException("Invalid library size");
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }
}
