package com.desmond.voicecore;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/** Linux/JDK replay entry point. Only synthetic or licensed fixture input. */
public final class HostReplay {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("train")) {
            var templates = new WakeWordEngine.Template[args.length - 3];
            for (int i = 0; i < templates.length; ++i) {
                short[] audio = pcm(Path.of(args[i + 3]));
                templates[i] = WakeWordEngine.train(audio);
                Arrays.fill(audio, (short) 0);
            }
            try (var output = new DataOutputStream(Files.newOutputStream(Path.of(args[1])))) {
                WakeWordEngine.write(output, templates, Float.parseFloat(args[2]));
            }
            return;
        }
        WakeWordEngine detector;
        try (var input = new DataInputStream(Files.newInputStream(Path.of(args[1])))) {
            detector = WakeWordEngine.load(input);
        }
        var samples = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var cpu = ManagementFactory.getThreadMXBean();
        for (String path; (path = samples.readLine()) != null;) {
            detector.reset();
            short[] audio = pcm(Path.of(path));
            int hits = 0, first = -1;
            long start = System.nanoTime(), cpuStart = cpu.getCurrentThreadCpuTime();
            for (int i = 0; i < audio.length; ++i) {
                if (detector.accept(audio[i])) {
                    if (hits == 0) first = i + 1;
                    hits++;
                }
            }
            System.out.printf(Locale.ROOT, "%d %d %s %.6f %.6f%n", hits, first,
                    Float.toString(detector.bestDistance()), (System.nanoTime() - start) / 1e9,
                    (cpu.getCurrentThreadCpuTime() - cpuStart) / 1e9);
            Arrays.fill(audio, (short) 0);
        }
        detector.reset();
    }

    private static short[] pcm(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length % 2 != 0 || bytes.length > 600 * WakeWordEngine.RATE * 2)
            throw new IllegalArgumentException("Invalid synthetic/authorized PCM fixture");
        short[] result = new short[bytes.length / 2];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(result);
        Arrays.fill(bytes, (byte) 0);
        return result;
    }
}
