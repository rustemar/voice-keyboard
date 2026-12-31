#include <jni.h>
#include <tinyasr.h>
#include "tinylid.h"
#include <zlib.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {
// Cancellation handlers may run concurrently, even after a later request has started.
std::atomic<jlong> cancelled_through{0};

bool cancelled(jlong id) {
    return id <= cancelled_through.load();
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

// TinyCatalog pins the length of each decompressed model. Never allocate from the
// untrusted gzip trailer or keep a second copy after loading the weights.
tinyasr_models * load_model(jlong id, const char * path, jint expanded, JNIEnv * env, jbyteArray asset) {
    if (expanded <= 0 || expanded > 48 * 1024 * 1024) return nullptr;
    std::unique_ptr<gzFile_s, decltype(&gzclose)> input(gzopen(path, "rb"), gzclose);
    if (!input) return nullptr;
    std::vector<uint8_t> asr(expanded);
    for (size_t pos = 0; pos < asr.size();) {
        if (cancelled(id)) return nullptr;
        const int n = gzread(input.get(), asr.data() + pos, std::min<size_t>(1 << 20, asr.size() - pos));
        if (n <= 0) return nullptr;
        pos += n;
    }
    uint8_t extra;
    if (gzread(input.get(), &extra, 1) != 0 || !gzeof(input.get()) ||
        gzclose(input.release()) != Z_OK || cancelled(id)) return nullptr;
    std::vector<uint8_t> vad(env->GetArrayLength(asset));
    env->GetByteArrayRegion(asset, 0, vad.size(), reinterpret_cast<jbyte *>(vad.data()));
    if (env->ExceptionCheck()) return nullptr;
    return tinyasr_load(asr.data(), asr.size(), vad.data(), vad.size(), nullptr, 0);
}

// Copy each UTF-8 word array before the library reuses its buffer. Keep punctuation
// and spacing information intact for Android's JSON reader.
bool drain(tinyasr_file * session, jlong id, std::string & result) {
    while (!cancelled(id)) {
        const char * piece = tinyasr_file_next(session);
        if (!piece) return true;
        if (result.size() > 1) result.push_back(',');
        result.append(piece);
    }
    return false;
}
} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativeCancel(JNIEnv *, jobject, jlong id) {
    jlong previous = cancelled_through.load();
    while (previous < id && !cancelled_through.compare_exchange_weak(previous, id)) {}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativeDecodeRange(
    JNIEnv * env, jobject, jlong id, jstring model_path, jint expanded, jbyteArray asset, jstring audio_path,
    jint header_size, jint total, jint start, jint count, jstring language, jint threads
) {
    try {
        // Each invocation reads a half-open range in the same finalized mono PCM16 file.
        // Validate the full size even for a range that ends before EOF.
        if (cancelled(id) || header_size != 44 || total <= 0 || total > 16000 * 600 ||
            start < 0 || count <= 0 || start > total - count) return nullptr;
        const bool last = start + count == total;
        UtfChars model(env, model_path);
        if (!model.chars) return nullptr;
        UtfChars audio(env, audio_path);
        if (!audio.chars) return nullptr;
        UtfChars lang(env, language);
        if (!lang.chars) return nullptr;

        std::unique_ptr<FILE, decltype(&fclose)> input(fopen(audio.chars, "rb"), fclose);
        if (!input || fseek(input.get(), 0, SEEK_END) != 0 ||
            ftell(input.get()) != header_size + total * 2L ||
            fseek(input.get(), header_size + start * 2L, SEEK_SET) != 0) return nullptr;
        std::unique_ptr<tinyasr_models, decltype(&tinyasr_free)> weights(
            load_model(id, model.chars, expanded, env, asset), tinyasr_free);
        if (!weights || cancelled(id)) return nullptr;
        tinyasr_set_threads(weights.get(), threads);
        std::unique_ptr<tinyasr_file, decltype(&tinyasr_file_free)> session(
            tinyasr_file_new(weights.get(), lang.chars, 4, nullptr, 0), tinyasr_file_free);
        if (!session) return nullptr;

        // Android ARM64 and x86_64 are little-endian. Feed checked mono PCM16 in
        // small blocks, draining each completed phrase to bound the sliding window.
        int16_t block[4096];
        float pcm[4096];
        std::string result("[");
        while (count > 0) {
            const size_t n = std::min<int>(count, std::size(block));
            if (cancelled(id) || fread(block, sizeof(int16_t), n, input.get()) != n) return nullptr;
            for (size_t i = 0; i < n; ++i) pcm[i] = block[i] / 32768.0f;
            tinyasr_file_push(session.get(), pcm, n);
            if (!drain(session.get(), id, result)) return nullptr;
            count -= n;
        }
        if ((last && fgetc(input.get()) != EOF) || ferror(input.get())) return nullptr;
        tinyasr_file_finish(session.get());
        if (!drain(session.get(), id, result) || cancelled(id)) return nullptr;
        result.push_back(']');

        const auto size = static_cast<jsize>(result.size());
        jbyteArray output = env->NewByteArray(size);
        if (output) env->SetByteArrayRegion(output, 0, size, reinterpret_cast<const jbyte *>(result.data()));
        return output;
    } catch (...) {
        return nullptr;
    }
}

// Inspect a bounded prefix independently. Never seek the ASR reader past the opening words.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativeDetect(
    JNIEnv * env, jobject, jbyteArray asset, jbyteArray vad, jbyteArray samples,
    jobjectArray candidates, jint threads
) {
    try {
        const auto size = env->GetArrayLength(samples);
        if (size <= 0 || size % 2 || size > 16000 * 2 * 12) return nullptr;
        std::vector<uint8_t> weights(env->GetArrayLength(asset));
        env->GetByteArrayRegion(asset, 0, weights.size(), reinterpret_cast<jbyte *>(weights.data()));
        if (env->ExceptionCheck()) return nullptr;
        std::unique_ptr<TinylidModel, decltype(&tinylid_free)> model(
            tinylid_load(weights.data(), weights.size()), tinylid_free);
        if (!model) return nullptr;
        std::vector<uint8_t> detector(env->GetArrayLength(vad));
        env->GetByteArrayRegion(vad, 0, detector.size(), reinterpret_cast<jbyte *>(detector.data()));
        if (env->ExceptionCheck() || tinylid_set_vad(model.get(), detector.data(), detector.size())) return nullptr;
        tinylid_set_threads(model.get(), threads);
        std::vector<int16_t> block(size / 2);
        env->GetByteArrayRegion(samples, 0, size, reinterpret_cast<jbyte *>(block.data()));
        if (env->ExceptionCheck()) return nullptr;
        std::vector<float> pcm(block.size());
        for (size_t i = 0; i < block.size(); ++i) pcm[i] = block[i] / 32768.0f;
        // tinylid_detect transfers the probability of unlisted relatives to listed languages.
        // Keep the original scores so an unlisted language cannot force a switch that way.
        std::vector<float> speech(pcm.size());
        const auto n = tinylid_speech(model.get(), pcm.data(), pcm.size(), speech.data());
        if (n == 0) return env->NewFloatArray(0); // No speech yet. Distinguish this from a detector failure.
        if (n < 0 || static_cast<size_t>(n) > speech.size()) return nullptr;
        std::vector<float> scores(tinylid_num_languages(model.get()));
        if (scores.empty() || tinylid_predict_parallel(model.get(), speech.data(), n, 16000, 0,
                                                        scores.data()) != 0) return nullptr;
        const auto count = env->GetArrayLength(candidates);
        std::vector<float> selected(count);
        for (jsize i = 0; i < count; ++i) {
            auto candidate = static_cast<jstring>(env->GetObjectArrayElement(candidates, i));
            if (!candidate) return nullptr;
            {
                UtfChars code(env, candidate);
                if (!code.chars) return nullptr;
                for (uint32_t j = 0; j < scores.size(); ++j) {
                    if (std::strcmp(tinylid_language(model.get(), j), code.chars) == 0) {
                        selected[i] = scores[j];
                        break;
                    }
                }
            }
            env->DeleteLocalRef(candidate);
        }
        auto output = env->NewFloatArray(count);
        if (output) env->SetFloatArrayRegion(output, 0, count, selected.data());
        return output;
    } catch (...) {
        return nullptr;
    }
}

// Every call is serialized by LocalRecognition. The session borrows its model.
extern "C" void vk_session_stop_preview(tinyasr_session *);

namespace {
struct Live {
    std::unique_ptr<tinyasr_models, decltype(&tinyasr_free)> weights{nullptr, tinyasr_free};
    std::unique_ptr<tinyasr_session, decltype(&tinyasr_session_free)> session{nullptr, tinyasr_session_free};
};
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativeOpen(
    JNIEnv * env, jobject, jlong id, jstring path, jint expanded, jbyteArray asset, jstring language, jint threads
) {
    try {
        UtfChars model(env, path);
        if (!model.chars) return 0;
        UtfChars lang(env, language);
        if (!lang.chars) return 0;
        auto live = std::make_unique<Live>();
        live->weights.reset(load_model(id, model.chars, expanded, env, asset));
        if (!live->weights) return 0;
        tinyasr_set_threads(live->weights.get(), threads);
        live->session.reset(tinyasr_session_new(live->weights.get(), lang.chars, nullptr, 4, 0, nullptr, 0));
        return live->session ? reinterpret_cast<jlong>(live.release()) : 0;
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativePush(
    JNIEnv * env, jobject, jlong handle, jbyteArray bytes, jint count, jboolean preview
) {
    auto * live = reinterpret_cast<Live *>(handle);
    if (!live || count < 0 || count > 4096) return nullptr;
    auto * session = live->session.get();
    if (!preview) vk_session_stop_preview(session);
    const char * events;
    if (count > 0) {
        if (!bytes || env->GetArrayLength(bytes) < count * 2) return nullptr;
        int16_t block[4096];
        env->GetByteArrayRegion(bytes, 0, count * 2, reinterpret_cast<jbyte *>(block));
        if (env->ExceptionCheck()) return nullptr;
        float pcm[4096];
        for (int i = 0; i < count; ++i) pcm[i] = block[i] / 32768.0f;
        events = tinyasr_session_push(session, pcm, count);
    } else {
        events = tinyasr_session_finish(session);
    }
    if (!events) return nullptr;
    const auto length = static_cast<jsize>(strlen(events));
    jbyteArray result = env->NewByteArray(length);
    if (result) env->SetByteArrayRegion(result, 0, length, reinterpret_cast<const jbyte *>(events));
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativeClose(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Live *>(handle);
}
