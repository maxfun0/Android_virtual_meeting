#include <jni.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <atomic>
#include <deque>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <vector>
#include <android/log.h>
#include <aaudio/AAudio.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include "shadowhook.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "VCAM_NATIVE", __VA_ARGS__)

// ==================== Common JNI PCM Pull & Logging ====================

struct AudioStreamCfg {
    int32_t sample_rate = 16000;
    int32_t channel_count = 1;
    int32_t format = 1; // 1 = PCM_I16, 2 = PCM_FLOAT
};

static JavaVM *g_jvm = nullptr;
static std::mutex g_jni_mtx;
static jclass g_injector_cls = nullptr;
static jmethodID g_pull_mid = nullptr;
static jmethodID g_log_mid = nullptr;
static std::vector<jbyteArray> g_retired_refs;
static pthread_key_t g_tls_key;
static std::atomic<bool> g_hooks_installed{false};
static std::atomic<bool> g_mic_active{false};

struct ThreadCache {
    jbyteArray buf = nullptr;
    int capacity = 0;
};

static void tls_destructor(void *ptr) {
    if (!ptr) return;
    auto *cache = static_cast<ThreadCache *>(ptr);
    if (g_jvm && cache->buf) {
        JNIEnv *env = nullptr;
        // Only delete directly if thread is still attached; never call DetachCurrentThread()
        // inside a pthread TLS destructor. If ART already detached this thread, queue the
        // GlobalRef for cleanup on the next active JNI call so it never leaks.
        if (g_jvm->GetEnv((void **)&env, JNI_VERSION_1_6) == JNI_OK && env) {
            env->DeleteGlobalRef(cache->buf);
        } else {
            std::lock_guard<std::mutex> lock(g_jni_mtx);
            g_retired_refs.push_back(cache->buf);
        }
    }
    delete cache;
}

static void drain_retired_refs(JNIEnv *env) {
    if (!env) return;
    std::vector<jbyteArray> to_free;
    {
        std::lock_guard<std::mutex> lock(g_jni_mtx);
        if (!g_retired_refs.empty()) {
            to_free.swap(g_retired_refs);
        }
    }
    for (jbyteArray ref : to_free) {
        if (ref) env->DeleteGlobalRef(ref);
    }
}

static JNIEnv *get_jni_env() {
    if (!g_jvm) return nullptr;
    JNIEnv *env = nullptr;
    if (g_jvm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if (g_jvm->AttachCurrentThreadAsDaemon(&env, nullptr) != JNI_OK) return nullptr;
    }
    return env;
}

static void log_both(const char *fmt, ...) {
    char msg[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(msg, sizeof(msg), fmt, ap);
    va_end(ap);
    LOGI("%s", msg);

    jclass cls = nullptr;
    jmethodID log_mid = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_jni_mtx);
        cls = g_injector_cls;
        log_mid = g_log_mid;
    }
    if (!cls || !log_mid) return;
    JNIEnv *env = get_jni_env();
    if (!env) return;
    drain_retired_refs(env);
    jstring jmsg = env->NewStringUTF(msg);
    if (jmsg) {
        env->CallStaticVoidMethod(cls, log_mid, jmsg);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(jmsg);
    }
}

static bool fill_virtual_pcm(void *target_buf, int32_t num_frames, const AudioStreamCfg &cfg, int32_t source) {
    // Fast-path atomic gate: zero JNI crossings and zero thread attaches when mic injection is OFF
    if (!g_mic_active.load(std::memory_order_acquire)) return false;

    jclass cls = nullptr;
    jmethodID mid = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_jni_mtx);
        cls = g_injector_cls;
        mid = g_pull_mid;
    }
    if (!target_buf || num_frames <= 0 || num_frames > 48000 || !cls || !mid) return false;
    if (cfg.channel_count <= 0 || cfg.channel_count > 8) return false;

    int bytes_per_sample = (cfg.format == 2) ? 4 : 2;
    int total_bytes = num_frames * cfg.channel_count * bytes_per_sample;
    if (total_bytes <= 0 || total_bytes > 1024 * 1024) return false;

    JNIEnv *env = get_jni_env();
    if (!env) return false;
    drain_retired_refs(env);

    auto *cache = static_cast<ThreadCache *>(pthread_getspecific(g_tls_key));
    if (!cache) {
        cache = new ThreadCache();
        pthread_setspecific(g_tls_key, cache);
    }
    if (cache->capacity < total_bytes) {
        if (cache->buf) env->DeleteGlobalRef(cache->buf);
        jbyteArray local = env->NewByteArray(total_bytes);
        if (!local) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return false;
        }
        cache->buf = (jbyteArray)env->NewGlobalRef(local);
        env->DeleteLocalRef(local);
        cache->capacity = total_bytes;
    }

    jboolean ok = env->CallStaticBooleanMethod(
        cls, mid, cache->buf, total_bytes,
        cfg.sample_rate, cfg.channel_count, cfg.format, source
    );
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    if (ok) {
        env->GetByteArrayRegion(cache->buf, 0, total_bytes, reinterpret_cast<jbyte *>(target_buf));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        return true;
    }
    return false;
}

// ==================== 1. AAudio Hooks (libaaudio.so) ====================

typedef int32_t (*pfn_AAudioStream_getSampleRate)(AAudioStream *);
typedef int32_t (*pfn_AAudioStream_getChannelCount)(AAudioStream *);
typedef aaudio_format_t (*pfn_AAudioStream_getFormat)(AAudioStream *);
typedef aaudio_direction_t (*pfn_AAudioStream_getDirection)(AAudioStream *);

static pfn_AAudioStream_getSampleRate fn_getSampleRate = nullptr;
static pfn_AAudioStream_getChannelCount fn_getChannelCount = nullptr;
static pfn_AAudioStream_getFormat fn_getFormat = nullptr;
static pfn_AAudioStream_getDirection fn_getDirection = nullptr;

struct AAudioBuilderCb {
    AAudioStream_dataCallback orig_cb = nullptr;
    void *orig_user_data = nullptr;
};

struct AAudioStreamState {
    AudioStreamCfg cfg;
    bool is_input = false;
    AAudioStream_dataCallback orig_cb = nullptr;
    void *orig_user_data = nullptr;
};

static std::mutex g_aaudio_mtx;
static std::unordered_map<AAudioStreamBuilder *, AAudioBuilderCb> g_aaudio_builders;
static std::unordered_map<AAudioStream *, AAudioStreamState> g_aaudio_streams;

static void resolve_aaudio_getters() {
    if (fn_getSampleRate) return;
    void *handle = dlopen("libaaudio.so", RTLD_NOW);
    if (handle) {
        fn_getSampleRate = (pfn_AAudioStream_getSampleRate)dlsym(handle, "AAudioStream_getSampleRate");
        fn_getChannelCount = (pfn_AAudioStream_getChannelCount)dlsym(handle, "AAudioStream_getChannelCount");
        fn_getFormat = (pfn_AAudioStream_getFormat)dlsym(handle, "AAudioStream_getFormat");
        fn_getDirection = (pfn_AAudioStream_getDirection)dlsym(handle, "AAudioStream_getDirection");
    }
}

static aaudio_data_callback_result_t proxy_aaudio_data_callback(
    AAudioStream *stream, void *userData, void *audioData, int32_t numFrames) {
    AAudioStreamState state;
    bool inject = false;
    {
        std::lock_guard<std::mutex> lock(g_aaudio_mtx);
        auto it = g_aaudio_streams.find(stream);
        if (it != g_aaudio_streams.end()) {
            state = it->second;
            inject = state.is_input;
        } else if (fn_getSampleRate && fn_getChannelCount && fn_getFormat && fn_getDirection) {
            auto bit = g_aaudio_builders.find(reinterpret_cast<AAudioStreamBuilder *>(userData));
            if (bit != g_aaudio_builders.end()) {
                state.cfg.sample_rate = fn_getSampleRate(stream);
                state.cfg.channel_count = fn_getChannelCount(stream);
                state.cfg.format = (fn_getFormat(stream) == AAUDIO_FORMAT_PCM_FLOAT) ? 2 : 1;
                state.orig_cb = bit->second.orig_cb;
                state.orig_user_data = bit->second.orig_user_data;
                state.is_input = (fn_getDirection(stream) == AAUDIO_DIRECTION_INPUT);
                inject = state.is_input;
            }
        }
    }
    if (inject && audioData && numFrames > 0) {
        fill_virtual_pcm(audioData, numFrames, state.cfg, 1);
    }
    if (state.orig_cb) {
        return state.orig_cb(stream, state.orig_user_data, audioData, numFrames);
    }
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void (*orig_setDataCallback)(AAudioStreamBuilder *, AAudioStream_dataCallback, void *) = nullptr;
static void hook_setDataCallback(AAudioStreamBuilder *builder, AAudioStream_dataCallback cb, void *userData) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_setDataCallback) return;
    if (cb != nullptr) {
        {
            std::lock_guard<std::mutex> lock(g_aaudio_mtx);
            g_aaudio_builders[builder] = {cb, userData};
        }
        orig_setDataCallback(builder, proxy_aaudio_data_callback, builder);
    } else {
        {
            std::lock_guard<std::mutex> lock(g_aaudio_mtx);
            g_aaudio_builders.erase(builder);
        }
        orig_setDataCallback(builder, nullptr, userData);
    }
}

static aaudio_result_t (*orig_deleteBuilder)(AAudioStreamBuilder *) = nullptr;
static aaudio_result_t hook_deleteBuilder(AAudioStreamBuilder *builder) {
    SHADOWHOOK_STACK_SCOPE();
    {
        std::lock_guard<std::mutex> lock(g_aaudio_mtx);
        g_aaudio_builders.erase(builder);
    }
    return orig_deleteBuilder ? orig_deleteBuilder(builder) : AAUDIO_OK;
}

static aaudio_result_t (*orig_openStream)(AAudioStreamBuilder *, AAudioStream **) = nullptr;
static aaudio_result_t hook_openStream(AAudioStreamBuilder *builder, AAudioStream **stream) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_openStream) return AAUDIO_ERROR_UNAVAILABLE;
    resolve_aaudio_getters();
    aaudio_result_t res = orig_openStream(builder, stream);
    if (res == AAUDIO_OK && stream && *stream && fn_getDirection && fn_getSampleRate && fn_getChannelCount && fn_getFormat) {
        aaudio_direction_t dir = fn_getDirection(*stream);
        bool is_input = (dir == AAUDIO_DIRECTION_INPUT);
        AAudioStreamState state;
        state.is_input = is_input;
        state.cfg.sample_rate = fn_getSampleRate(*stream);
        state.cfg.channel_count = fn_getChannelCount(*stream);
        state.cfg.format = (fn_getFormat(*stream) == AAUDIO_FORMAT_PCM_FLOAT) ? 2 : 1;

        bool has_cb = false;
        {
            std::lock_guard<std::mutex> lock(g_aaudio_mtx);
            auto bit = g_aaudio_builders.find(builder);
            if (bit != g_aaudio_builders.end()) {
                state.orig_cb = bit->second.orig_cb;
                state.orig_user_data = bit->second.orig_user_data;
                has_cb = (state.orig_cb != nullptr);
            }
            // Track both INPUT streams and OUTPUT streams that registered a data callback,
            // so proxy_aaudio_data_callback ALWAYS forwards OUTPUT callbacks intact.
            if (is_input || has_cb) {
                g_aaudio_streams[*stream] = state;
            }
        }
        if (is_input) {
            log_both("AAudio INPUT opened: %dHz ch=%d fmt=%d",
                     state.cfg.sample_rate, state.cfg.channel_count, state.cfg.format);
        }
    }
    return res;
}

static aaudio_result_t (*orig_read)(AAudioStream *, void *, int32_t, int64_t) = nullptr;
static aaudio_result_t hook_read(AAudioStream *stream, void *buffer, int32_t numFrames, int64_t timeoutNanoseconds) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_read) return AAUDIO_ERROR_UNAVAILABLE;
    aaudio_result_t framesRead = orig_read(stream, buffer, numFrames, timeoutNanoseconds);
    if (framesRead > 0 && buffer) {
        AudioStreamCfg cfg;
        bool found = false;
        {
            std::lock_guard<std::mutex> lock(g_aaudio_mtx);
            auto it = g_aaudio_streams.find(stream);
            if (it != g_aaudio_streams.end() && it->second.is_input) {
                cfg = it->second.cfg;
                found = true;
            }
        }
        if (found) {
            fill_virtual_pcm(buffer, framesRead, cfg, 1);
        }
    }
    return framesRead;
}

static aaudio_result_t (*orig_close)(AAudioStream *) = nullptr;
static aaudio_result_t hook_close(AAudioStream *stream) {
    SHADOWHOOK_STACK_SCOPE();
    // Call orig_close FIRST so libaaudio stops and joins the callback thread before erasing state
    aaudio_result_t res = orig_close ? orig_close(stream) : AAUDIO_OK;
    {
        std::lock_guard<std::mutex> lock(g_aaudio_mtx);
        g_aaudio_streams.erase(stream);
    }
    return res;
}

// ==================== 2. OpenSL ES Hooks (libOpenSLES.so) ====================

struct SlesBuf {
    void *ptr = nullptr;
    SLuint32 size = 0;
    uint64_t gen = 0;
};

struct SlesQueueState {
    SLObjectItf owner = nullptr;
    AudioStreamCfg cfg;
    slAndroidSimpleBufferQueueCallback orig_cb = nullptr;
    void *orig_ctx = nullptr;
    std::mutex cb_mtx; // Serializes buffer overwrite/callback against Clear() and Destroy()
    uint64_t gen = 1;
    std::deque<SlesBuf> pending;
};

static std::mutex g_sles_mtx;
static std::unordered_map<SLObjectItf, AudioStreamCfg> g_sles_recorders;
static std::unordered_map<SLAndroidSimpleBufferQueueItf, std::shared_ptr<SlesQueueState>> g_sles_queues;

static SLInterfaceID g_iid_engine = nullptr;
static SLInterfaceID g_iid_android_sbq = nullptr;
static SLInterfaceID g_iid_bq = nullptr;

static std::atomic<bool> g_sles_obj_hooked{false};
static std::atomic<bool> g_sles_eng_hooked{false};
static std::atomic<bool> g_sles_bq_hooked{false};

static SLresult (*orig_sles_GetInterface)(SLObjectItf, const SLInterfaceID, void *) = nullptr;
static void (*orig_sles_Destroy)(SLObjectItf) = nullptr;
static SLresult (*orig_sles_CreateAudioRecorder)(
    SLEngineItf, SLObjectItf *, SLDataSource *, SLDataSink *,
    SLuint32, const SLInterfaceID *, const SLboolean *) = nullptr;
static SLresult (*orig_sles_Enqueue)(SLAndroidSimpleBufferQueueItf, const void *, SLuint32) = nullptr;
static SLresult (*orig_sles_Clear)(SLAndroidSimpleBufferQueueItf) = nullptr;
static SLresult (*orig_sles_RegisterCallback)(
    SLAndroidSimpleBufferQueueItf, slAndroidSimpleBufferQueueCallback, void *) = nullptr;

static bool is_same_iid(const SLInterfaceID a, const SLInterfaceID b) {
    if (!a || !b) return false;
    if (a == b) return true;
    return memcmp(a, b, sizeof(SLInterfaceID_)) == 0;
}

static void resolve_sles_iids() {
    if (g_iid_engine) return;
    void *handle = dlopen("libOpenSLES.so", RTLD_NOW);
    if (!handle) return;
    auto *pEng = (const SLInterfaceID *)dlsym(handle, "SL_IID_ENGINE");
    auto *pSbq = (const SLInterfaceID *)dlsym(handle, "SL_IID_ANDROIDSIMPLEBUFFERQUEUE");
    auto *pBq = (const SLInterfaceID *)dlsym(handle, "SL_IID_BUFFERQUEUE");
    if (pEng) g_iid_engine = *pEng;
    if (pSbq) g_iid_android_sbq = *pSbq;
    if (pBq) g_iid_bq = *pBq;
}

static void SLAPIENTRY proxy_sles_callback(SLAndroidSimpleBufferQueueItf caller, void * /*pContext*/) {
    std::shared_ptr<SlesQueueState> st;
    {
        std::lock_guard<std::mutex> lock(g_sles_mtx);
        auto it = g_sles_queues.find(caller);
        if (it != g_sles_queues.end()) {
            st = it->second;
        }
    }
    if (!st) return;

    slAndroidSimpleBufferQueueCallback orig_cb = nullptr;
    void *orig_ctx = nullptr;
    {
        // Hold per-queue cb_mtx ONLY while popping & writing buf.ptr so Clear()/Destroy()
        // synchronize safely, then RELEASE cb_mtx before calling orig_cb (which calls Enqueue!).
        std::lock_guard<std::mutex> cb_lock(st->cb_mtx);
        orig_cb = st->orig_cb;
        orig_ctx = st->orig_ctx;

        SlesBuf buf;
        bool has_buf = false;
        while (!st->pending.empty()) {
            SlesBuf candidate = st->pending.front();
            st->pending.pop_front();
            if (candidate.gen == st->gen && candidate.ptr != nullptr && candidate.size > 0) {
                buf = candidate;
                has_buf = true;
                break;
            }
        }

        if (has_buf) {
            int bytes_per_frame = st->cfg.channel_count * ((st->cfg.format == 2) ? 4 : 2);
            if (bytes_per_frame > 0) {
                int32_t frames = static_cast<int32_t>(buf.size / bytes_per_frame);
                fill_virtual_pcm(buf.ptr, frames, st->cfg, 2);
            }
        }
    }
    if (orig_cb) {
        orig_cb(caller, orig_ctx);
    }
}

static SLresult hook_sles_Enqueue(SLAndroidSimpleBufferQueueItf caller, const void *pBuffer, SLuint32 size) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_sles_Enqueue) return SL_RESULT_INTERNAL_ERROR;

    std::shared_ptr<SlesQueueState> st;
    {
        std::lock_guard<std::mutex> lock(g_sles_mtx);
        auto it = g_sles_queues.find(caller);
        if (it != g_sles_queues.end()) {
            st = it->second;
        }
    }

    uint64_t cur_gen = 0;
    if (st && pBuffer && size > 0) {
        std::lock_guard<std::mutex> cb_lock(st->cb_mtx);
        cur_gen = st->gen;
        // Cap pending queue defensively to prevent unbounded growth if callbacks stop
        if (st->pending.size() >= 32) {
            st->pending.pop_front();
        }
        st->pending.push_back({const_cast<void *>(pBuffer), size, cur_gen});
    }

    SLresult res = orig_sles_Enqueue(caller, pBuffer, size);
    if (st && cur_gen != 0 && res != SL_RESULT_SUCCESS) {
        std::lock_guard<std::mutex> cb_lock(st->cb_mtx);
        if (!st->pending.empty() && st->pending.back().ptr == pBuffer && st->pending.back().gen == cur_gen) {
            st->pending.pop_back();
        }
    }
    return res;
}

static SLresult hook_sles_Clear(SLAndroidSimpleBufferQueueItf caller) {
    SHADOWHOOK_STACK_SCOPE();
    std::shared_ptr<SlesQueueState> st;
    {
        std::lock_guard<std::mutex> lock(g_sles_mtx);
        auto it = g_sles_queues.find(caller);
        if (it != g_sles_queues.end()) {
            st = it->second;
        }
    }
    if (st) {
        std::lock_guard<std::mutex> cb_lock(st->cb_mtx);
        st->gen++;
        st->pending.clear();
    }
    return orig_sles_Clear ? orig_sles_Clear(caller) : SL_RESULT_SUCCESS;
}

static SLresult hook_sles_RegisterCallback(
    SLAndroidSimpleBufferQueueItf caller, slAndroidSimpleBufferQueueCallback callback, void *pContext) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_sles_RegisterCallback) return SL_RESULT_INTERNAL_ERROR;

    std::shared_ptr<SlesQueueState> st;
    {
        std::lock_guard<std::mutex> lock(g_sles_mtx);
        auto it = g_sles_queues.find(caller);
        if (it != g_sles_queues.end()) {
            st = it->second;
        }
    }
    if (st) {
        {
            std::lock_guard<std::mutex> cb_lock(st->cb_mtx);
            st->orig_cb = callback;
            st->orig_ctx = pContext;
            st->gen++;
            st->pending.clear();
        }
        if (callback != nullptr) {
            return orig_sles_RegisterCallback(caller, proxy_sles_callback, (void *)caller);
        }
    }
    return orig_sles_RegisterCallback(caller, callback, pContext);
}

static SLresult hook_sles_CreateAudioRecorder(
    SLEngineItf self, SLObjectItf *pRecorder, SLDataSource *pAudioSrc, SLDataSink *pAudioSnk,
    SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_sles_CreateAudioRecorder) return SL_RESULT_INTERNAL_ERROR;
    SLresult res = orig_sles_CreateAudioRecorder(
        self, pRecorder, pAudioSrc, pAudioSnk, numInterfaces, pInterfaceIds, pInterfaceRequired);
    if (res == SL_RESULT_SUCCESS && pRecorder && *pRecorder) {
        AudioStreamCfg cfg;
        if (pAudioSnk && pAudioSnk->pFormat) {
            SLuint32 fmtType = *static_cast<const SLuint32 *>(pAudioSnk->pFormat);
            if (fmtType == SL_DATAFORMAT_PCM) {
                const auto *pcm = static_cast<const SLDataFormat_PCM *>(pAudioSnk->pFormat);
                if (pcm->samplesPerSec > 0) cfg.sample_rate = static_cast<int32_t>(pcm->samplesPerSec / 1000);
                if (pcm->numChannels > 0) cfg.channel_count = static_cast<int32_t>(pcm->numChannels);
                cfg.format = 1;
            }
#ifdef SL_ANDROID_DATAFORMAT_PCM_EX
            else if (fmtType == SL_ANDROID_DATAFORMAT_PCM_EX) {
                const auto *pcm = static_cast<const SLAndroidDataFormat_PCM_EX *>(pAudioSnk->pFormat);
                if (pcm->sampleRate > 0) cfg.sample_rate = static_cast<int32_t>(pcm->sampleRate / 1000);
                if (pcm->numChannels > 0) cfg.channel_count = static_cast<int32_t>(pcm->numChannels);
                cfg.format = (pcm->representation == SL_ANDROID_PCM_REPRESENTATION_FLOAT) ? 2 : 1;
            }
#endif
        }
        {
            std::lock_guard<std::mutex> lock(g_sles_mtx);
            g_sles_recorders[*pRecorder] = cfg;
        }
        log_both("OpenSL ES AudioRecorder opened: %dHz ch=%d fmt=%d",
                 cfg.sample_rate, cfg.channel_count, cfg.format);
    }
    return res;
}

static void hook_sles_Destroy(SLObjectItf self) {
    SHADOWHOOK_STACK_SCOPE();
    std::deque<std::shared_ptr<SlesQueueState>> owned_queues;
    {
        std::lock_guard<std::mutex> lock(g_sles_mtx);
        g_sles_recorders.erase(self);
        for (auto it = g_sles_queues.begin(); it != g_sles_queues.end(); ) {
            if (it->second && it->second->owner == self) {
                owned_queues.push_back(it->second);
                it = g_sles_queues.erase(it);
            } else {
                ++it;
            }
        }
    }
    for (auto &st : owned_queues) {
        std::lock_guard<std::mutex> cb_lock(st->cb_mtx);
        st->gen++;
        st->pending.clear();
        st->orig_cb = nullptr;
    }
    if (orig_sles_Destroy) {
        orig_sles_Destroy(self);
    }
}

static SLresult hook_sles_GetInterface(SLObjectItf self, const SLInterfaceID iid, void *pInterface) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_sles_GetInterface) return SL_RESULT_INTERNAL_ERROR;
    SLresult res = orig_sles_GetInterface(self, iid, pInterface);
    if (res != SL_RESULT_SUCCESS || !pInterface || !*(void **)pInterface) {
        return res;
    }
    resolve_sles_iids();

    if (is_same_iid(iid, g_iid_engine)) {
        SLEngineItf eng = *static_cast<SLEngineItf *>(pInterface);
        if (eng && *eng && (*eng)->CreateAudioRecorder && !g_sles_eng_hooked.exchange(true)) {
            shadowhook_hook_func_addr(
                (void *)(*eng)->CreateAudioRecorder,
                (void *)hook_sles_CreateAudioRecorder,
                (void **)&orig_sles_CreateAudioRecorder);
        }
    } else if (is_same_iid(iid, g_iid_android_sbq) || is_same_iid(iid, g_iid_bq)) {
        AudioStreamCfg cfg;
        bool is_recorder = false;
        {
            std::lock_guard<std::mutex> lock(g_sles_mtx);
            auto it = g_sles_recorders.find(self);
            if (it != g_sles_recorders.end()) {
                cfg = it->second;
                is_recorder = true;
            }
        }
        if (is_recorder) {
            SLAndroidSimpleBufferQueueItf bq = *static_cast<SLAndroidSimpleBufferQueueItf *>(pInterface);
            if (bq && *bq) {
                std::shared_ptr<SlesQueueState> existing_st;
                {
                    std::lock_guard<std::mutex> lock(g_sles_mtx);
                    auto existing = g_sles_queues.find(bq);
                    if (existing != g_sles_queues.end() && existing->second) {
                        existing_st = existing->second;
                    } else {
                        auto st = std::make_shared<SlesQueueState>();
                        st->owner = self;
                        st->cfg = cfg;
                        g_sles_queues[bq] = st;
                    }
                }
                if (existing_st) {
                    std::lock_guard<std::mutex> cb_lock(existing_st->cb_mtx);
                    existing_st->owner = self;
                    existing_st->cfg = cfg;
                }
                if (!g_sles_bq_hooked.exchange(true)) {
                    if ((*bq)->Enqueue) {
                        shadowhook_hook_func_addr(
                            (void *)(*bq)->Enqueue, (void *)hook_sles_Enqueue, (void **)&orig_sles_Enqueue);
                    }
                    if ((*bq)->Clear) {
                        shadowhook_hook_func_addr(
                            (void *)(*bq)->Clear, (void *)hook_sles_Clear, (void **)&orig_sles_Clear);
                    }
                    if ((*bq)->RegisterCallback) {
                        shadowhook_hook_func_addr(
                            (void *)(*bq)->RegisterCallback,
                            (void *)hook_sles_RegisterCallback,
                            (void **)&orig_sles_RegisterCallback);
                    }
                }
            }
        }
    }
    return res;
}

static SLresult (*orig_slCreateEngine)(
    SLObjectItf *, SLuint32, const SLEngineOption *,
    SLuint32, const SLInterfaceID *, const SLboolean *) = nullptr;

static SLresult hook_slCreateEngine(
    SLObjectItf *pEngine, SLuint32 numOptions, const SLEngineOption *pEngineOptions,
    SLuint32 numInterfaces, const SLInterfaceID *pInterfaceIds, const SLboolean *pInterfaceRequired) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_slCreateEngine) return SL_RESULT_INTERNAL_ERROR;
    SLresult res = orig_slCreateEngine(
        pEngine, numOptions, pEngineOptions, numInterfaces, pInterfaceIds, pInterfaceRequired);
    if (res == SL_RESULT_SUCCESS && pEngine && *pEngine && **pEngine) {
        resolve_sles_iids();
        if (!g_sles_obj_hooked.exchange(true)) {
            if ((**pEngine)->GetInterface) {
                shadowhook_hook_func_addr(
                    (void *)(**pEngine)->GetInterface,
                    (void *)hook_sles_GetInterface,
                    (void **)&orig_sles_GetInterface);
            }
            if ((**pEngine)->Destroy) {
                shadowhook_hook_func_addr(
                    (void *)(**pEngine)->Destroy,
                    (void *)hook_sles_Destroy,
                    (void **)&orig_sles_Destroy);
            }
        }
    }
    return res;
}

// ==================== 3. Native libaudioclient.so AudioRecord::read ====================

typedef uint32_t (*pfn_ar_getSampleRate)(const void *);
typedef uint32_t (*pfn_ar_channelCount)(const void *);
static pfn_ar_getSampleRate fn_ar_getSampleRate = nullptr;
static pfn_ar_channelCount fn_ar_channelCount = nullptr;

static ssize_t (*orig_audioclient_read)(void *, void *, size_t, bool) = nullptr;
static ssize_t hook_audioclient_read(void *self, void *buffer, size_t userSize, bool blocking) {
    SHADOWHOOK_STACK_SCOPE();
    if (!orig_audioclient_read) return -1;
    ssize_t ret = orig_audioclient_read(self, buffer, userSize, blocking);
    if (ret > 0 && buffer && g_mic_active.load(std::memory_order_acquire)) {
        bool has_highlevel = false;
        {
            std::lock_guard<std::mutex> l1(g_aaudio_mtx);
            for (const auto &kv : g_aaudio_streams) {
                if (kv.second.is_input) {
                    has_highlevel = true;
                    break;
                }
            }
        }
        if (!has_highlevel) {
            std::lock_guard<std::mutex> l2(g_sles_mtx);
            has_highlevel = !g_sles_queues.empty();
        }
        if (!has_highlevel) {
            AudioStreamCfg cfg;
            cfg.sample_rate = 48000;
            cfg.channel_count = 1;
            cfg.format = 1;
            if (self && fn_ar_getSampleRate) {
                uint32_t sr = fn_ar_getSampleRate(self);
                if (sr >= 8000 && sr <= 192000) cfg.sample_rate = static_cast<int32_t>(sr);
            }
            if (self && fn_ar_channelCount) {
                uint32_t ch = fn_ar_channelCount(self);
                if (ch >= 1 && ch <= 8) cfg.channel_count = static_cast<int32_t>(ch);
            }
            int bytes_per_frame = cfg.channel_count * 2;
            int32_t frames = static_cast<int32_t>(ret / bytes_per_frame);
            if (frames > 0) {
                fill_virtual_pcm(buffer, frames, cfg, 3);
            }
        }
    }
    return ret;
}

// ==================== Hook Install & JNI Lifecycle ====================

static const char *hook_sym_logged(const char *lib, const char *sym, void *proxy, void **orig) {
    void *stub = shadowhook_hook_sym_name(lib, sym, proxy, orig);
    return stub != nullptr ? "OK" : shadowhook_to_errmsg(shadowhook_get_errno());
}

static void install_native_hooks_once() {
    if (g_hooks_installed.exchange(true)) return;
    resolve_aaudio_getters();

    int init_rc = shadowhook_init(SHADOWHOOK_MODE_SHARED, false);

    void *ac = dlopen("libaudioclient.so", RTLD_NOW);
    if (ac) {
        fn_ar_getSampleRate = (pfn_ar_getSampleRate)dlsym(ac, "_ZNK7android11AudioRecord13getSampleRateEv");
        fn_ar_channelCount = (pfn_ar_channelCount)dlsym(ac, "_ZNK7android11AudioRecord12channelCountEv");
    }

    const char *r_cb   = hook_sym_logged("libaaudio.so", "AAudioStreamBuilder_setDataCallback",
                                         (void *)hook_setDataCallback, (void **)&orig_setDataCallback);
    const char *r_del  = hook_sym_logged("libaaudio.so", "AAudioStreamBuilder_delete",
                                         (void *)hook_deleteBuilder, (void **)&orig_deleteBuilder);
    const char *r_open = hook_sym_logged("libaaudio.so", "AAudioStreamBuilder_openStream",
                                         (void *)hook_openStream, (void **)&orig_openStream);
    const char *r_read = hook_sym_logged("libaaudio.so", "AAudioStream_read",
                                         (void *)hook_read, (void **)&orig_read);
    const char *r_cls  = hook_sym_logged("libaaudio.so", "AAudioStream_close",
                                         (void *)hook_close, (void **)&orig_close);
    const char *r_sles = hook_sym_logged("libOpenSLES.so", "slCreateEngine",
                                         (void *)hook_slCreateEngine, (void **)&orig_slCreateEngine);
    const char *r_ac   = hook_sym_logged("libaudioclient.so", "_ZN7android11AudioRecord4readEPvmb",
                                         (void *)hook_audioclient_read, (void **)&orig_audioclient_read);

    log_both("shadowhook init=%d | aaudio(cb=%s del=%s open=%s read=%s close=%s) | sles=%s | audioclient=%s",
             init_rc, r_cb, r_del, r_open, r_read, r_cls, r_sles, r_ac);
}

static void cache_jni_methods(JNIEnv *env, jclass clazz) {
    if (!clazz) return;
    std::lock_guard<std::mutex> lock(g_jni_mtx);
    if (!g_injector_cls) {
        g_injector_cls = (jclass)env->NewGlobalRef(clazz);
        g_pull_mid = env->GetStaticMethodID(g_injector_cls, "pullPcmForNative", "([BIIIII)Z");
        g_log_mid = env->GetStaticMethodID(g_injector_cls, "logFromNative", "(Ljava/lang/String;)V");
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vcam_AudioInjector_nativeInit(JNIEnv *env, jclass clazz) {
    cache_jni_methods(env, clazz);
    install_native_hooks_once();
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vcam_AudioInjector_nativeSetMicActive(JNIEnv *, jclass, jboolean active) {
    g_mic_active.store(active == JNI_TRUE, std::memory_order_release);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    g_jvm = vm;
    pthread_key_create(&g_tls_key, tls_destructor);

    JNIEnv *env = nullptr;
    if (vm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;

    jclass cls = env->FindClass("com/example/vcam/AudioInjector");
    if (cls) {
        cache_jni_methods(env, cls);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    return JNI_VERSION_1_6;
}
