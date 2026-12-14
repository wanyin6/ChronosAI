#include <jni.h>
#include <llama.h>
#include <algorithm>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {
// Callbacks run synchronously on the Java caller thread. No JNIEnv or local
// references are retained by the cached model after load returns.
struct Events {
    JNIEnv *env;
    jobject target;
    jmethodID progress, piece;
    Events(JNIEnv *e, jobject obj): env(e), target(obj) {
        auto cls = e->GetObjectClass(obj);
        progress = e->GetMethodID(cls, "progress", "(II)Z");
        piece = e->GetMethodID(cls, "piece", "([B)Z");
    }
    bool update(int phase, int percent) {
        if (env->ExceptionCheck()) return false;
        bool ok = env->CallBooleanMethod(target, progress, phase, percent);
        return ok && !env->ExceptionCheck();
    }
    bool emit(const char *data, int size) {
        auto bytes = env->NewByteArray(size);
        if (!bytes) return false;
        env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte *>(data));
        bool ok = !env->ExceptionCheck() && env->CallBooleanMethod(target, piece, bytes);
        env->DeleteLocalRef(bytes);
        return ok && !env->ExceptionCheck();
    }
};
std::string bytes(JNIEnv *env, jbyteArray src) {
    std::string s(env->GetArrayLength(src), '\0');
    env->GetByteArrayRegion(src, 0, s.size(), reinterpret_cast<jbyte *>(s.data()));
    return s;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_chronos_ai_ai_local_NativeLlama_load(JNIEnv *env, jobject, jbyteArray path, jobject listener) {
    try {
        static std::once_flag init;
        std::call_once(init, [] { llama_backend_init(); });
        Events events(env, listener);
        auto params = llama_model_default_params();
        params.n_gpu_layers = 0;
        params.progress_callback_user_data = &events;
        params.progress_callback = [](float p, void *data) {
            return static_cast<Events *>(data)->update(0, int(p * 100));
        };
        return reinterpret_cast<jlong>(llama_model_load_from_file(bytes(env, path).c_str(), params));
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_chronos_ai_ai_local_NativeLlama_free(JNIEnv *, jobject, jlong handle) {
    llama_model_free(reinterpret_cast<llama_model *>(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_chronos_ai_ai_local_NativeLlama_generate(JNIEnv *env, jobject, jlong handle, jbyteArray input,
                                                 jint limit, jint threads, jobject listener) {
    try {
        Events events(env, listener);
        auto model = reinterpret_cast<llama_model *>(handle);
        const auto vocab = llama_model_get_vocab(model);
        auto prompt = bytes(env, input);
        constexpr int capacity = 4096, batchSize = 128;
        std::vector<llama_token> tokens(capacity);
        int count = llama_tokenize(vocab, prompt.data(), prompt.size(), tokens.data(), capacity, true, true);
        if (count <= 0 || count + limit > capacity) return 1;
        auto params = llama_context_default_params();
        params.n_ctx = count + limit;
        params.n_batch = params.n_ubatch = batchSize;
        params.n_threads = params.n_threads_batch = threads;
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model, params), llama_free);
        if (!ctx) return 2;
        for (int i = 0; i < count;) {
            if (!events.update(1, i * 100 / count)) return 3;
            int n = std::min(batchSize, count - i);
            if (llama_decode(ctx.get(), llama_batch_get_one(tokens.data() + i, n)) != 0) return 2;
            i += n;
        }
        if (!events.update(1, 100)) return 3;
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
        std::vector<char> buf(256);
        for (int i = 0; i < limit; ++i) {
            if (!events.update(2, i)) return 3;
            auto token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) return 0;
            int n = llama_token_to_piece(vocab, token, buf.data(), buf.size(), 0, false);
            if (n < 0) {
                buf.resize(-n);
                n = llama_token_to_piece(vocab, token, buf.data(), buf.size(), 0, false);
            }
            if (n < 0) return 2;
            if (!events.emit(buf.data(), n)) return 3;
            if (i + 1 < limit && llama_decode(ctx.get(), llama_batch_get_one(&token, 1)) != 0) return 2;
        }
        return 4;
    } catch (...) { return 2; }
}
