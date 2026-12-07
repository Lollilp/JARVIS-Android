#define ORT_API_MANUAL_INIT
#include <onnxruntime_cxx_api.h>

#include <dlfcn.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdlib>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <iostream>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

struct Segment { const int64_t* ids; size_t size; };
struct Fixture { const Segment* segments; size_t size; };
#include "fixtures.inc"

using Clock = std::chrono::steady_clock;
using namespace std::chrono_literals;
constexpr size_t kMaxIds = 768;
constexpr size_t kSampleRate = 22050;
constexpr size_t kMaxSamples = 15 * kSampleRate;
constexpr auto kDeadline = 15s;
static_assert(ORT_API_VERSION == 27);

static void require(bool test, const char* reason) {
    if (!test) throw std::runtime_error(reason);
}

static double ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

class Runtime {
    void* handle_;
public:
    explicit Runtime(const char* path) : handle_(dlopen(path, RTLD_NOW | RTLD_LOCAL)) {
        require(handle_, "dlopen_failed");
        try {
            using GetBase = const OrtApiBase* (ORT_API_CALL*)();
            const auto get = reinterpret_cast<GetBase>(dlsym(handle_, "OrtGetApiBase"));
            require(get, "ort_api_base_missing");
            const auto* base = get();
            require(base && std::strcmp(base->GetVersionString(), "1.27.0") == 0, "wrong_ort_version");
            const auto* api = base->GetApi(ORT_API_VERSION);
            require(api && api->Run && api->CreateRunOptions && api->RunOptionsSetTerminate &&
                    api->ReleaseRunOptions && api->ReleaseSession, "required_ort_api_missing");
            Ort::InitApi(api);
        } catch (...) {
            dlclose(handle_);
            throw;
        }
    }
    ~Runtime() { dlclose(handle_); }
    Runtime(const Runtime&) = delete;
    Runtime& operator=(const Runtime&) = delete;
};

static long pss_kib() {
    std::ifstream input("/proc/self/smaps_rollup");
    std::string line;
    while (std::getline(input, line)) {
        if (line.compare(0, 4, "Pss:") == 0) return std::strtol(line.c_str() + 4, nullptr, 10);
    }
    return -1;
}

static void print_memory(long kib) {
    if (kib < 0) std::cout << "null";
    else std::cout << kib;
}

class PssMonitor {
    std::mutex mutex_;
    std::condition_variable cv_;
    bool done_ = false;
    long peak_ = -1;
    std::thread sampler_;
public:
    PssMonitor() : sampler_([this] {
        std::unique_lock lock(mutex_);
        do {
            peak_ = std::max(peak_, pss_kib());
        } while (!cv_.wait_for(lock, 40ms, [this] { return done_; }));
    }) {}
    ~PssMonitor() { stop(); }
    long stop() {
        {
            std::lock_guard lock(mutex_);
            done_ = true;
        }
        cv_.notify_one();
        if (sampler_.joinable()) sampler_.join();
        return peak_;
    }
};

class Generation {
    std::atomic<uint64_t> id_{0};
public:
    uint64_t begin() { return ++id_; }
    void invalidate(uint64_t id) { id_.compare_exchange_strong(id, id + 1); }
    bool accepts(uint64_t id) const { return id_.load() == id; }
};

class AbortTimer {
    Ort::RunOptions& options_;
    Generation& generation_;
    const uint64_t id_;
    std::mutex mutex_;
    std::condition_variable cv_;
    bool complete_ = false;
    bool signalled_ = false;
    bool terminate_failed_ = false;
    std::thread thread_;
public:
    AbortTimer(Ort::RunOptions& options, Generation& generation, uint64_t id,
               Clock::time_point deadline)
      : options_(options), generation_(generation), id_(id), thread_([this, deadline] {
          std::unique_lock lock(mutex_);
          if (cv_.wait_until(lock, deadline, [this] { return complete_; })) return;
          signalled_ = true;
          generation_.invalidate(id_);
          try { options_.SetTerminate(); }
          catch (...) { terminate_failed_ = true; }
      }) {}
    void stop() {
        {
            std::lock_guard lock(mutex_);
            complete_ = true;
        }
        cv_.notify_one();
        if (thread_.joinable()) thread_.join();
    }
    bool signalled() const { return signalled_; }             // Read after stop().
    bool terminate_failed() const { return terminate_failed_; }
    ~AbortTimer() { stop(); }
};

static size_t checked_count(const std::vector<int64_t>& shape, size_t remaining) {
    require(shape.size() == 4 && shape[0] == 1 && shape[1] == 1 && shape[2] == 1 &&
            shape[3] > 0 && static_cast<uint64_t>(shape[3]) <= remaining, "invalid_pcm_shape_or_length");
    return static_cast<size_t>(shape[3]);
}

static void validate_schema(const Ort::Session& session) {
    require(session.GetInputNames() == std::vector<std::string>{"input", "input_lengths", "scales"} &&
            session.GetOutputNames() == std::vector<std::string>{"output"}, "unexpected_io_names");
    const std::vector<std::vector<int64_t>> shapes{{-1,-1}, {-1}, {3}};
    for (size_t i = 0; i < shapes.size(); ++i) {
        const auto type = session.GetInputTypeInfo(i);
        auto tensor = type.GetTensorTypeAndShapeInfo();
        require(tensor.GetElementType() == (i < 2 ? ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64
                                                  : ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) &&
                tensor.GetShape() == shapes[i], "unexpected_input_schema");
    }
    const auto type = session.GetOutputTypeInfo(0);
    auto tensor = type.GetTensorTypeAndShapeInfo();
    require(tensor.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT &&
            tensor.GetShape() == std::vector<int64_t>{-1,1,1,-1}, "unexpected_output_schema");
}

static size_t infer(Ort::Session& session, const Fixture& fixture, Ort::RunOptions& options,
                    const Generation& scope, uint64_t id) {
    const auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
    constexpr const char* names[]{"input", "input_lengths", "scales"};
    constexpr const char* outputs[]{"output"};
    constexpr int64_t scalar_shape[]{1};
    constexpr int64_t scales_shape[]{3};
    std::array<int64_t, kMaxIds> ids{};
    size_t total = 0;
    require(fixture.size > 0 && fixture.size <= 8, "bad_fixture");
    for (size_t part = 0; part < fixture.size && scope.accepts(id); ++part) {
        const auto& segment = fixture.segments[part];
        require(segment.size > 0 && segment.size <= ids.size(), "fixture_id_limit");
        std::copy_n(segment.ids, segment.size, ids.begin());
        int64_t length = static_cast<int64_t>(segment.size);
        const int64_t input_shape[]{1, length};
        float scales[]{0.667f, 1.0f, 0.8f}; // volume is post-processing, never sent to the graph.
        std::array<Ort::Value, 3> inputs{
            Ort::Value::CreateTensor<int64_t>(memory, ids.data(), segment.size, input_shape, 2),
            Ort::Value::CreateTensor<int64_t>(memory, &length, 1, scalar_shape, 1),
            Ort::Value::CreateTensor<float>(memory, scales, 3, scales_shape, 1)
        };
        auto result = session.Run(options, names, inputs.data(), inputs.size(), outputs, 1);
        if (!scope.accepts(id)) return 0;
        require(result.size() == 1 && result[0].IsTensor(), "missing_pcm_tensor");
        const auto tensor = result[0].GetTensorTypeAndShapeInfo();
        require(tensor.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, "wrong_pcm_type");
        const auto count = checked_count(tensor.GetShape(), kMaxSamples - total);
        const auto* pcm = result[0].GetTensorData<float>();
        require(std::all_of(pcm, pcm + count, [](float s) { return std::isfinite(s); }) &&
                std::any_of(pcm, pcm + count, [](float s) { return s != 0.f; }), "invalid_or_silent_pcm");
        total += count;
    }
    return total;
}

struct Sample {
    double render_ms;
    size_t frames;
    bool native_terminated;
};

static Sample run(Ort::Session& session, const Fixture& fixture, Generation& scope,
                  Clock::duration delay, bool cancel) {
    const auto id = scope.begin();
    Ort::RunOptions options;
    const auto start = Clock::now();
    AbortTimer timer(options, scope, id, start + delay);
    size_t frames = 0;
    bool native_terminated = false;
    try {
        frames = infer(session, fixture, options, scope, id);
    } catch (const Ort::Exception& error) {
        const std::string message(error.what());
        native_terminated = message.find("terminate") != std::string::npos;
        if (!native_terminated) throw;
    }
    timer.stop();
    require(!timer.terminate_failed(), "terminate_api_failed");
    if (cancel) {
        require(timer.signalled() && !scope.accepts(id) && native_terminated, "native_cancel_not_observed");
        return {ms(start), 0, true};
    }
    require(scope.accepts(id) && !timer.signalled() && Clock::now() < start + delay &&
            !native_terminated && frames > 0, "discarded_or_empty_result");
    return {ms(start), frames, false};
}

static void self_test() {
    Generation gate;
    const auto stale = gate.begin();
    const auto active = gate.begin();
    gate.invalidate(stale);
    require(!gate.accepts(stale) && gate.accepts(active), "stale_generation");
    gate.invalidate(active);
    require(!gate.accepts(active) && gate.accepts(gate.begin()), "cancelled_generation");
    require(checked_count({1,1,1,22050}, kMaxSamples) == 22050, "valid_pcm_shape");
    for (auto shape : {std::vector<int64_t>{1,1,0,22050}, {1,1,1,0}, {1,1,1,500000}, {22050}}) {
        try {
            checked_count(shape, kMaxSamples);
        } catch (const std::runtime_error&) {
            continue;
        }
        throw std::runtime_error("bad_shape_accepted");
    }
    std::cout << "{\"self_test\":\"pass\"}\n";
}

static void print_quantiles(const std::vector<double>& samples) {
    auto sorted = samples;
    std::sort(sorted.begin(), sorted.end());
    const size_t n = sorted.size();
    const auto median = (sorted[(n - 1) / 2] + sorted[n / 2]) / 2;
    std::cout << "{\"p50\":" << median << ",\"p95\":" << sorted[static_cast<size_t>(std::ceil(0.95 * n)) - 1] << "}";
}

static Ort::SessionOptions cpu_options(bool arena) {
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(1).SetInterOpNumThreads(1).SetExecutionMode(ORT_SEQUENTIAL);
    options.DisableMemPattern();
    if (!arena) options.DisableCpuMemArena();
    return options;
}

static void check_release(const char* lib, const char* model) {
    std::array<long, 3> ready_pss{}, closed_pss{};
    const long baseline = pss_kib();
    {
        Runtime runtime(lib);
        Ort::Env env(ORT_LOGGING_LEVEL_FATAL, "c63_release_check");
        env.DisableTelemetryEvents();
        auto options = cpu_options(true);
        Generation scope;
        for (size_t cycle = 0; cycle < closed_pss.size(); ++cycle) {
            {
                Ort::Session session(env, model, options);
                validate_schema(session);
                run(session, kFixtures[9], scope, kDeadline, false);
                ready_pss[cycle] = pss_kib();
            }
            closed_pss[cycle] = pss_kib();
        }
    }
    std::cout << "{\"pss_before_kib\":";
    print_memory(baseline);
    std::cout << ",\"session_cycles\":[";
    for (size_t cycle = 0; cycle < closed_pss.size(); ++cycle) {
        if (cycle != 0) std::cout << ',';
        std::cout << "{\"after_render_kib\":";
        print_memory(ready_pss[cycle]);
        std::cout << ",\"after_session_close_kib\":";
        print_memory(closed_pss[cycle]);
        std::cout << '}';
    }
    std::cout << "],\"pss_after_ort_release_kib\":";
    print_memory(pss_kib());
    std::cout << "}\n";
}

static void bench(const char* lib, const char* model, unsigned repeats, bool arena) {
    const auto base_pss = pss_kib();
    std::vector<double> latencies, rtfs;
    double startup, first, cancellation, render_after_cancel;
    long peak;
    size_t sample_count = 0;
    {
        PssMonitor memory;
        auto start = Clock::now();
        Runtime runtime(lib);
        Ort::Env env(ORT_LOGGING_LEVEL_FATAL, "c63_offline_probe");
        env.DisableTelemetryEvents();
        auto options = cpu_options(arena);
        Ort::Session session(env, model, options);
        validate_schema(session);
        startup = ms(start);
        Generation scope;
        first = run(session, kFixtures[0], scope, kDeadline, false).render_ms;
        for (unsigned repeat = 0; repeat < repeats; ++repeat) {
            for (const auto& fixture : kFixtures) {
                const auto item = run(session, fixture, scope, kDeadline, false);
                latencies.push_back(item.render_ms);
                rtfs.push_back(item.render_ms * kSampleRate / (1000. * item.frames));
                sample_count += item.frames;
            }
        }
        const auto aborted = run(session, kFixtures[9], scope, 5ms, true);
        require(aborted.native_terminated && aborted.frames == 0, "cancelled_pcm_retained");
        cancellation = aborted.render_ms;
        render_after_cancel = run(session, kFixtures[9], scope, kDeadline, false).render_ms;
        peak = memory.stop();
    }
    const auto after = pss_kib();
    std::cout << "{\"ort\":\"1.27.0\",\"api\":" << ORT_API_VERSION
              << ",\"arena\":" << (arena ? "true" : "false")
              << ",\"fixtures\":" << std::size(kFixtures) << ",\"warm_n\":" << latencies.size()
              << ",\"pcm_samples_validated\":" << sample_count
              << ",\"startup_ms\":" << startup << ",\"first_ms\":" << first << ",\"warm_ms\":";
    print_quantiles(latencies);
    std::cout << ",\"rtf\":";
    print_quantiles(rtfs);
    std::cout << ",\"pss_before_kib\":";
    print_memory(base_pss);
    std::cout << ",\"peak_sampled_pss_kib\":";
    print_memory(peak);
    std::cout << ",\"pss_after_release_kib\":";
    print_memory(after);
    std::cout << ",\"native_cancel_ms_from_run_start\":" << cancellation
              << ",\"frames_published_after_cancel\":0,\"fresh_render_after_cancel_ms\":"
              << render_after_cancel << "}\n";
}

int main(int argc, char** argv) {
    try {
        if (argc == 2 && std::string(argv[1]) == "--self-test") {
            self_test();
            return 0;
        }
        if (argc == 4 && std::string(argv[1]) == "--release-check") {
            require(argv[2][0] == '/', "absolute_runtime_path_required");
            check_release(argv[2], argv[3]);
            return 0;
        }
        require(argc == 5, "usage: probe ABS_ORT_LIB MODEL REPEATS arena|no-arena");
        const std::string repetitions(argv[3]);
        const std::string arena(argv[4]);
        require(repetitions.size() == 1 && repetitions[0] >= '1' && repetitions[0] <= '5', "repeat_limit");
        require(arena == "arena" || arena == "no-arena", "invalid_arena_option");
        require(argv[1][0] == '/', "absolute_runtime_path_required");
        bench(argv[1], argv[2], repetitions[0] - '0', arena == "arena");
        return 0;
    } catch (const Ort::Exception&) {
        std::cerr << "ORT error outside accepted cancellation\n";
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
    }
    return 1;
}
