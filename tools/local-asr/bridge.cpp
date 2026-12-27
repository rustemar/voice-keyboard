#include <jni.h>
#include <whisper.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

namespace {
// WhisperEngine serializes model access. Cancellation alone can arrive concurrently.
// A delayed cancellation must never cancel a newer dictation or dereference a freed model.
std::atomic<jlong> cancelled_through{0};
std::unique_ptr<whisper_context, decltype(&whisper_free)> model(nullptr, whisper_free);

bool cancelled(void * data) {
    return cancelled_through.load() >= *static_cast<const jlong *>(data);
}

class UtfChars {
    JNIEnv * env;
    jstring value;
public:
    const char * const chars;
    UtfChars(JNIEnv * env, jstring value) :
        env(env), value(value), chars(env->GetStringUTFChars(value, nullptr)) {}
    ~UtfChars() {
        if (chars) env->ReleaseStringUTFChars(value, chars);
    }
};

// Only the keyboard's checked PCM16 mono WAVs reach here. Both ABIs are little-endian.
// Read directly to native memory to avoid a second full recording in the JVM heap.
bool read_pcm(const char * path, int header_size, std::vector<float> & samples, jlong request) {
    std::ifstream input(path, std::ios::binary);
    if (!input.seekg(header_size)) return false;
    int16_t block[4096];
    for (size_t pos = 0; pos < samples.size();) {
        const size_t count = std::min(std::size(block), samples.size() - pos);
        if (cancelled(&request) || !input.read(reinterpret_cast<char *>(block), count * sizeof(int16_t))) {
            return false;
        }
        for (size_t i = 0; i < count; ++i) samples[pos++] = block[i] / 32768.0f;
    }
    return input.peek() == std::ifstream::traits_type::eof();
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_tyraen_voicekeyboard_local_WhisperEngine_nativeLoad(JNIEnv * env, jobject, jstring path) {
    try {
        UtfChars file(env, path);
        if (!file.chars) return JNI_FALSE;
        whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        auto params = whisper_context_default_params();
        params.use_gpu = false;
        model.reset(whisper_init_from_file_with_params_no_state(file.chars, params));
        return model != nullptr;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_tyraen_voicekeyboard_local_WhisperEngine_nativeRelease(JNIEnv *, jobject) {
    model.reset();
}

extern "C" JNIEXPORT void JNICALL
Java_com_tyraen_voicekeyboard_local_WhisperEngine_nativeCancel(JNIEnv *, jobject, jlong request) {
    jlong previous = cancelled_through.load();
    while (previous < request && !cancelled_through.compare_exchange_weak(previous, request)) {}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_tyraen_voicekeyboard_local_WhisperEngine_nativeDecode(
    JNIEnv * env, jobject, jlong request, jstring path, jint header_size, jint count, jstring language, jint threads
) {
    try {
        if (!model || cancelled(&request) || count <= 0) return nullptr;
        UtfChars file(env, path);
        if (!file.chars) return nullptr;
        UtfChars lang(env, language);
        if (!lang.chars) return nullptr;
        if (std::strcmp(lang.chars, "auto") != 0 && whisper_lang_id(lang.chars) < 0) {
            env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Unsupported language");
            return nullptr;
        }

        std::vector<float> samples(count);
        if (!read_pcm(file.chars, header_size, samples, request)) return nullptr;
        // Only the weights are reusable. Audio, segments and decoder history die with this call.
        std::unique_ptr<whisper_state, decltype(&whisper_free_state)> state(
            whisper_init_state(model.get()), whisper_free_state);
        if (!state || cancelled(&request)) return nullptr;

        auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
        params.n_threads = threads;
        params.language = lang.chars;
        params.translate = false;
        params.no_context = true;
        params.print_realtime = false;
        params.print_progress = false;
        params.print_timestamps = false;
        params.print_special = false;
        params.greedy.best_of = 1;
        params.temperature_inc = 0.0f;
        params.abort_callback = cancelled;
        params.abort_callback_user_data = &request;
        if (whisper_full_with_state(model.get(), state.get(), params, samples.data(), count) != 0 ||
            cancelled(&request)) return nullptr;

        std::string text;
        const int n = whisper_full_n_segments_from_state(state.get());
        for (int i = 0; i < n; ++i) {
            text += whisper_full_get_segment_text_from_state(state.get(), i);
        }
        // Whisper returns standard UTF-8. JNI NewStringUTF expects modified UTF-8.
        const auto size = static_cast<jsize>(text.size());
        jbyteArray output = env->NewByteArray(size);
        if (output && size > 0) {
            env->SetByteArrayRegion(output, 0, size, reinterpret_cast<const jbyte *>(text.data()));
        }
        return output;
    } catch (...) {
        return nullptr;
    }
}
