#include "../native/graph_jni.cpp"

// Exercise the same inputs and cancellation API once, without a host benchmark.
extern "C" JNIEXPORT void JNICALL Java_io_jarvis_c63graphlab_GraphLabTest_nativeCancel(
        JNIEnv* env, jclass, jstring ort, jstring onnx, jobjectArray cases) {
    try {
        FixtureScope fixtures;
        fixtures.prepare(env, cases);
        UtfChars path(env, ort), weights(env, onnx);
        require(path.get() && weights.get(), "paths");
        Runtime runtime(path.get());
        Ort::Env context(ORT_LOGGING_LEVEL_FATAL, "c63_graph_smoke");
        context.DisableTelemetryEvents();
        auto options = cpu_options(true);
        Ort::Session session(context, weights.get(), options);
        validate_schema(session);
        Generation scope;
        auto cancelled = run(session, kFixtures[9], scope, 5ms, true);
        require(cancelled.native_terminated && cancelled.frames == 0, "cancellation");
        require(run(session, kFixtures[9], scope, kDeadline, false).frames > 0, "post_cancel");
    } catch (...) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/AssertionError"), "native smoke");
    }
}
