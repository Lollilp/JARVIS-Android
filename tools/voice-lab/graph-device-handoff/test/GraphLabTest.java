package io.jarvis.c63graphlab;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

public final class GraphLabTest {
    private static native void nativeCancel(String runtime, String model, int[][][] fixtures);

    private static void check(boolean result, String label) {
        if (!result) throw new AssertionError(label);
    }

    private static void limits() {
        long ram = 384 * 1_048_576L, storage = 128 * 1_048_576L;
        check(Inputs.preflight(32, true, false, ram, storage) == null, "exact boundary");
        check("REQUIRES_ARM64_API32".equals(Inputs.preflight(31, true, false, ram, storage)), "old API");
        check("REQUIRES_ARM64_API32".equals(Inputs.preflight(32, false, false, ram, storage)), "ABI mismatch");
        check("NOT_ENOUGH_RAM".equals(Inputs.preflight(32, true, false, ram - 1, storage)), "RAM threshold");
        check("NOT_ENOUGH_RAM".equals(Inputs.preflight(32, true, true, ram, storage)), "low memory signal");
        check("NOT_ENOUGH_STORAGE".equals(Inputs.preflight(32, true, false, ram, storage - 1)), "storage threshold");
    }

    private static void importModel(Path work) throws IOException {
        Inputs.Pin test = new Inputs.Pin(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        Path cached = work.resolve(Inputs.MODEL);
        Path partial = work.resolve(Inputs.PART);
        byte[] contents = "abc".getBytes(StandardCharsets.UTF_8);
        test.install(new ByteArrayInputStream(contents), work, Inputs.MODEL);
        test.check(cached);
        for (String invalid : new String[]{"note", "aa", "xxx"}) {
            try {
                ByteArrayInputStream in = new ByteArrayInputStream(invalid.getBytes(StandardCharsets.UTF_8));
                test.install(in, work, Inputs.MODEL);
                throw new AssertionError("invalid file accepted");
            } catch (IOException expected) {
                check(!Files.exists(partial), "stage cleared after invalid input");
                check(Arrays.equals(Files.readAllBytes(cached), contents), "last valid input retained");
            }
        }
        Files.delete(cached);
    }

    private static void lifecycle() {
        OperationGate gate = new OperationGate();
        long first = gate.begin();
        check(first > 0 && gate.begin() == 0, "single execution");
        check(gate.cancel() == first && gate.begin() == 0 && !gate.finish(first), "stop waits for worker");
        check(!gate.stopped(first + 1) && gate.stopped(first), "stale stop acknowledgement");
        long second = gate.begin();
        check(second != first && !gate.finish(first), "stale result during new operation");
        long otherWindow = new OperationGate().begin();
        check(otherWindow != second && !gate.finish(otherWindow), "unique IDs after Activity recreation");
        gate.disconnected();
        check(!gate.finish(second), "late result after background, screen lock or worker death");
        long third = gate.begin();
        check(gate.finish(third) && !gate.finish(third) && gate.idle(), "single result delivery");
    }

    private static int[][][] fixtures(Path config) throws Exception {
        Inputs.JSON.check(config);
        int[][][] cases = GraphInput.fromVerifiedJson(Files.readAllBytes(config));
        check(cases.length == 12 && cases[9].length == 2, "fixed test suite");
        int count = 0;
        for (int[][] test : cases) {
            count += test.length;
            for (int[] row : test) {
                check(row[0] == 1 && row[1] == 0 && row[row.length - 1] == 2, "fixed framing");
                for (int i = 3; i < row.length; i += 2) check(row[i] == 0, "PAD after symbol");
            }
        }
        check(count == 16, "segment count");
        return cases;
    }

    public static void main(String[] args) throws Exception {
        limits();
        importModel(Paths.get(args[0]));
        lifecycle();
        int[][][] cases = fixtures(Paths.get(args[1]));
        System.out.println("PASS preflight, atomic import, cancel/stale/duplicate gate, 12 cases/16 sequences");
        if (args.length == 4) {
            String result = NativeProbe.run(args[2], args[3], cases, true);
            JSONArray cycles = new JSONObject(result).getJSONArray("session_cycles");
            check(cycles.length() == 3, "three session lifecycles");
            for (int i = 0; i < cycles.length(); i++) {
                JSONObject stop = cycles.getJSONObject(i);
                check(stop.has("after_render_kib") && stop.has("after_session_close_kib"), "PSS schema");
            }
            nativeCancel(args[2], args[3], cases);
            System.out.println("PASS Linux JNI smoke with exact graph, ORT cancel/recovery and three release cycles");
        }
    }
}
