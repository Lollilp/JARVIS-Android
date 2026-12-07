package io.jarvis.c63phonemizer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class Frontend {
    static { System.loadLibrary("c63probe"); }

    private static native int init(byte[] directory);
    private static native byte[][] clauses(byte[] text);
    private static native void close();

    private static final Pattern RAW = Pattern.compile("\\[\\[.*?\\]\\]");
    private static final Pattern FLAGS = Pattern.compile("\\([^)]+\\)");
    private static final java.nio.charset.Charset UTF8 = StandardCharsets.UTF_8;

    static String dataHash(Path root) throws Exception {
        MessageDigest tree = MessageDigest.getInstance("SHA-256");
        try (Stream<Path> treePaths = Files.walk(root)) {
            List<Path> files = treePaths.filter(Files::isRegularFile).sorted().collect(Collectors.toList());
            byte[] buffer = new byte[32768];
            for (Path path : files) {
                MessageDigest file = MessageDigest.getInstance("SHA-256");
                try (InputStream input = Files.newInputStream(path)) {
                    for (int n; (n = input.read(buffer)) != -1;) file.update(buffer, 0, n);
                }
                tree.update(root.relativize(path).toString().getBytes(UTF8));
                tree.update((byte) 0);
                tree.update(file.digest());
            }
        }
        return Digests.hex(tree.digest());
    }

    private static void codePoints(String text, List<String> to) {
        text.codePoints().forEach(point -> to.add(new String(Character.toChars(point))));
    }

    private static void appendIds(List<Integer> out, int[] ids) {
        if (ids == null) throw new IllegalArgumentException("unmapped_ipa");
        for (int id : ids) out.add(id);
    }

    private static int[][] toIds(List<List<String>> groups, Map<String, int[]> table) {
        int[][] rows = new int[groups.size()][];
        for (int i = 0; i < groups.size(); i++) {
            List<Integer> values = new ArrayList<>();
            appendIds(values, table.get("^"));
            appendIds(values, table.get("_"));
            for (String symbol : groups.get(i)) {
                appendIds(values, table.get(symbol));
                appendIds(values, table.get("_"));
            }
            appendIds(values, table.get("$"));
            rows[i] = values.stream().mapToInt(Integer::intValue).toArray();
        }
        return rows;
    }

    private static List<String> splitClusters(String phonemes, String[] clusters) {
        List<String> result = new ArrayList<>();
        for (int index = 0; index < phonemes.length();) {
            String token = null;
            for (String cluster : clusters) {
                if (phonemes.startsWith(cluster, index)) { token = cluster; break; }
            }
            if (token == null) token = new String(Character.toChars(phonemes.codePointAt(index)));
            result.add(token);
            index += token.length();
        }
        return result;
    }

    private static List<List<String>> natural(String text, String[] clusters) {
        byte[][] clauses = clauses(text.getBytes(UTF8));
        List<List<String>> result = new ArrayList<>();
        StringBuilder pending = new StringBuilder();
        for (int i = 0; i < clauses.length; i += 3) {
            String ipa = FLAGS.matcher(new String(clauses[i], UTF8)).replaceAll("");
            String punctuation = new String(clauses[i + 1], UTF8);
            String gap = punctuation.equals(",") || punctuation.equals(":") || punctuation.equals(";") ? " " : "";
            pending.append(Normalizer.normalize(ipa + punctuation + gap, Normalizer.Form.NFD));
            if (clauses[i + 2][0] == 1) {
                result.add(splitClusters(pending.toString(), clusters));
                pending.setLength(0);
            }
        }
        if (pending.length() > 0) result.add(splitClusters(pending.toString(), clusters));
        return result;
    }

    private static List<List<String>> phonemes(String phrase, String[] clusters) {
        Matcher matcher = RAW.matcher(phrase);
        List<String> blocks = new ArrayList<>();
        int cursor = 0;
        while (matcher.find()) {
            blocks.add(phrase.substring(cursor, matcher.start()));
            blocks.add(matcher.group());
            cursor = matcher.end();
        }
        blocks.add(phrase.substring(cursor));
        List<List<String>> sentences = new ArrayList<>();
        boolean previousRaw = false;
        for (int i = 0; i < blocks.size(); i++) {
            String block = blocks.get(i);
            if ((i & 1) == 1) {
                if (sentences.isEmpty()) sentences.add(new ArrayList<>());
                List<String> last = sentences.get(sentences.size() - 1);
                if (blocks.get(i - 1).endsWith(" ")) last.add(" ");
                // The only raw block in the pinned corpus uses ASCII spaces and BMP IPA.
                codePoints(block.substring(2, block.length() - 2).trim(), last);
                if (blocks.get(i + 1).startsWith(" ")) last.add(" ");
                previousRaw = true;
            } else {
                List<List<String>> parsed = natural(block, clusters);
                if (previousRaw && !parsed.isEmpty()) sentences.get(sentences.size() - 1).addAll(parsed.remove(0));
                sentences.addAll(parsed);
                previousRaw = false;
            }
        }
        if (!sentences.isEmpty() && sentences.get(sentences.size() - 1).isEmpty()) sentences.remove(sentences.size() - 1);
        return sentences;
    }

    private static void mismatch(StringBuilder out, int phrase, int sentence, int[] expected, int[] actual) {
        int index = 0;
        while (index < Math.min(expected.length, actual.length) && expected[index] == actual[index]) index++;
        if (out.length() > 0) out.append(',');
        out.append("{\"phrase\":").append(phrase).append(",\"sentence\":").append(sentence)
           .append(",\"first_diff\":").append(index)
           .append(",\"expected_length\":").append(expected.length).append(",\"actual_length\":").append(actual.length)
           .append(",\"expected_id\":").append(index < expected.length ? expected[index] : "null")
           .append(",\"actual_id\":").append(index < actual.length ? actual[index] : "null").append('}');
    }

    static synchronized String check(Path root) throws Exception {
        if (!dataHash(root).equals(Corpus.DATA_SHA)) throw new IOException("data_hash_mismatch");
        Map<String, int[]> table = new HashMap<>();
        for (int i = 0; i < Corpus.SYMBOLS.length; i++) table.put(Corpus.SYMBOLS[i], Corpus.VALUES[i]);
        if (table.size() != 166) throw new IllegalStateException("table_size");
        String[] clusters = Corpus.CLUSTERS.clone();
        Arrays.sort(clusters, Comparator.comparingInt(String::length).reversed());
        if (init(root.toString().getBytes(UTF8)) <= 0) throw new IOException("espeak_init");
        int matched = 0;
        StringBuilder bad = new StringBuilder();
        try {
            for (int i = 0; i < Corpus.PHRASES.length; i++) {
                int[][] expected = Corpus.IDS[i], actual;
                try { actual = toIds(phonemes(Corpus.PHRASES[i], clusters), table); }
                catch (IllegalArgumentException error) { actual = new int[0][]; }
                for (int row = 0; row < Math.max(expected.length, actual.length); row++) {
                    int[] a = row < expected.length ? expected[row] : new int[0];
                    int[] b = row < actual.length ? actual[row] : new int[0];
                    if (Arrays.equals(a, b)) matched++;
                    else mismatch(bad, i + 1, row + 1, a, b);
                }
            }
        } finally {
            close();
        }
        boolean ok = matched == 31 && bad.length() == 0;
        return "{\"probe\":\"frontend\",\"pass\":" + ok + ",\"matched\":" + matched
                + ",\"expected\":31,\"dictionary_sha256\":\"" + Corpus.DATA_SHA + "\",\"mismatch\":[" + bad + "]}";
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("one espeak data directory required");
        String result = check(java.nio.file.Paths.get(args[0]));
        System.out.println(result);
        if (!result.contains("\"pass\":true")) System.exit(1);
    }
}
