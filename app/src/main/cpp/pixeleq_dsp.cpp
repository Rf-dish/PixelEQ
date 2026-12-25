#include "pixeleq_dsp.h"

#include <algorithm>
#include <cmath>

namespace pixeleq {
namespace {

constexpr float kBandEdges[kBands] = {150.f, 400.f, 1500.f, 5000.f, 16000.f};  // Hz, batas atas
constexpr float kReference[kBands] = {14.f, 7.f, 0.f, -8.f, -16.f};            // dB per bin
constexpr Bands kBaseCurve = {0.5f, 0.5f, 0.f, 0.5f, 1.f};

// Heuristik ekor/reverb (4 frame per detik)
constexpr float kTailMaxDrop = 2.2f;
constexpr float kTailMinSwing = 3.f;
constexpr int64_t kHoldMs = 7000;
constexpr float kSilence = 50.f;

// Anti-harshness Bluetooth (angka awal, silakan di-tuning)
constexpr float kHarshThresholdDb = -6.f;  // 3.6-8 kHz relatif terhadap 400 Hz-3 kHz
constexpr float kHarshSlope = 0.4f;
constexpr float kHarshMaxCut = 2.5f;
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
    if (total < kSilence) return false;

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
        target[i] = std::clamp(kBaseCurve[i] - excess * 0.25f, -3.f, 3.5f);
    }
    if (spatial_) {
        for (float& t : target) t *= 0.5f;
        for (int i = 0; i < 2; ++i) target[i] = std::min(target[i], 1.f);  // bass tidak booming
    }
    gentleMix_ = std::clamp(gentleMix_ + (spatial_ ? 0.25f : -0.1f), 0.f, 1.f);

    const bool bt = out == Output::Bluetooth;
    float attack = bt ? 0.12f : 0.25f;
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
    harshCut_ = 0.f;
    resetTail();
    glide(kBaseCurve, 0.5f, 0.5f, out);
}

Shaped Dsp::shape(const Bands& manual, float bass, bool isAuto, Output out, bool mono) const {
    Shaped s;
    s.gains = isAuto ? auto_ : manual;
    s.bass = bass;
    Bands& g = s.gains;
    const bool bt = out == Output::Bluetooth;

    if (bt) s.bass = std::min(s.bass, mono ? 4.f : 5.f);
    if (isAuto) s.bass += (std::min(s.bass, 2.f) - s.bass) * gentleMix_;

    if (bt && isAuto) {
        s.bass = std::min(s.bass, 2.f);
        g[3] -= harshCut_;
        g[4] = std::min(g[4] - harshCut_ * 0.2f, 2.f);  // tetap airy, tidak menusuk
        for (int i = 0; i < kBands; ++i) {
            const float extra = i == 0 ? s.bass : i == 1 ? s.bass * 0.4f : 0.f;
            // batas aman berlaku untuk total band + bass
            g[i] = std::max(-3.5f, std::min(g[i], 3.5f - extra));
        }
    }

    if (out == Output::Speaker) {
        // 60 Hz tidak di-boost; warmth & punch pindah ke 230 Hz
        const float body = 1.f + 0.3f * s.bass + 0.5f * std::max(g[0], 0.f);
        g[0] = std::min(g[0], 0.f) - 1.f;
        g[1] = std::min(g[1] + body, 4.5f);
        g[2] -= 1.f;                      // kurangi boxy
        if (g[3] > 0.f) g[3] *= 0.85f;    // jaga vokal, redam harsh
        s.bass = 0.f;                     // BassBoost / boost 60 Hz mati
        s.preamp = -1.5f;                 // kompensasi loudness
    }

    if (mono) {
        for (float& v : g) if (v > 0.f) v *= 0.8f;
    }
    return s;
}

}  // namespace pixeleq
