// Host-only binary pipe for synthetic PCM. Build against whisper.cpp v1.8.3.
#include "whisper.h"
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <vector>

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    auto context_params = whisper_context_default_params();
    context_params.use_gpu = false;
    auto *context = whisper_init_from_file_with_params(argv[1], context_params);
    if (!context) return 3;
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = 1;
    params.language = "ru";
    params.no_context = true;
    params.no_timestamps = true;
    params.single_segment = true;
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.temperature_inc = 0.0f;
    params.max_tokens = 32;
    std::puts("READY");
    std::fflush(stdout);
    int status = 0;
    uint32_t size;
    // Pipe records are little-endian on Linux ARM64/x86_64.
    while (std::fread(&size, sizeof(size), 1, stdin) == 1) {
        if (size == 0 || size > 16000 * 9) { status = 4; break; }
        std::vector<float> samples(size);
        if (std::fread(samples.data(), sizeof(float), size, stdin) != size ||
            whisper_full(context, params, samples.data(), static_cast<int>(size)) != 0) {
            status = 5;
            break;
        }
        for (int i = 0; i < whisper_full_n_segments(context); i++) {
            const char *text = whisper_full_get_segment_text(context, i);
            for (; *text; ++text) std::putchar(*text == '\r' || *text == '\n' ? ' ' : *text);
        }
        std::putchar('\n');
        std::fflush(stdout);
    }
    whisper_free(context);
    return status;
}
