package io.jarvis.c63graphlab;

final class NativeProbe {
    static { System.loadLibrary("c63graph"); }
    private NativeProbe() {}
    static native String run(String runtime, String model, int[][][] fixtures, boolean release);
}
