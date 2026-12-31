// Core DSP PixelEQ: C++17 murni, tanpa Android/JNI, tanpa alokasi heap.
// Tidak thread-safe: panggil semua fungsi dari satu thread.
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>

namespace pixeleq {

constexpr int kBands = 5;
constexpr int kTailFrames = 10;
using Bands = std::array<float, kBands>;

enum class Output : int { Speaker = 0, Wired = 1, Bluetooth = 2 };

struct Shaped {
    Bands gains{};
    float bass = 0.f;    // 0..10, untuk band bass / BassBoost
    float preamp = 0.f;  // dB, kompensasi loudness
};

class Dsp {
public:
    // fft: format Visualizer Android [Re0, Re(n/2), Re1, Im1, ...]
    // len: jumlah byte yang tersedia, n: ukuran capture asli
    // return false bila senyap (state tidak berubah)
    bool analyze(const int8_t* fft, size_t len, size_t n, float sampleRateHz,
                 Output out, int64_t nowMs);
    void tick(int64_t nowMs);          // mengakhiri hold reverb
    void setTrack(bool metaSpatial);   // lagu baru
    void resetAll();                   // keluar dari mode Auto
    void glideNeutral(Output out);     // satu langkah menuju flat (tidak ada sinyal)
    Shaped shape(const Bands& manual, float bass, bool isAuto, Output out, bool mono) const;

    const Bands& autoGains() const { return auto_; }
    const Bands& levels() const { return level_; }
    bool fftSpatial() const { return fftSpatial_; }
    bool spatial() const { return spatial_; }
    float gentleMix() const { return gentleMix_; }
    float harshCut() const { return harshCut_; }
    float tailDrop() const { return tailDrop_; }
    float tailSwing() const { return tailSwing_; }

private:
    void trackTail(float db, int64_t nowMs);
    void resetTail();
    void updateSpatial();
    void glide(const Bands& target, float attack, float release, Output out);

    Bands auto_{};
    Bands level_{};
    std::array<float, kTailFrames> tail_{};
    int tailSize_ = 0;
    int wetStreak_ = 0;
    int quickFrames_ = 0;
    int64_t holdUntil_ = 0;
    bool hasLevel_ = false;
    bool metaSpatial_ = false;
    bool fftSpatial_ = false;
    bool spatial_ = false;
    float gentleMix_ = 0.f;
    float harshCut_ = 0.f;
    int silentFrames_ = 0;
    float silenceMix_ = 0.f;  // 0 = ada audio, 1 = flat total
    float tailDrop_ = 0.f;
    float tailSwing_ = 0.f;
};

}  // namespace pixeleq