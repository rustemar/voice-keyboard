#include <jni.h>
#include <tinyasr.h>
#include <zlib.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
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
Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_nativeDecode(
    JNIEnv * env, jobject, jlong id, jstring model_path, jint expanded, jbyteArray asset, jstring audio_path,
    jint header_size, jint count, jstring language, jint threads
) {
    try {
        if (cancelled(id) || count <= 0) return nullptr;
        UtfChars model(env, model_path);
        if (!model.chars) return nullptr;
        UtfChars audio(env, audio_path);
        if (!audio.chars) return nullptr;
        UtfChars lang(env, language);
        if (!lang.chars) return nullptr;

        std::unique_ptr<FILE, decltype(&fclose)> input(fopen(audio.chars, "rb"), fclose);
        if (!input || fseek(input.get(), header_size, SEEK_SET) != 0) return nullptr;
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
        if (fgetc(input.get()) != EOF || ferror(input.get())) return nullptr;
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
