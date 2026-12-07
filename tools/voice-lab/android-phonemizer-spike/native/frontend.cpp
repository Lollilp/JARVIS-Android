#include <jni.h>
#include <espeak-ng/speak_lib.h>
#include <string>
#include <vector>

// Same public eSpeak API and terminator categories as Piper 1.8.0 espeakbridge.c.
static constexpr int kMask = 0xfffff;
static constexpr int kSentence = 0x80000;
static std::string read_bytes(JNIEnv* env, jbyteArray data) {
    std::string text(env->GetArrayLength(data), '\0');
    env->GetByteArrayRegion(data, 0, text.size(), reinterpret_cast<jbyte*>(text.data()));
    return text;
}

static void failure(JNIEnv* env, const char* code) {
    env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), code);
}

extern "C" JNIEXPORT jint JNICALL Java_io_jarvis_c63phonemizer_Frontend_init(
        JNIEnv* env, jclass, jbyteArray bytes) {
    const auto directory = read_bytes(env, bytes);
    return espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, directory.c_str(), 0);
}

extern "C" JNIEXPORT void JNICALL Java_io_jarvis_c63phonemizer_Frontend_close(JNIEnv*, jclass) {
    espeak_Terminate();
}

extern "C" JNIEXPORT jobjectArray JNICALL Java_io_jarvis_c63phonemizer_Frontend_clauses(
        JNIEnv* env, jclass, jbyteArray bytes) {
    auto text = read_bytes(env, bytes);
    if (text.size() > 1024 || espeak_SetVoiceByName("ru") != EE_OK) {
        failure(env, "voice_or_input_limit");
        return nullptr;
    }
    const void* next = text.c_str();
    std::vector<std::string> parts;
    while (next) {
        int terminal = 0;
        auto* phones = espeak_TextToPhonemesWithTerminator(&next, espeakCHARS_AUTO, espeakPHONEMES_IPA, &terminal);
        if (!phones || parts.size() >= 96) {
            failure(env, "clause_failure_or_limit");
            return nullptr;
        }
        parts.emplace_back(phones);
        switch (terminal & kMask) {
            case 0x80000 | 40: parts.emplace_back("."); break;
            case 0x82000 | 40: parts.emplace_back("?"); break;
            case 0x83000 | 45: parts.emplace_back("!"); break;
            case 0x41000 | 20: parts.emplace_back(","); break;
            case 0x40000 | 30: parts.emplace_back(":"); break;
            case 0x41000 | 30: parts.emplace_back(";"); break;
            default: parts.emplace_back(""); break;
        }
        parts.emplace_back(1, (terminal & kSentence) ? '\1' : '\0');
    }
    auto result = env->NewObjectArray(parts.size(), env->FindClass("[B"), nullptr);
    if (!result) return nullptr;
    for (size_t i = 0; i < parts.size(); i++) {
        auto bytes_out = env->NewByteArray(parts[i].size());
        if (!bytes_out) return nullptr;
        env->SetByteArrayRegion(bytes_out, 0, parts[i].size(), reinterpret_cast<const jbyte*>(parts[i].data()));
        env->SetObjectArrayElement(result, i, bytes_out);
        env->DeleteLocalRef(bytes_out);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}
