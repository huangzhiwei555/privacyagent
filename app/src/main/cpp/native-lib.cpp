#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <mutex>

#include "llama.h"

#define TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static llama_model * g_model = nullptr;
static llama_context * g_ctx = nullptr;
static std::mutex g_mutex;
static std::string g_last_error;
static bool g_backend_ready = false;

static void set_error(const char * msg) {
    g_last_error = msg ? msg : "unknown native error";
    LOGE("%s", g_last_error.c_str());
}

static void release_locked() {
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_privacy_agent_llama_LlamaInference_nativeLoadModel(
        JNIEnv * env, jobject, jstring jpath, jint nCtx, jint nThreads) {

    std::lock_guard<std::mutex> lock(g_mutex);
    g_last_error.clear();

    if (!g_backend_ready) {
        llama_backend_init();
        g_backend_ready = true;
        LOGI("llama backend initialized");
    }

    release_locked();

    const char * path_cstr = env->GetStringUTFChars(jpath, nullptr);
    std::string path(path_cstr ? path_cstr : "");
    env->ReleaseStringUTFChars(jpath, path_cstr);

    if (path.empty()) {
        set_error("empty model path");
        return 0;
    }

    LOGI("loading model path=%s ctx=%d threads=%d", path.c_str(), nCtx, nThreads);

    llama_model_params mparams = llama_model_default_params();
    mparams.use_mmap = true;
    mparams.use_mlock = false;

    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) {
        set_error("llama_model_load_from_file returned null");
        return 0;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = nCtx;
    cparams.n_batch = nCtx;
    cparams.n_ubatch = nCtx > 256 ? 256 : nCtx;
    cparams.n_threads = nThreads;
    cparams.n_threads_batch = nThreads;
    cparams.no_perf = true;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        set_error("llama_init_from_model returned null");
        llama_model_free(g_model);
        g_model = nullptr;
        return 0;
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    LOGI(
            "model loaded vocab=%d actual_ctx=%u actual_batch=%u actual_ubatch=%u",
            llama_vocab_n_tokens(vocab),
            llama_n_ctx(g_ctx),
            llama_n_batch(g_ctx),
            llama_n_ubatch(g_ctx)
    );
    return reinterpret_cast<jlong>(g_model);
}

JNIEXPORT jstring JNICALL
Java_com_privacy_agent_llama_LlamaInference_nativeGenerate(
        JNIEnv * env, jobject, jstring jprompt, jint maxTokens, jfloat temperature) {

    std::lock_guard<std::mutex> lock(g_mutex);
    g_last_error.clear();

    if (!g_model || !g_ctx) {
        set_error("generate called before model load");
        return env->NewStringUTF("[ERROR] model not loaded");
    }

    const char * prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt(prompt_cstr ? prompt_cstr : "");
    env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    int n_prompt_max = static_cast<int>(prompt.size()) + 32;
    std::vector<llama_token> tokens(n_prompt_max);
    int n_tokens = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            n_prompt_max,
            true,
            true
    );
    if (n_tokens < 0) {
        tokens.resize(-n_tokens);
        n_tokens = llama_tokenize(
                vocab,
                prompt.c_str(),
                static_cast<int32_t>(prompt.size()),
                tokens.data(),
                static_cast<int32_t>(tokens.size()),
                true,
                true
        );
    }
    if (n_tokens <= 0) {
        set_error("tokenize failed");
        return env->NewStringUTF("[ERROR] tokenize failed");
    }
    tokens.resize(n_tokens);
    LOGI("generate prompt_chars=%zu prompt_tokens=%d max_tokens=%d", prompt.size(), n_tokens, maxTokens);

    if (static_cast<uint32_t>(n_tokens + maxTokens) > llama_n_ctx(g_ctx)) {
        set_error("prompt plus output exceeds context");
        return env->NewStringUTF("[ERROR] prompt too long for context");
    }

    llama_memory_clear(llama_get_memory(g_ctx), true);

    llama_batch batch = llama_batch_init(n_tokens, 0, 1);
    for (int i = 0; i < n_tokens; i++) {
        batch.token[i] = tokens[i];
        batch.pos[i] = i;
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = false;
    }
    batch.logits[n_tokens - 1] = true;
    batch.n_tokens = n_tokens;

    if (llama_decode(g_ctx, batch) != 0) {
        llama_batch_free(batch);
        set_error("prompt decode failed");
        return env->NewStringUTF("[ERROR] prompt decode failed");
    }
    llama_batch_free(batch);

    llama_sampler * sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature > 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(0));
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    }

    std::string result;
    int n_cur = n_tokens;
    for (int i = 0; i < maxTokens; i++) {
        llama_token new_token = llama_sampler_sample(sampler, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, new_token)) {
            break;
        }

        char buf[512];
        int len = llama_token_to_piece(vocab, new_token, buf, sizeof(buf), 0, true);
        if (len > 0) {
            result.append(buf, len);
        }

        llama_batch next = llama_batch_init(1, 0, 1);
        next.token[0] = new_token;
        next.pos[0] = n_cur++;
        next.n_seq_id[0] = 1;
        next.seq_id[0][0] = 0;
        next.logits[0] = true;
        next.n_tokens = 1;

        if (llama_decode(g_ctx, next) != 0) {
            llama_batch_free(next);
            set_error("decode failed during generation");
            break;
        }
        llama_batch_free(next);
    }

    llama_sampler_free(sampler);
    LOGI("generate done output_chars=%zu", result.size());
    return env->NewStringUTF(result.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_privacy_agent_llama_LlamaInference_nativeGetLastError(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT void JNICALL
Java_com_privacy_agent_llama_LlamaInference_nativeRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    LOGI("release model resources");
    release_locked();
}

} // extern "C"
