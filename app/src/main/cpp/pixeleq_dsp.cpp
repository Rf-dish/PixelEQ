#include "pixeleq_dsp.h"

#include <algorithm>
#include <cmath>

namespace pixeleq {
namespace {

// ---- Tuning Bluetooth/TWS (geser di sini) ----
// Kurang kencang : naikkan kBtPreamp (+0.25 per coba), lalu kBtCeiling.
// Pecah/clipping : turunkan kBtPreamp atau kBtCeiling, atau naikkan kBtHeadroom.
constexpr float kBtHeadroom = 0.15f;    // bagian boost puncak yang tetap dipotong; 0 = kencang, 0.4 = aman
constexpr float kBtPreamp = 0.75f;      // dorongan loudness dB (hanya mode Auto)
constexpr float kBtCeiling = 4.5f;      // boost efektif tertinggi setelah preamp, dB (mode Auto)
constexpr float kBtLimit = 5.f;         // batas total band + bass
constexpr float kBtMax230 = 1.5f;       // batas 230 Hz agar tidak muddy
constexpr float kBtCut230 = 0.6f;       // perapian 230 Hz, dB
constexpr float kBtPresence = 0.7f;     // pengali 3.6 kHz bila positif
constexpr float kBtPresenceMax = 3.f;   // batas 3.6 kHz agar tidak menusuk
constexpr float kBtAir = 1.2f;          // dorongan detail 16 kHz, dB
constexpr float kBtAirMax = 3.5f;       // batas 16 kHz

constexpr float kBandEdges[kBands] = {150.f, 400.f, 1500.f, 5000.f, 16000.f};  // Hz, batas atas
constexpr float kReference[kBands] = {14.f, 7.f, 0.f, -8.f, -16.f};            // dB per bin
constexpr Bands kBaseCurve = {0.5f, 0.5f, 0.f, 0.5f, 1.f};

// Heuristik ekor/reverb (4 frame per detik)
constexpr float kTailMaxDrop = 2.2f;
constexpr float kTailMinSwing = 3.f;
constexpr int64_t kHoldMs = 7000;
constexpr float kSilence = 50.f;
constexpr int kSilentFramesBeforeFlat = 4;  // ~1 detik, agar jeda pendek tidak "memompa"
constexpr float kSilenceSpeed = 0.2f;

// Kekuatan AutoEQ
constexpr float kExcessGain = 0.45f;
constexpr float kAutoMin = -5.f;
constexpr float kAutoMax = 5.5f;
// ---- Tuning speaker HP ----
constexpr float kSpeakerMax = 7.5f;       // batas 230 Hz dan 16 kHz
constexpr float kSpeakerPunch = 1.5f;     // dorongan tetap 230 Hz
constexpr float kSpeakerBassGain = 0.45f; // dB di 230 Hz per 1 langkah slider bass
constexpr float kSpeakerMaxCut230 = -1.f; // AutoEQ tidak boleh memotong 230 Hz lebih dari ini
constexpr float kSpeakerAir = 1.5f;       // angkatan 16 kHz
constexpr float kSpeakerPreamp = -0.5f;
constexpr float kEngineHeadroom = 0.4f;   // HARUS sama dengan faktor di EqEngine.kt
constexpr float kSpeakerHeadroom = 0.25f; // headroom efektif speaker; naikkan bila pecah
constexpr float kSpeakerAttack = 0.4f;

// Anti-harshness Bluetooth (angka awal, silakan di-tuning)
constexpr float kHarshThresholdDb = -6.f;  // 3.6-8 kHz relatif terhadap 400 Hz-3 kHz
constexpr float kHarshSlope = 0.4f;
constexpr float kHarshMaxCut = 3.5f;
constexpr float kHarshFloorDb = 6.f;       // abaikan bila treble nyaris kosong

float toDb(float power) { return 10.f * std::log10(power + 1.f); }

}  // namespace

bool Dsp::analyze(const int8_t* fft, size_t len, size_t n, float sampleRateHz,
                  Output out, int64_t nowMs) {
    float power[kBands] = {};
    int count[kBands] = {};
    float total = 0.f, presence = 0.f, mid = 0.f, harsh = 0.f;
    int midCount = 0, harshCount = 0;
    int band = 0;

    for (size_t k = 1; k < n / 2 && 2 * k + 1 < len; ++k) {
        const float hz = static_cast<float>(k) * sampleRateHz / static_cast<float>(n);
        while (band < kBands && hz >= kBandEdges[band]) ++band;
        if (band >= kBands) break;
        const float re = fft[2 * k];
        const float im = fft[2 * k + 1];
        const float p = re * re + im * im;
        power[band] += p;
        ++count[band];
        total += std::sqrt(p);
        if (hz >= 1000.f && hz < 4000.f) presence += p;
        if (hz >= 400.f && hz < 3000.f) { mid += p; ++midCount; }
        if (hz >= 3600.f && hz < 8000.f) { harsh += p; ++harshCount; }
    }
    if (total < kSilence) {
        if (silentFrames_ < kSilentFramesBeforeFlat) ++silentFrames_;
        if (silentFrames_ >= kSilentFramesBeforeFlat) glideNeutral(out);
        return false;
    }
    silentFrames_ = 0;
    silenceMix_ = std::max(silenceMix_ - 0.25f, 0.f);

    // Rata-rata per bin, lalu moving average
    for (int i = 0; i < kBands; ++i) {
        const float db = toDb(power[i] / std::max(count[i], 1));
        level_[i] = hasLevel_ ? level_[i] + (db - level_[i]) * 0.25f : db;
    }
    hasLevel_ = true;

    const float harshDb = toDb(harsh / std::max(harshCount, 1));
    const float excessDb = harshDb - toDb(mid / std::max(midCount, 1)) - kHarshThresholdDb;
    const float wanted = harshDb > kHarshFloorDb
        ? std::clamp(excessDb * kHarshSlope, 0.f, kHarshMaxCut) : 0.f;
    // cepat memotong, pelan melepas
    harshCut_ += (wanted - harshCut_) * (wanted > harshCut_ ? 0.4f : 0.1f);

    tick(nowMs);
    trackTail(toDb(presence), nowMs);

    float mean = 0.f, refMean = 0.f;
    for (int i = 0; i < kBands; ++i) { mean += level_[i]; refMean += kReference[i]; }
    mean /= kBands;
    refMean /= kBands;

    Bands target{};
    for (int i = 0; i < kBands; ++i) {
        const float excess = (level_[i] - mean) - (kReference[i] - refMean);
        target[i] = std::clamp(kBaseCurve[i] - excess * kExcessGain, kAutoMin, kAutoMax);
    }
    if (spatial_) {
        for (float& t : target) t *= 0.5f;
        for (int i = 0; i < 2; ++i) target[i] = std::min(target[i], 1.f);  // bass tidak booming
    }
    gentleMix_ = std::clamp(gentleMix_ + (spatial_ ? 0.25f : -0.1f), 0.f, 1.f);

    const bool bt = out == Output::Bluetooth;
    float attack = bt ? 0.12f : out == Output::Speaker ? kSpeakerAttack : 0.25f;
    float release = bt ? 0.10f : 0.18f;
    if (spatial_ && quickFrames_ == 0) { attack *= 0.4f; release *= 0.4f; }
    if (quickFrames_ > 0) --quickFrames_;
    glide(target, attack, release, out);
    return true;
}

void Dsp::trackTail(float db, int64_t nowMs) {
    if (tailSize_ == kTailFrames) {
        std::move(tail_.begin() + 1, tail_.end(), tail_.begin());
        --tailSize_;
    }
    tail_[tailSize_++] = db;
    if (tailSize_ < kTailFrames) return;

    float drop = 0.f, lo = tail_[0], hi = tail_[0];
    int drops = 0;
    for (int i = 1; i < kTailFrames; ++i) {
        const float d = tail_[i - 1] - tail_[i];
        if (d > 0.f) { drop += d; ++drops; }
        lo = std::min(lo, tail_[i]);
        hi = std::max(hi, tail_[i]);
    }
    tailDrop_ = drops > 0 ? drop / drops : 0.f;
    tailSwing_ = hi - lo;
    const bool wet = drops >= 3 && tailDrop_ < kTailMaxDrop && tailSwing_ >= kTailMinSwing;

    // 2 frame berturut-turut untuk menyalakan maupun memperpanjang hold
    wetStreak_ = wet ? wetStreak_ + 1 : 0;
    if (wetStreak_ >= 2) {
        fftSpatial_ = true;
        holdUntil_ = nowMs + kHoldMs;
        updateSpatial();
    }
}

void Dsp::tick(int64_t nowMs) {
    if (fftSpatial_ && nowMs >= holdUntil_) {
        fftSpatial_ = false;
        updateSpatial();
    }
}

void Dsp::resetTail() {
    tailSize_ = 0;
    wetStreak_ = 0;
    fftSpatial_ = false;
    updateSpatial();
}

void Dsp::setTrack(bool metaSpatial) {
    metaSpatial_ = metaSpatial;
    resetTail();
}

void Dsp::resetAll() {
    hasLevel_ = false;
    harshCut_ = 0.f;
    resetTail();
    gentleMix_ = 0.f;
    silentFrames_ = 0;
    silenceMix_ = 0.f;
}

void Dsp::updateSpatial() {
    const bool now = metaSpatial_ || fftSpatial_;
    if (now == spatial_) return;
    spatial_ = now;
    quickFrames_ = 6;  // sekitar 1,5 detik
}

void Dsp::glide(const Bands& target, float attack, float release, Output out) {
    for (int i = 0; i < kBands; ++i) {
        const float diff = target[i] - auto_[i];
        float step = diff * (diff > 0.f ? attack : release);
        if (out == Output::Bluetooth) step = std::clamp(step, -0.4f, 0.4f);
        auto_[i] += step;
    }
}

void Dsp::glideNeutral(Output out) {
    hasLevel_ = false;
    resetTail();
    harshCut_ *= 1.f - kSilenceSpeed;
    if (harshCut_ < 0.05f) harshCut_ = 0.f;
    gentleMix_ = std::max(gentleMix_ - 0.1f, 0.f);
    silenceMix_ = std::min(silenceMix_ + 0.1f, 1.f);
    glide(Bands{}, kSilenceSpeed, kSilenceSpeed, out);
    for (float& v : auto_) {
        if (std::fabs(v) < 0.05f) v = 0.f;  // benar-benar flat
    }
}

Shaped Dsp::shape(const Bands& manual, float bass, bool isAuto, Output out, bool mono) const {
    Shaped s;
    s.gains = isAuto ? auto_ : manual;
    s.bass = bass;
    Bands& g = s.gains;
    const bool bt = out == Output::Bluetooth;

    if (bt) s.bass = std::min(s.bass, mono ? 4.f : 5.f);
    if (isAuto) s.bass += (std::min(s.bass, 2.f) - s.bass) * gentleMix_;

    // bagian yang masih "hidup"; mengecil ke 0 saat hening (hanya mode Auto)
    const float active = isAuto ? 1.f - silenceMix_ : 1.f;
    s.bass *= active;

    if (bt && isAuto) {
        s.bass = std::min(s.bass, 2.f);
        g[1] = std::min(g[1] - kBtCut230 * active, kBtMax230);  // rapi, detail tidak tertutup
        if (g[3] > 0.f) g[3] *= kBtPresence;
        g[3] = std::min(g[3], kBtPresenceMax) - harshCut_;
        // tetap airy, tidak menusuk
        g[4] = std::min(g[4] + kBtAir * active - harshCut_ * 0.2f, kBtAirMax);
        for (int i = 0; i < kBands; ++i) {
            const float extra = i == 0 ? s.bass : i == 1 ? s.bass * 0.4f : 0.f;
            // batas aman berlaku untuk total band + bass
            g[i] = std::max(-kBtLimit, std::min(g[i], kBtLimit - extra));
        }
    }

    const bool speaker = out == Output::Speaker;
    if (speaker) {
        // 60 Hz tidak di-boost (speaker kecil pecah); punch dan warmth di 230 Hz
        const float body = active * kSpeakerPunch + kSpeakerBassGain * s.bass
                           + 0.5f * std::max(g[0], 0.f);
        g[0] = std::min(g[0], 0.f) - active;
        g[1] = std::min(std::max(g[1], kSpeakerMaxCut230) + body, kSpeakerMax);
        g[2] -= 0.4f * active;            // badan vokal tetap utuh
        if (g[3] > 0.f) g[3] *= 0.6f;
        g[3] -= 0.5f * active;            // vokal tidak menusuk
        g[4] = std::min(g[4] + kSpeakerAir * active, kSpeakerMax);
        s.bass = 0.f;                     // BassBoost / boost 60 Hz mati
    }

    if (mono) {
        for (float& v : g) if (v > 0.f) v *= 0.8f;
    }

    if (speaker || bt) {
        // Engine memotong peak * 0.4; kembalikan sebagian agar volume tidak anjlok
        float peak = 0.f;
        for (float v : g) peak = std::max(peak, v);
        const float base = speaker ? kSpeakerPreamp : isAuto ? kBtPreamp : 0.f;
        const float headroom = speaker ? kSpeakerHeadroom : kBtHeadroom;
        s.preamp = active * base + peak * (kEngineHeadroom - headroom);
        if (bt && isAuto) {
            // LegacyEngine tanpa limiter: band tertinggi = peak - peak * 0.4 + preamp
            s.preamp = std::min(s.preamp, kBtCeiling - peak * (1.f - kEngineHeadroom));
        }
    }
    return s;
}

}  // namespace pixeleq