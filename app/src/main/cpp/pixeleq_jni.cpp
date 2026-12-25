#include <jni.h>
#include <algorithm>
#include <new>
#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "pixeleq_dsp.h"

using pixeleq::Bands;
using pixeleq::Dsp;
using pixeleq::Output;

namespace {

constexpr jsize kMaxFft = 4096;

struct Native {
    Dsp dsp;
    int8_t fft[kMaxFft];  // buffer tetap, dipakai ulang
};

Native* from(jlong h) { return reinterpret_cast<Native*>(h); }
Output toOutput(jint v) { return static_cast<Output>(std::clamp<int>(v, 0, 2)); }

// Urutan: auto[0..4], fftSpatial, spatial, gentleMix, harshCut
void writeState(JNIEnv* env, const Dsp& d, jfloatArray state) {
    jfloat v[9];
    std::copy(d.autoGains().begin(), d.autoGains().end(), v);
    v[5] = d.fftSpatial() ? 1.f : 0.f;
    v[6] = d.spatial() ? 1.f : 0.f;
    v[7] = d.gentleMix();
    v[8] = d.harshCut();
    env->SetFloatArrayRegion(state, 0, 9, v);
}

}  // namespace

#define JNI_FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_pixeleq_app_NativeDsp_##name

JNI_FN(jlong, nativeCreate)(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new (std::nothrow) Native());
}

JNI_FN(void, nativeDestroy)(JNIEnv*, jobject, jlong h) { delete from(h); }

JNI_FN(jboolean, nativeAnalyze)(JNIEnv* env, jobject, jlong h, jbyteArray fft, jint rateMilliHz,
                                jint output, jlong nowMs, jboolean debug, jfloatArray state) {
    Native* n = from(h);
    const jsize size = env->GetArrayLength(fft);
    const jsize len = std::min(size, kMaxFft);
    env->GetByteArrayRegion(fft, 0, len, reinterpret_cast<jbyte*>(n->fft));
    const bool ok = n->dsp.analyze(n->fft, len, size, rateMilliHz / 1000.f, toOutput(output), nowMs);
    writeState(env, n->dsp, state);
#ifdef __ANDROID__
    if (ok && debug) {
        const Dsp& d = n->dsp;
        const Bands& l = d.levels();
        const Bands& a = d.autoGains();
        __android_log_print(ANDROID_LOG_DEBUG, "PixelEQ",
            "level=%.1f %.1f %.1f %.1f %.1f auto=%.2f %.2f %.2f %.2f %.2f "
            "drop=%.2f swing=%.2f spatial=%d harsh=%.2f",
            l[0], l[1], l[2], l[3], l[4], a[0], a[1], a[2], a[3], a[4],
            d.tailDrop(), d.tailSwing(), d.spatial() ? 1 : 0, d.harshCut());
    }
#else
    (void)debug;
#endif
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNI_FN(void, nativeTick)(JNIEnv* env, jobject, jlong h, jlong nowMs, jfloatArray state) {
    from(h)->dsp.tick(nowMs);
    writeState(env, from(h)->dsp, state);
}

JNI_FN(void, nativeSetTrack)(JNIEnv* env, jobject, jlong h, jboolean meta, jfloatArray state) {
    from(h)->dsp.setTrack(meta);
    writeState(env, from(h)->dsp, state);
}

JNI_FN(void, nativeResetAll)(JNIEnv* env, jobject, jlong h, jfloatArray state) {
    from(h)->dsp.resetAll();
    writeState(env, from(h)->dsp, state);
}

JNI_FN(void, nativeGlideNeutral)(JNIEnv* env, jobject, jlong h, jint output, jfloatArray state) {
    from(h)->dsp.glideNeutral(toOutput(output));
    writeState(env, from(h)->dsp, state);
}

// result: gains[0..4], bass, preamp
JNI_FN(void, nativeShape)(JNIEnv* env, jobject, jlong h, jfloatArray manual, jfloat bass,
                          jboolean isAuto, jint output, jboolean mono, jfloatArray result) {
    Bands bands{};
    env->GetFloatArrayRegion(manual, 0, pixeleq::kBands, bands.data());
    const auto s = from(h)->dsp.shape(bands, bass, isAuto, toOutput(output), mono);
    env->SetFloatArrayRegion(result, 0, pixeleq::kBands, s.gains.data());
    env->SetFloatArrayRegion(result, 5, 1, &s.bass);
    env->SetFloatArrayRegion(result, 6, 1, &s.preamp);
}
