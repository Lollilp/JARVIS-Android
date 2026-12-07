#include <jni.h>
#include <sstream>

// Reuse the exact previously reviewed graph-only probe and its cancellation checks.
#define main standalone_graph_main
#include "../../ort-arm64-spike/probe.cpp"
#undef main

class JsonOutput {
    std::ostringstream stream_;
    std::streambuf* const previous_ = std::cout.rdbuf(stream_.rdbuf());
public:
    ~JsonOutput() { std::cout.rdbuf(previous_); }
    std::string json() const { return stream_.str(); }
};

extern "C" JNIEXPORT jstring JNICALL Java_io_jarvis_c63phonemizer_ProbeService_graph(
        JNIEnv* env, jclass, jstring lib, jstring model, jboolean release) {
    const char* lib_chars = env->GetStringUTFChars(lib, nullptr);
    if (!lib_chars) return nullptr;
    const std::string library(lib_chars);
    env->ReleaseStringUTFChars(lib, lib_chars);
    const char* model_chars = env->GetStringUTFChars(model, nullptr);
    if (!model_chars) return nullptr;
    const std::string weights(model_chars);
    env->ReleaseStringUTFChars(model, model_chars);
    try {
        JsonOutput json;
        if (release) check_release(library.c_str(), weights.c_str());
        else bench(library.c_str(), weights.c_str(), 1, true);
        return env->NewStringUTF(json.json().c_str());
    } catch (...) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "native_graph_failed");
        return nullptr;
    }
}
