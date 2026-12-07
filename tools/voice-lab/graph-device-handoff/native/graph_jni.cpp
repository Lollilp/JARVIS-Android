#include <jni.h>
#include <sstream>

#define main standalone_graph_main
#include "../../ort-arm64-spike/probe.cpp"
#undef main

class FixtureScope {
    std::array<std::vector<std::vector<int64_t>>, std::size(kFixtures)> ids_;
    std::array<std::vector<Segment>, std::size(kFixtures)> segments_;
public:
    ~FixtureScope() { kFixtures.fill({}); }

    void prepare(JNIEnv* env, jobjectArray cases) {
        require(cases && env->GetArrayLength(cases) == static_cast<jsize>(kFixtures.size()), "case_count");
        for (size_t i = 0; i < kFixtures.size(); i++) {
            auto rows = static_cast<jobjectArray>(env->GetObjectArrayElement(cases, i));
            require(rows, "missing_case");
            const auto length = env->GetArrayLength(rows);
            require(length > 0 && length <= 8, "segment_count");
            ids_[i].resize(length);
            for (jsize j = 0; j < length; j++) {
                auto array = static_cast<jintArray>(env->GetObjectArrayElement(rows, j));
                require(array, "missing_ids");
                const auto count = env->GetArrayLength(array);
                require(count > 0 && count <= static_cast<jsize>(kMaxIds), "id_count");
                std::array<jint, kMaxIds> raw;
                env->GetIntArrayRegion(array, 0, count, raw.data());
                env->DeleteLocalRef(array);
                require(!env->ExceptionCheck(), "ids_read_failed");
                for (jsize k = 0; k < count; k++) require(raw[k] >= 0 && raw[k] < 256, "id_range");
                auto& target = ids_[i][j];
                target.assign(raw.begin(), raw.begin() + count);
                segments_[i].push_back({target.data(), target.size()});
            }
            env->DeleteLocalRef(rows);
        }
        for (size_t i = 0; i < kFixtures.size(); i++) kFixtures[i] = {segments_[i].data(), segments_[i].size()};
    }
};

class UtfChars {
    JNIEnv* env_;
    jstring source_;
    const char* value_;
public:
    UtfChars(JNIEnv* env, jstring source) : env_(env), source_(source), value_(
        source ? env->GetStringUTFChars(source, nullptr) : nullptr) {}
    ~UtfChars() { if (value_) env_->ReleaseStringUTFChars(source_, value_); }
    const char* get() const { return value_; }
};

class Report {
    std::ostringstream data_;
    std::streambuf* const previous_ = std::cout.rdbuf(data_.rdbuf());
public:
    ~Report() { std::cout.rdbuf(previous_); }
    std::string json() const { return data_.str(); }
};

extern "C" JNIEXPORT jstring JNICALL Java_io_jarvis_c63graphlab_NativeProbe_run(
        JNIEnv* env, jclass, jstring ort, jstring onnx, jobjectArray cases, jboolean release) {
    try {
        // The Android worker serializes all native calls, including teardown.
        FixtureScope fixtures;
        fixtures.prepare(env, cases);
        UtfChars runtime(env, ort), model(env, onnx);
        require(runtime.get() && model.get(), "paths");
        Report result;
        if (release) check_release(runtime.get(), model.get());
        else bench(runtime.get(), model.get(), 2, true);
        return env->NewStringUTF(result.json().c_str());
    } catch (...) {
        // ORT exceptions may contain paths or input-derived values.
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "GRAPH_CHECK_FAILED");
        return nullptr;
    }
}
