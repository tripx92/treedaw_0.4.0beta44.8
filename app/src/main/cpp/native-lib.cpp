// native-lib.cpp - JNI-мост + полнодуплексный Oboe (вывод + захват), 48 кГц, float, stereo.
#include <jni.h>
#ifndef _WIN32
#include "Platform.h"
#endif
#include <atomic>
#include <mutex>
#include <memory>
#include <thread>
#include <chrono>
#include <algorithm>
#include <vector>
#include <string>
#ifdef __ANDROID__
#include <oboe/Oboe.h>
#endif
#include "Engine.h"
#include "DeviceRate.h"
#include "treedaw_api.h"
#include "UiGeom.h"
#include "PresetCodec.h"
#include "SessionJson.h"
#include "MetaCatalog.h"
#include "HelpCatalog.h"
#include "ParamFmt.h"
#include "WavIo.h"

using namespace mdaw;

namespace {
std::unique_ptr<Engine> gEngine;

#ifdef __ANDROID__
class AudioIO : public oboe::AudioStreamCallback {
public:
    std::shared_ptr<oboe::AudioStream> out, in;
    std::atomic<bool> running{false};
    std::atomic<bool> wantIn{false};                  // желаемое состояние входа (переживает переоткрытие потоков)
    std::atomic<bool> inputLost{false};               // вход перестал отдавать данные (отключили гарнитуру)
    std::atomic<int> xruns{0};
    std::atomic<oboe::AudioStream*> inRaw{nullptr};   // вход читает только аудиопоток; закрываем с паузой, см. closeInput()
    float inBuf[4096 * 2];
    int cbCount = 0, badReads = 0;
    std::unique_ptr<oboe::LatencyTuner> tuner;        // при xrun увеличивает буфер на burst
    std::mutex ioMtx;                                 // защищает out/tuner между UI-потоком и фоновым восстановлением (аудио-поток его НЕ берёт)
    std::atomic<int> bufMode{1};                      // 0 Low (4 burst), 1 Normal (>=1024 кадров), 2 Safe (>=4096 кадров)
    // Целевой размер буфера в кадрах для режима: музыкальному приложению важнее отсутствие щелчков, чем 5 мс задержки.
    static int targetFrames(int mode, int burst) {
        burst = std::max(1, burst);
        int want = mode == 0 ? burst * 4 : mode == 1 ? 1024 : 4096;
        return ((want + burst - 1) / burst) * burst;
    }
    int applyBufferMode() {                           // под ioMtx; возвращает реальный размер буфера
        if (!out) return 0;
        auto r = out->setBufferSizeInFrames(targetFrames(bufMode.load(), out->getFramesPerBurst()));
        return r ? r.value() : out->getBufferSizeInFrames();
    }

    int pollXruns() {                                  // UI-поток
        std::lock_guard<std::mutex> lk(ioMtx);
        if (out) { auto r = out->getXRunCount(); if (r) xruns.store(r.value(), std::memory_order_relaxed); }
        return xruns.load();
    }
    void perf(float* v) {                              // v[4] burst, v[5] буфер, v[6] xrun, v[7] ёмкость, v[8] задержка, мс
        { std::lock_guard<std::mutex> lk(ioMtx);
          if (out) { v[4] = (float)out->getFramesPerBurst(); v[5] = (float)out->getBufferSizeInFrames(); v[7] = (float)out->getBufferCapacityInFrames();
              auto r = out->getXRunCount(); if (r) xruns.store(r.value(), std::memory_order_relaxed); float sr = (float)out->getSampleRate(); v[8] = v[5] * 1000.f / (sr > 0.f ? sr : (float)SR); } }
        v[6] = (float)xruns.load();
    }
    int setBufferMode(int mode) { bufMode.store(std::max(0, std::min(2, mode))); std::lock_guard<std::mutex> lk(ioMtx); return applyBufferMode(); }
    // Вывод: Shared (системный микшер, без эксклюзивного захвата устройства) + буфер 4 burst - чистый звук без щелчков.
    // Вход по умолчанию НЕ открывается: микрофон нужен только для записи (Arm / Monitor In), иначе он даёт шипение и нагрузку.
    bool open() {
        oboe::AudioStreamBuilder b;
        b.setDirection(oboe::Direction::Output)->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Shared)->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(2)->setSampleRate(SR)->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setUsage(oboe::Usage::Media)->setBufferCapacityInFrames(16384)->setCallback(this);
        std::lock_guard<std::mutex> lk(ioMtx);
        if (b.openStream(out) != oboe::Result::OK) { out.reset(); return false; }
        applyBufferMode();
        tuner = std::make_unique<oboe::LatencyTuner>(*out);   // при xrun сам увеличивает буфер на burst (до ёмкости)
        cbCount = 0; xruns = 0;
        return out->requestStart() == oboe::Result::OK;
    }
    bool openInput() {
        if (in) return true;
        oboe::AudioStreamBuilder ib;
        ib.setDirection(oboe::Direction::Input)->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Shared)->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(1)->setSampleRate(SR)->setInputPreset(oboe::InputPreset::Unprocessed)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium);
        if (ib.openStream(in) != oboe::Result::OK) { in.reset(); return false; }
        if (in->requestStart() != oboe::Result::OK) { in->close(); in.reset(); return false; }
        badReads = 0; inputLost = false;
        inRaw.store(in.get());
        return true;
    }
    void closeInput() {
        if (!in) return;
        inRaw.store(nullptr);
        mdaw::plat::sleepMs(40);                                // дать аудиопотоку выйти из read()
        in->stop(); in->close(); in.reset();
    }
    bool setInput(bool on) {                          // из UI-потока: Arm / Monitor In / сворачивание приложения
        wantIn = on;
        if (!running) return false;
        if (on) { closeInput(); return openInput(); }   // переоткрываем: после смены устройства выбирается актуальный микрофон
        closeInput(); return true;
    }
    void close() {
        running = false;
        closeInput();
        std::lock_guard<std::mutex> lk(ioMtx);
        if (out) out->stop();
        tuner.reset();
        if (out) { out->close(); out.reset(); }
    }
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) override {
        float* o = static_cast<float*>(audioData);
        if (numFrames <= 0) return oboe::DataCallbackResult::Continue;
        if (tuner) tuner->tune();
        if (!gEngine) { std::fill(o, o + numFrames * 2, 0.f); return oboe::DataCallbackResult::Continue; }
        ++cbCount;   // счётчик xrun читает UI-поток (nativeXRuns): в аудио-потоке системных вызовов нет
        int done = 0;
        while (done < numFrames) {
            int n = std::min(4096, numFrames - done);
            const float* ip = nullptr;
            if (oboe::AudioStream* is = inRaw.load()) {
                auto r = is->read(inBuf, n, 0);
                int got = 0;
                if (r) { got = r.value(); badReads = 0; }
                else if (++badReads > 200) inputLost.store(true, std::memory_order_relaxed);   // ~1 с подряд ошибок чтения
                if (got < 0) got = 0;
                for (int i = got; i < n; i++) inBuf[i] = 0.f;
                ip = inBuf;
            }
            gEngine->process(o + done * 2, n, ip, 1);
            done += n;
        }
        return oboe::DataCallbackResult::Continue;
    }
    // Отключили наушники / Bluetooth / сменили устройство: старый поток закрыт системой. Открываем новый с повторами,
    // потому что сразу после смены маршрута устройство может быть ещё недоступно.
    void onErrorAfterClose(oboe::AudioStream*, oboe::Result) override { if (running) recoverAsync(); }
    void recoverAsync() {
        std::thread([this] {
            inRaw.store(nullptr); mdaw::plat::sleepMs(60);
            if (in) { in->close(); in.reset(); }
            { std::lock_guard<std::mutex> lk(ioMtx); tuner.reset(); out.reset(); }
            for (int a = 0; a < 12 && running; a++) {
                if (open()) { if (wantIn) openInput(); return; }
                mdaw::plat::sleepMs(250);
            }
            running = false;
        }).detach();
    }
};
#else   // ------------------------------------------------------------------ Desktop (Linux / Windows / macOS): miniaudio, 48 кГц, stereo f32
#ifdef TREEDAW_AUDIO
#define MA_NO_DECODING
#define MA_NO_ENCODING
#define MINIAUDIO_IMPLEMENTATION
#ifdef __APPLE__
#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif
#include <cstdio>
#endif
#include "miniaudio.h"
#endif
class AudioIO {
public:
    std::atomic<bool> running{false}, wantIn{false}, inputLost{false};
    std::atomic<int> xruns{0}, bufMode{1};
    std::mutex ioMtx;                                  // UI-поток / фоновое восстановление; аудио-поток его не берёт
    bool inOn = false;
    // Выбор устройств и параметров (beta45): индекс -1 = системное устройство по умолчанию; bufFrames 0 = по режиму Low/Normal/Safe.
    int pbSel = -1, capSel = -1, devRate = SR, bufFrames = 0;
    mdaw::RateBridge bridge;                           // активен, если devRate != SR (движок всегда 48 кГц)
    int periodFrames() const { if (bufFrames > 0) return bufFrames; int m = bufMode.load(); return m == 0 ? 256 : m == 1 ? 1024 : 4096; }
#ifdef TREEDAW_AUDIO
    ma_device dev; bool devOk = false;
    ma_context ctx; bool ctxOk = false;
    std::vector<ma_device_id> pbIds, capIds;           // снимок списка устройств (индексы совпадают с getAudioDevices)
    static void cb(ma_device* d, void* out, const void* in, ma_uint32 frames) { static_cast<AudioIO*>(d->pUserData)->onAudio((float*)out, in ? (const float*)in : nullptr, (int)frames); }
    void onAudio(float* o, const float* in, int numFrames) {
        if (!o || numFrames <= 0) return;
        Engine* e = gEngine.get();                     // один раз: указатель не меняется внутри блока
        if (!e || !running.load(std::memory_order_acquire)) { std::fill(o, o + (size_t)numFrames * 2, 0.f); return; }
        if (bridge.active()) {                         // устройство на 44.1 кГц: движок 48 кГц -> ресемплер
            bridge.render(o, numFrames, in, [e](float* oo, int k, const float* mi) { e->process(oo, k, mi, mi ? 1 : 0); });
            return;
        }
        for (int done = 0; done < numFrames;) {
            int n = std::min(4096, numFrames - done);
            e->process(o + done * 2, n, in ? in + done : nullptr, in ? 1 : 0); done += n;
        }
    }
    // beta44: при выходе процесса gEngine (объявлен раньше) уничтожается ПОСЛЕ gIO; без явной остановки потока miniaudio
    // колбэк мог вызвать process() у уже удалённого движка (SIGSEGV в Engine::process, hs_err_pid937.log).
    ~AudioIO() { running.store(false); std::lock_guard<std::mutex> lk(ioMtx); killDev(); if (ctxOk) { ma_context_uninit(&ctx); ctxOk = false; } }
    bool ensureCtx() { if (!ctxOk) ctxOk = ma_context_init(nullptr, 0, nullptr, &ctx) == MA_SUCCESS; return ctxOk; }
    bool tryInit(bool withInput, bool useSel) {        // под ioMtx
        ma_device_config c = ma_device_config_init(withInput ? ma_device_type_duplex : ma_device_type_playback);
        c.sampleRate = (ma_uint32)devRate; c.playback.format = ma_format_f32; c.playback.channels = 2; c.capture.format = ma_format_f32; c.capture.channels = 1;
        c.periodSizeInFrames = (ma_uint32)periodFrames(); c.periods = 3; c.dataCallback = cb; c.pUserData = this;
        if (useSel) {
            if (pbSel >= 0 && pbSel < (int)pbIds.size()) c.playback.pDeviceID = &pbIds[(size_t)pbSel];
            if (withInput && capSel >= 0 && capSel < (int)capIds.size()) c.capture.pDeviceID = &capIds[(size_t)capSel];
        }
        if (ma_device_init(ctxOk ? &ctx : nullptr, &c, &dev) != MA_SUCCESS) return false;
        devOk = true; inOn = withInput;
        if (ma_device_start(&dev) != MA_SUCCESS) { ma_device_uninit(&dev); devOk = false; return false; }
        return true;
    }
    bool initDev(bool withInput) {                     // под ioMtx
        ensureCtx();
        bridge.setRate(SR, devRate);                   // поток остановлен (killDev), аудио-колбэка нет
        if (tryInit(withInput, true)) return true;
        return (pbSel >= 0 || capSel >= 0) && tryInit(withInput, false);   // выбранное устройство пропало: играем на устройстве по умолчанию
    }
    void killDev() { if (devOk) { ma_device_uninit(&dev); devOk = false; } }
    // Список устройств: "P:<имя>" (вывод) и "C:<имя>" (ввод); индекс внутри своего вида = pbSel / capSel.
    std::vector<std::string> listDevices() {
        std::lock_guard<std::mutex> lk(ioMtx);
        std::vector<std::string> r; pbIds.clear(); capIds.clear();
        if (!ensureCtx()) return r;
        ma_device_info *pi = nullptr, *ci = nullptr; ma_uint32 pn = 0, cn = 0;
        if (ma_context_get_devices(&ctx, &pi, &pn, &ci, &cn) != MA_SUCCESS) return r;
        for (ma_uint32 i = 0; i < pn; i++) { pbIds.push_back(pi[i].id); r.push_back(std::string("P:") + pi[i].name); }
        for (ma_uint32 i = 0; i < cn; i++) { capIds.push_back(ci[i].id); r.push_back(std::string("C:") + ci[i].name); }
        return r;
    }
#else
    bool devOk = false;                                // сборка без звука (тесты JNI): движок можно гонять вручную
    bool initDev(bool withInput) { bridge.setRate(SR, devRate); devOk = true; inOn = withInput; return true; }
    void killDev() { devOk = false; }
    std::vector<std::string> listDevices() { return {"P:Null output", "C:Null input"}; }
#endif
    bool open() { std::lock_guard<std::mutex> lk(ioMtx); killDev(); xruns = 0; return initDev(false); }
    bool openInput() { std::lock_guard<std::mutex> lk(ioMtx); if (devOk && inOn) return true; killDev(); if (initDev(true)) { inputLost = false; return true; } return initDev(false) && false; }
    void closeInput() { std::lock_guard<std::mutex> lk(ioMtx); if (!inOn) return; killDev(); initDev(false); }
    bool setInput(bool on) {
        wantIn = on; if (!running) return false;
        if (on) return openInput();
        closeInput(); return true;
    }
    void close() { running = false; std::lock_guard<std::mutex> lk(ioMtx); killDev(); }
    void recoverAsync() {
        std::thread([this] {
            for (int a = 0; a < 12 && running; a++) { if (open()) { if (wantIn) openInput(); return; } std::this_thread::sleep_for(std::chrono::milliseconds(250)); }
            running = false;
        }).detach();
    }
    int pollXruns() { return xruns.load(); }
    void perf(float* v) { int p = periodFrames(); v[4] = (float)p; v[5] = (float)(p * 3); v[6] = (float)xruns.load(); v[7] = (float)(p * 3); v[8] = v[5] * 1000.f / (float)devRate; }
    int setBufferMode(int mode) {
        bufMode.store(std::max(0, std::min(2, mode)));
        bufFrames = 0;                                 // режим Low/Normal/Safe отменяет явный размер буфера
        if (running) { bool in = inOn; { std::lock_guard<std::mutex> lk(ioMtx); killDev(); initDev(in); } }
        return periodFrames() * 3;
    }
    // Применить выбор: индексы устройств (-1 = по умолчанию), частота 44100/48000, буфер в кадрах (0 = по режиму). До nativeStart только запоминает.
    bool setConfig(int pb, int cap, int rate, int frames) {
        std::lock_guard<std::mutex> lk(ioMtx);
        pbSel = pb < 0 ? -1 : pb; capSel = cap < 0 ? -1 : cap;
        devRate = rate == 44100 ? 44100 : SR;
        bufFrames = frames <= 0 ? 0 : std::max(64, std::min(8192, frames));
        if (!running) return true;
        bool in = inOn; killDev(); xruns = 0; return initDev(in) || initDev(false);
    }
};
#endif
AudioIO gIO;

struct FA {   // RAII доступ к float[]
    JNIEnv* e; jfloatArray a; jfloat* p;
    FA(JNIEnv* env, jfloatArray arr) : e(env), a(arr), p(arr ? env->GetFloatArrayElements(arr, nullptr) : nullptr) {}
    ~FA() { if (p) e->ReleaseFloatArrayElements(a, p, 0); }
};
}  // namespace

#define JF(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_minidaw_app_Native_##name

JF(jboolean, nativeStart)(JNIEnv*, jobject, jboolean input) {
    if (!gEngine) gEngine.reset(new Engine());
    if (gIO.running) return JNI_TRUE;
    (void)input;                       // микрофон открывается лазно: nativeSetInput(true) при Arm/Monitor In
    gIO.running = true;
    if (!gIO.open()) { gIO.recoverAsync(); }       // устройство ещё недоступно (смена маршрута при запуске): пробуем снова в фоне
    return JNI_TRUE;
}
JF(jboolean, paramSet)(JNIEnv*, jobject, jint scope, jint obj, jint idx, jfloat v) { return (gEngine && tdaw_param_set(reinterpret_cast<TdawEngine*>(gEngine.get()), tdaw_param_id(scope, obj, idx), v)) ? JNI_TRUE : JNI_FALSE; }
JF(jstring, paramFormat)(JNIEnv* env, jobject, jint scope, jint idx, jfloat v) {
    char buf[48]; int n = tdaw_param_format(tdaw_param_id(scope, 0, idx), v, buf, sizeof buf);
    return env->NewStringUTF(n >= 0 ? buf : "");
}
JF(jint, nativeXRuns)(JNIEnv*, jobject) {
    return gIO.pollXruns();
}
// Диагностика аудио-потока: [0] CPU среднее, [1] пик блока с прошлого вызова, [2] блоков >70% бюджета, [3] кадров в колбэке,
// [4] burst, [5] размер буфера, [6] xrun, [7] ёмкость буфера, [8] задержка буфера, мс
JF(void, nativePerf)(JNIEnv* env, jobject, jfloatArray o) {
    if (!o || env->GetArrayLength(o) < 9) return;
    float v[9] = {0};
    if (gEngine) gEngine->perfStats(v);
    gIO.perf(v);
    env->SetFloatArrayRegion(o, 0, 9, v);
}
JF(void, nativePerfReset)(JNIEnv*, jobject) { if (gEngine) gEngine->perfReset(); }
JF(jint, nativeSetBufferMode)(JNIEnv*, jobject, jint mode) {
    return gIO.setBufferMode((int)mode);
}
// beta45: перечисление и выбор аудиоустройств (Desktop, miniaudio). Android: пустой список (Oboe сам маршрутизирует).
#ifdef __ANDROID__
JF(jobjectArray, getAudioDevices)(JNIEnv* env, jobject) { return env->NewObjectArray(0, env->FindClass("java/lang/String"), nullptr); }
JF(jboolean, setAudioConfig)(JNIEnv*, jobject, jint, jint, jint, jint) { return JNI_FALSE; }
#else
JF(jobjectArray, getAudioDevices)(JNIEnv* env, jobject) {
    std::vector<std::string> l = gIO.listDevices();
    jobjectArray r = env->NewObjectArray((jsize)l.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < l.size(); i++) { jstring js = env->NewStringUTF(l[i].c_str()); env->SetObjectArrayElement(r, (jsize)i, js); env->DeleteLocalRef(js); }
    return r;
}
JF(jboolean, setAudioConfig)(JNIEnv*, jobject, jint pb, jint cap, jint rate, jint frames) { return gIO.setConfig(pb, cap, rate, frames) ? JNI_TRUE : JNI_FALSE; }
#endif
JF(jint, nativeScrubs)(JNIEnv*, jobject) { return gEngine ? gEngine->scrubCount.load() : 0; }
JF(void, nativeCheckInput)(JNIEnv*, jobject) { if (gIO.inputLost.exchange(false)) gIO.setInput(true); }   // потерянный вход открываем заново
JF(jboolean, nativeSetInput)(JNIEnv*, jobject, jboolean on) {
    return gIO.setInput(on == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}
JF(void, nativeStop)(JNIEnv*, jobject) { gIO.close(); }
JF(void, cmd)(JNIEnv*, jobject, jint op, jint a, jint b, jint c, jfloat f1, jfloat f2) { if (gEngine) gEngine->cmd(op, a, b, c, f1, f2); }
JF(void, snapshot)(JNIEnv* env, jobject, jfloatArray out) {
    if (!gEngine) return;
    FA o(env, out); gEngine->snapshot(o.p);
}
JF(jboolean, setClipAudio)(JNIEnv* env, jobject, jint t, jint s, jfloatArray data, jint frames, jint ch, jint rate, jfloat bars) {
    if (!gEngine) return JNI_FALSE;
    FA d(env, data); return gEngine->setClipAudio(t, s, d.p, frames, ch, rate, bars) ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, clipStream)(JNIEnv* env, jobject, jint t, jint s, jstring pl, jstring pr, jint frames, jfloat bars) {
    if (!gEngine) return JNI_FALSE;
    const char* a = env->GetStringUTFChars(pl, nullptr); const char* b = pr ? env->GetStringUTFChars(pr, nullptr) : nullptr;
    bool ok = gEngine->setClipStream(t, s, a, b, frames, bars);
    env->ReleaseStringUTFChars(pl, a); if (b) env->ReleaseStringUTFChars(pr, b);
    return ok ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, consolidateMidi)(JNIEnv*, jobject, jint t, jint dstSlot, jfloat s0, jfloat s1) { return (gEngine && gEngine->consolidateMidi(t, dstSlot, s0, s1)) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, setClipNotes)(JNIEnv* env, jobject, jint t, jint s, jfloatArray data, jint count, jfloat len) {
    if (!gEngine) return JNI_FALSE;
    const int alen = data ? env->GetArrayLength(data) : 0;
    const int stride = (count > 0 && alen >= count * 9) ? 9 : ((count > 0 && alen >= count * 6) ? 6 : 4);
    FA d(env, data); return gEngine->setClipNotes(t, s, d.p, count, len, stride) ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, seqPut)(JNIEnv* env, jobject, jint t, jint s, jfloatArray data, jfloat len) {
    if (!gEngine) return JNI_FALSE;
    if (!data) return gEngine->seqPut(t, s, nullptr, len) ? JNI_TRUE : JNI_FALSE;
    if (env->GetArrayLength(data) < stq::packedSize()) return JNI_FALSE;
    FA d(env, data); return gEngine->seqPut(t, s, d.p, len) ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, seqFromNotes)(JNIEnv*, jobject, jint t, jint s) { return gEngine && gEngine->seqFromNotes(t, s) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, seqToNotes)(JNIEnv*, jobject, jint t, jint s) { return gEngine && gEngine->seqToNotes(t, s) ? JNI_TRUE : JNI_FALSE; }
JF(jint, seqGet)(JNIEnv* env, jobject, jint t, jint s, jfloatArray out) {
    if (!gEngine || !out) return 0;
    FA o(env, out); return gEngine->seqGet(t, s, o.p, env->GetArrayLength(out));
}
JF(void, seqSet)(JNIEnv*, jobject, jint t, jint s, jint packed, jfloat v) { if (gEngine) gEngine->seqSet(t, s, packed, v); }
JF(jint, getNotes)(JNIEnv* env, jobject, jint t, jint s, jfloatArray out) {
    if (!gEngine) return 0;
    const int alen = out ? env->GetArrayLength(out) : 0;
    const int stride = (alen >= 512 * 9) ? 9 : ((alen >= 512 * 6) ? 6 : 4);
    FA o(env, out); return gEngine->getNotes(t, s, o.p, alen, stride);
}
JF(jboolean, getClipInfo)(JNIEnv* env, jobject, jint t, jint s, jfloatArray out) {
    if (!gEngine) return JNI_FALSE;
    FA o(env, out); return gEngine->getClipInfo(t, s, o.p) ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, trackCfg)(JNIEnv* env, jobject, jint t, jfloatArray out) {
    if (!gEngine || !out || env->GetArrayLength(out) < 820) return JNI_FALSE;
    FA o(env, out); return gEngine->getTrackCfg(t, o.p) ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, clipEnvPut)(JNIEnv* env, jobject, jint t, jint s, jfloatArray data) { if (!gEngine) return JNI_FALSE; FA d(env, data); return gEngine->putClipEnv(t, s, d.p, (int)env->GetArrayLength(data)) ? JNI_TRUE : JNI_FALSE; }
JF(void, masterFx)(JNIEnv* env, jobject, jfloatArray out) { if (!gEngine) return; FA o(env, out); gEngine->getMasterFx(o.p); }
JF(void, masterFxMeters)(JNIEnv* env, jobject, jfloatArray out) { if (!gEngine) return; FA o(env, out); gEngine->masterFxMeters(o.p); }
JF(void, projectCfg)(JNIEnv* env, jobject, jfloatArray out) { if (!gEngine) return; FA o(env, out); gEngine->getProjectCfg(o.p); }
JF(jboolean, duplicateClip)(JNIEnv*, jobject, jint t, jint s, jint t2, jint s2) { return gEngine && gEngine->duplicateClip(t, s, t2, s2) ? JNI_TRUE : JNI_FALSE; }
JF(void, captureScene)(JNIEnv*, jobject, jint dst) { if (gEngine) gEngine->captureScene(dst); }
// Wavetable: таблицы, превью кадров и спектра (для графиков в интерфейсе)
JF(jint, instTable)(JNIEnv* env, jobject, jint t, jint slot, jfloatArray data, jint len, jint frameSize, jint mode, jstring name) {
    if (!gEngine) return 0;
    const char* nm = name ? env->GetStringUTFChars(name, nullptr) : nullptr; FA d(env, data);
    int r = gEngine->setInstrumentTable(t, slot, d.p, len, frameSize, mode, nm);
    if (nm) env->ReleaseStringUTFChars(name, nm); return r;
}
JF(jboolean, loopletToClip)(JNIEnv*, jobject, jint t, jint slot, jint dt, jint ds) { return gEngine && gEngine->loopletToClip(t, slot, dt, ds) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, fxExt)(JNIEnv* env, jobject, jint t, jint slot, jfloatArray out) { if (!gEngine) return JNI_FALSE; FA o(env, out); return gEngine->getFxExt(t, slot, o.p, env->GetArrayLength(out)) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, instExt)(JNIEnv* env, jobject, jint t, jfloatArray out) { if (!gEngine || !out || env->GetArrayLength(out) < mdaw::WTX_N) return JNI_FALSE; FA o(env, out); return gEngine->getInstExt(t, o.p) ? JNI_TRUE : JNI_FALSE; }
JF(jint, tableEditFrame)(JNIEnv* env, jobject, jint t, jint slot, jint frame, jfloatArray data) { if (!gEngine) return 0; FA d(env, data); return gEngine->editTableFrame(t, slot, frame, d.p); }
JF(void, fxMeters)(JNIEnv* env, jobject, jint t, jfloatArray out) { if (!gEngine || !out || env->GetArrayLength(out) < mdaw::FX_SLOTS + mdaw::MOD_SLOTS) return; FA o(env, out); gEngine->getFxMeters(t, o.p); }
JF(jint, tableFrames)(JNIEnv*, jobject, jint t, jint slot) { return gEngine ? gEngine->tableFrames(t, slot) : 0; }
JF(jboolean, tableFrame)(JNIEnv* env, jobject, jint t, jint slot, jfloat pos, jfloatArray out) { if (!gEngine) return JNI_FALSE; FA o(env, out); return gEngine->tableFrame(t, slot, pos, o.p) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, tableSpectrum)(JNIEnv* env, jobject, jint t, jint slot, jfloat pos, jfloatArray out) { if (!gEngine) return JNI_FALSE; FA o(env, out); return gEngine->tableSpectrum(t, slot, pos, o.p) ? JNI_TRUE : JNI_FALSE; }
JF(void, setInstrument)(JNIEnv*, jobject, jint t, jint type) { if (gEngine) gEngine->setInstrument(t, type); }
JF(void, setEffect)(JNIEnv*, jobject, jint t, jint slot, jint type) { if (gEngine) gEngine->setEffect(t, slot, type); }
JF(jboolean, setInstrumentSample)(JNIEnv* env, jobject, jint t, jfloatArray data, jint frames, jint ch, jint rate, jint root) {
    if (!gEngine) return JNI_FALSE;
    FA d(env, data); return gEngine->setInstrumentSample(t, d.p, frames, ch, rate, root) ? JNI_TRUE : JNI_FALSE;
}
JF(void, armBuffer)(JNIEnv*, jobject, jint t) { if (gEngine) gEngine->armBuffer(t); }
JF(void, buildDemo)(JNIEnv*, jobject) { if (gEngine) gEngine->buildDemo(); }
JF(void, cancelRender)(JNIEnv*, jobject) { if (gEngine) gEngine->cancel.store(true); }

static RenderJob makeJob(jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jboolean pre, jboolean ign, jint bits, jboolean dither, jboolean norm) {
    RenderJob j; j.source = source; j.srcTrack = srcTrack; j.startScene = startScene; j.beats = beats; j.tailSec = tail;
    j.preFader = pre; j.ignoreMute = ign; j.bits = bits; j.dither = dither; j.normalize = norm; return j;
}
// fd передаётся во владение нативной стороне (закрывается здесь).
// Desktop: открыть (создать/обрезать) файл для exportToFd; возвращает дескриптор или -1. На Android не используется (MediaStore отдаёт fd).
JF(jint, openFd)(JNIEnv* env, jobject, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr); if (!p) return -1;
    int fd = mdaw::plat::fileCreate(p); env->ReleaseStringUTFChars(path, p); return fd;
}
JF(jint, exportToFd)(JNIEnv*, jobject, jint fd, jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jboolean pre, jboolean ign, jint bits, jboolean dither, jboolean norm) {
    if (!gEngine) { mdaw::plat::fileClose(fd); return -1; }
    int r = gEngine->renderToFd(makeJob(source, srcTrack, startScene, beats, tail, pre, ign, bits, dither, norm), fd);
    mdaw::plat::fileClose(fd); return r;
}
JF(jint, exportToFd2)(JNIEnv*, jobject, jint fd, jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jboolean pre, jboolean ign, jint bits, jboolean dither, jboolean norm, jint sampleRate) {
    if (!gEngine) { mdaw::plat::fileClose(fd); return -1; }
    RenderJob j = makeJob(source, srcTrack, startScene, beats, tail, pre, ign, bits, dither, norm); j.sampleRate = sampleRate == 44100 ? 44100 : 48000;
    int r = gEngine->renderToFd(j, fd); mdaw::plat::fileClose(fd); return r;
}
JF(jint, exportToFd3)(JNIEnv*, jobject, jint fd, jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jboolean pre, jboolean ign, jint bits, jboolean dither, jint normMode, jfloat targetLufs, jboolean incMasterFx, jint sampleRate) {
    if (!gEngine) { mdaw::plat::fileClose(fd); return -1; }
    RenderJob j = makeJob(source, srcTrack, startScene, beats, tail, pre, ign, bits, dither, normMode > 0);
    j.normMode = normMode; j.targetLufs = targetLufs; j.incMasterFx = incMasterFx;
    j.sampleRate = sampleRate == 44100 ? 44100 : 48000;
    int r = gEngine->renderToFd(j, fd); mdaw::plat::fileClose(fd); return r;
}
JF(jint, bounce)(JNIEnv*, jobject, jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jboolean pre, jint dstTrack, jint dstSlot) {
    if (!gEngine) return -1;
    return gEngine->bounceToClip(makeJob(source, srcTrack, startScene, beats, tail, pre, true, 24, false, false), dstTrack, dstSlot);
}
JF(jint, bounce2)(JNIEnv*, jobject, jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jboolean pre, jint dstTrack, jint dstSlot, jboolean wrap) {
    if (!gEngine) return -1;
    RenderJob j = makeJob(source, srcTrack, startScene, beats, tail, pre, true, 24, false, false); j.wrapTail = wrap;
    return gEngine->bounceToClip(j, dstTrack, dstSlot);
}
JF(jint, bounceDry)(JNIEnv*, jobject, jint source, jint srcTrack, jint startScene, jdouble beats, jdouble tail, jint dstTrack, jint dstSlot, jboolean wrap) {
    if (!gEngine) return -1;
    RenderJob j = makeJob(source, srcTrack, startScene, beats, tail, true, true, 24, false, false); j.wrapTail = wrap; j.dryClips = true;
    return gEngine->bounceToClip(j, dstTrack, dstSlot);
}

// ---------------------------------------------------------------- Strudel / Arrangement
#include "Strudel.h"
// out: [0] ok, [1] lenBeats, [2] voice, [3] shape, [4] lpf, [5] hpf, [6] lpfMod, [7] modLo, [8] modHi, [9] modCycles, [10] modShape, [11] noteCount, [12] gain
//      [16 .. 16+4*512)  ноты (start, len, pitch, vel)      [16+2048 .. +2*512)  позиции в тексте (srcStart, srcEnd)
// Возвращает пустую строку при успехе или текст ошибки.
JF(jstring, strudelCompile)(JNIEnv* env, jobject, jstring code, jfloatArray out) {
    const char* cs = env->GetStringUTFChars(code, nullptr); std::string src = cs ? cs : ""; if (cs) env->ReleaseStringUTFChars(code, cs);
    strudel::Result r = strudel::compile(src);
    FA o(env, out); int cap = env->GetArrayLength(out);
    if (cap >= 16 + 2048 + 1024) {
        for (int i = 0; i < 16; i++) o.p[i] = 0.f;
        o.p[0] = r.ok ? 1.f : 0.f; o.p[1] = r.lenBeats; o.p[2] = (float)r.voice; o.p[3] = (float)r.shape; o.p[4] = r.lpf; o.p[5] = r.hpf;
        o.p[6] = r.lpfMod ? 1.f : 0.f; o.p[7] = r.modLo; o.p[8] = r.modHi; o.p[9] = r.modCycles; o.p[10] = (float)r.modShape;
        o.p[11] = (float)r.notes.size(); o.p[12] = r.gain;
        for (size_t i = 0; i < r.notes.size() && i < 512; i++) {
            const auto& n = r.notes[i];
            o.p[16 + i * 4] = n.start; o.p[17 + i * 4] = n.len; o.p[18 + i * 4] = (float)n.pitch; o.p[19 + i * 4] = (float)n.vel;
            o.p[16 + 2048 + i * 2] = (float)n.srcS; o.p[17 + 2048 + i * 2] = (float)n.srcE;
        }
    }
    return env->NewStringUTF(r.ok ? "" : (r.error.empty() ? "error" : r.error.c_str()));
}
JF(jboolean, arrPut)(JNIEnv* env, jobject, jfloatArray places, jint nPlaces, jfloatArray lanes, jint laneFloats) {
    if (!gEngine) return JNI_FALSE;
    FA p(env, places), l(env, lanes); return gEngine->setArrangement(p.p, nPlaces, l.p, laneFloats) ? JNI_TRUE : JNI_FALSE;
}
JF(void, arrLoop)(JNIEnv*, jobject, jboolean on, jfloat s, jfloat e) { if (gEngine) gEngine->cmd(OP_ARR_LOOP, on == JNI_TRUE ? 1 : 0, 0, 0, s, e, nullptr); }
JF(void, arrPunch)(JNIEnv*, jobject, jboolean on, jfloat in, jfloat out) { if (gEngine) gEngine->cmd(OP_ARR_PUNCH, on == JNI_TRUE ? 1 : 0, 0, 0, in, out, nullptr); }
JF(void, arrBack)(JNIEnv*, jobject) { if (gEngine) gEngine->cmd(OP_ARR_BACK, 0, 0, 0, 0, 0, nullptr); }
JF(jlong, arrTaken)(JNIEnv*, jobject) { return gEngine ? (jlong)gEngine->arrTakenBits() : 0; }
JF(jint, arrPoll)(JNIEnv* env, jobject, jfloatArray out) {
    if (!gEngine) return 0;
    FA o(env, out); return gEngine->pollArrEvents(o.p, env->GetArrayLength(out) / 3);
}
JF(void, analyzerStats)(JNIEnv* env, jobject, jfloatArray out) { if (!gEngine) return; FA o(env, out); gEngine->analyzerStats(o.p); }
JF(void, analyzerScope)(JNIEnv* env, jobject, jfloatArray l, jfloatArray r, jint n) {
    if (!gEngine) return; FA a(env, l), b(env, r); gEngine->analyzerScope(a.p, b.p, n);
}
JF(void, analyzerEnable)(JNIEnv*, jobject, jboolean on) { if (gEngine) gEngine->analyzerOn.store(on == JNI_TRUE); }
JF(void, analyzerReset)(JNIEnv*, jobject) { if (gEngine) gEngine->analyzerReset(); }
JF(jint, sliceClip)(JNIEnv* env, jobject, jint t, jint s, jint mode, jint param, jfloat sens, jintArray out) {
    if (!gEngine || env->GetArrayLength(out) < 64) return 0;
    int tmp[64]; int n = gEngine->sliceClip(t, s, mode, param, sens, tmp); env->SetIntArrayRegion(out, 0, n, tmp); return n;
}
JF(jboolean, clipToSampler)(JNIEnv*, jobject, jint t, jint s, jint dt, jint root, jint playMode, jint sliceMode, jint param, jfloat sens) {
    if (!gEngine) return JNI_FALSE; return gEngine->clipToSampler(t, s, dt, root, playMode, sliceMode, param, sens) ? JNI_TRUE : JNI_FALSE;
}
JF(jboolean, splitStems)(JNIEnv* env, jobject, jint t, jint s, jintArray dst) {
    if (!gEngine) return JNI_FALSE;
    jint d[4]; env->GetIntArrayRegion(dst, 0, 4, d); return gEngine->splitStems(t, s, d) ? JNI_TRUE : JNI_FALSE;
}
JF(jint, waveformRange)(JNIEnv* env, jobject, jint t, jint s, jint from, jint to, jint bins, jfloatArray out) {
    if (!gEngine) return 0; FA o(env, out); if (env->GetArrayLength(out) < bins * 2) return 0; return gEngine->waveformRange(t, s, from, to, bins, o.p);
}
JF(jint, waveform)(JNIEnv* env, jobject, jint t, jint s, jint bins, jfloatArray out) {
    if (!gEngine) return 0; FA o(env, out); if (env->GetArrayLength(out) < bins * 2) return 0; return gEngine->waveform(t, s, bins, o.p);
}
JF(void, setArrExportStart)(JNIEnv*, jobject, jdouble b) { if (gEngine) gEngine->arrExportStart.store(b); }

// ------------------------------------------------------------------ музыкальная теория (UI-поток, см. Theory.h)
#include "Theory.h"
#include "MidiTools.h"
namespace {
std::string jstr(JNIEnv* env, jstring s) { if (!s) return ""; const char* c = env->GetStringUTFChars(s, nullptr); std::string r = c ? c : ""; if (c) env->ReleaseStringUTFChars(s, c); return r; }
}
JF(jstring, theoryScales)(JNIEnv* env, jobject) {
    std::string s; for (int i = 0; i < mdaw::theory::N_SCALES; i++) { if (i) s += "\n"; s += mdaw::theory::SCALES[i].name; }
    return env->NewStringUTF(s.c_str());
}
JF(jint, theoryScaleMask)(JNIEnv*, jobject, jint scale, jint root) { return mdaw::theory::scaleMask(scale, root); }
/** Диатонические аккорды тональности: строки "символ|римская цифра|функция|ноты через запятую". */
JF(jstring, theoryDiatonic)(JNIEnv* env, jobject, jint root, jint scale, jint ext) {
    using namespace mdaw::theory; std::string out;
    for (int d = 0; d < 7; d++) {
        mdaw::theory::Chord c; if (!diatonicChord(root, scale, d, ext, c)) continue;
        std::vector<int> p = chordPitches(c, 48 + c.root); if (!out.empty()) out += "\n";
        out += c.symbol + "|" + c.roman + "|" + c.func + "|";
        for (size_t i = 0; i < p.size(); i++) { if (i) out += ","; out += std::to_string(p[i]); }
    }
    return env->NewStringUTF(out.c_str());
}
/** spec: строки "ключ=значение" через \n: root, scale, prog, beats, voicing, octave, bass, arp, step, rhythm, vel, seed. out[0]=count, out[1]=lenBeats, далее (start,len,pitch,vel). */
JF(jstring, theoryBuild)(JNIEnv* env, jobject, jstring spec, jfloatArray out) {
    using namespace mdaw::theory; BuildSpec sp; std::string text = jstr(env, spec); size_t pos = 0;
    while (pos < text.size()) {
        size_t nl = text.find('\n', pos); if (nl == std::string::npos) nl = text.size();
        std::string line = text.substr(pos, nl - pos); pos = nl + 1; size_t eq = line.find('='); if (eq == std::string::npos) continue;
        std::string k = line.substr(0, eq), v = line.substr(eq + 1);
        if (k == "root") sp.root = std::atoi(v.c_str()); else if (k == "scale") sp.scale = std::atoi(v.c_str()); else if (k == "prog") sp.prog = v;
        else if (k == "beats") sp.beatsPer = (float)std::atof(v.c_str()); else if (k == "voicing") sp.voicing = std::atoi(v.c_str()); else if (k == "octave") sp.octave = std::atoi(v.c_str());
        else if (k == "bass") sp.bass = std::atoi(v.c_str()); else if (k == "arp") sp.arp = std::atoi(v.c_str()); else if (k == "step") sp.arpStep = (float)std::atof(v.c_str());
        else if (k == "rhythm") sp.rhythm = std::atoi(v.c_str()); else if (k == "vel") sp.vel = std::atoi(v.c_str()); else if (k == "seed") sp.seed = (unsigned)std::atoi(v.c_str());
    }
    sp.root = mod12(sp.root); if (sp.scale < 0 || sp.scale >= N_SCALES) sp.scale = 0; sp.beatsPer = std::max(0.5f, std::min(32.f, sp.beatsPer)); sp.arpStep = std::max(0.125f, std::min(2.f, sp.arpStep));
    std::vector<NoteOut> notes; float len = 4.f; std::string summary, err;
    if (!buildProgression(sp, notes, len, summary, err)) return env->NewStringUTF(("ERR " + err).c_str());
    FA o(env, out); int cap = (env->GetArrayLength(out) - 2) / 4; int n = std::min((int)notes.size(), cap);
    o.p[0] = (float)n; o.p[1] = len;
    for (int i = 0; i < n; i++) { o.p[2 + i * 4] = notes[i].start; o.p[3 + i * 4] = notes[i].len; o.p[4 + i * 4] = (float)notes[i].pitch; o.p[5 + i * 4] = (float)notes[i].vel; }
    return env->NewStringUTF(summary.c_str());
}
/** Анализ MIDI-клипа: data = (start,len,pitch,vel)*count. */
JF(jstring, theoryAnalyze)(JNIEnv* env, jobject, jfloatArray data, jint count, jfloat lenBeats, jfloat step) {
    using namespace mdaw::theory; FA d(env, data); std::vector<InNote> n;
    int cap = env->GetArrayLength(data) / 4; for (int i = 0; i < count && i < cap; i++) n.push_back({d.p[i * 4], d.p[i * 4 + 1], (int)d.p[i * 4 + 2]});
    return env->NewStringUTF(analyze(n, lenBeats, step).c_str());
}
JF(jstring, theoryDetect)(JNIEnv* env, jobject, jintArray pitches, jboolean flats) {
    using namespace mdaw::theory; int n = env->GetArrayLength(pitches); std::vector<jint> p(n > 0 ? n : 1); if (n > 0) env->GetIntArrayRegion(pitches, 0, n, p.data());
    std::vector<int> v(p.begin(), p.begin() + n); Detected d = detectChord(v, flats == JNI_TRUE);
    return env->NewStringUTF(d.ok ? d.name.c_str() : "?");
}

// ================= Анализаторы (Meters.h) =================
#include "Meters.h"
namespace {
mdaw::meters::Spectrum gSpec; mdaw::meters::Spectrogram gSg; std::vector<float> gTarget; bool gTargetOn = false; int gCapSr = 48000;
}
JF(void, metersFftSize)(JNIEnv*, jobject, jint n) { gSpec.setSize(n); }
JF(jint, metersFftSizeGet)(JNIEnv*, jobject) { return gSpec.fftN; }
JF(void, scopeSource)(JNIEnv*, jobject, jint src) { if (gEngine) gEngine->scopeSource.store(src < -1 ? -1 : src); }
JF(void, metersCfg)(JNIEnv*, jobject, jint channel, jfloat slope, jfloat attack, jfloat release, jfloat holdFall) {
    gSpec.channel = channel; gSpec.slopeDb = slope; gSpec.attack = attack; gSpec.release = release; gSpec.holdFall = holdFall;
}
// out: [0..255] текущий спектр дБ, [256..511] пик-холд, [512..767] целевая кривая (0 если нет), [768] самая громкая частота Гц, [769] её уровень, [770] нота 0..11 (-1 нет), [771] центы, [772] есть цель
JF(void, metersSpectrum)(JNIEnv* env, jobject, jfloatArray out, jboolean clearPeaks) {
    using namespace mdaw::meters; if (!gEngine || env->GetArrayLength(out) < 3 * NB + 5) return; const bool withS = env->GetArrayLength(out) >= 4 * NB + 5;
    static float l[FFT_MAX], r[FFT_MAX]; gEngine->analyzerScope(l, r, gSpec.fftN);
    if (clearPeaks == JNI_TRUE) gSpec.clearPeaks();
    gSpec.process(l, r); gSg.push(gSpec.cur); FA o(env, out);
    for (int i = 0; i < NB; i++) { o.p[i] = gSpec.cur[i]; o.p[NB + i] = gSpec.peak[i]; o.p[2 * NB + i] = gTargetOn ? gTarget[i] : 0.f; if (withS) o.p[3 * NB + 5 + i] = gSpec.channel == 5 ? gSpec.curS[i] : -120.f; }
    int cents = 0; const char* nm = noteName(gSpec.loudHz, &cents); int idx = -1;
    static const char* N[12] = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};
    for (int i = 0; i < 12; i++) if (std::strcmp(nm, N[i]) == 0) idx = i;
    o.p[3 * NB] = gSpec.loudHz; o.p[3 * NB + 1] = gSpec.loudDb; o.p[3 * NB + 2] = gSpec.loudHz > 0 ? (float)idx : -1.f; o.p[3 * NB + 3] = (float)cents; o.p[3 * NB + 4] = gTargetOn ? 1.f : 0.f;
}
JF(jboolean, metersTargetPcm)(JNIEnv* env, jobject, jfloatArray pcm, jint n, jfloat sr) {
    using namespace mdaw::meters; if (!pcm || n < FFT_N) return JNI_FALSE;
    FA a(env, pcm); gTarget.assign(NB, 0.f); targetFromPcm(a.p, n, sr, gSpec.slopeDb, gTarget.data()); gTargetOn = true; return JNI_TRUE;
}
// Целевая кривая из накопленного среднего спектра мастера («снимок референса»)
JF(jboolean, metersTargetFromAverage)(JNIEnv*, jobject) {
    using namespace mdaw::meters; if (gSpec.avgN < 5) return JNI_FALSE;
    gTarget.assign(NB, 0.f); double m = 0; for (int i = 0; i < NB; i++) m += gSpec.avg[i]; m /= NB; for (int i = 0; i < NB; i++) gTarget[i] = (float)(gSpec.avg[i] - m); gTargetOn = true; return JNI_TRUE;
}
JF(void, metersSpectrogram)(JNIEnv* env, jobject, jfloatArray out, jfloat floorDb) {
    if (!out || env->GetArrayLength(out) < mdaw::meters::Spectrogram::COLS * mdaw::meters::Spectrogram::ROWS) return;
    FA o(env, out); gSg.copyNorm(o.p, floorDb);
}
JF(void, metersTargetClear)(JNIEnv*, jobject) { gTargetOn = false; }
JF(void, metersResetAverage)(JNIEnv*, jobject) { gSpec.resetAvg(); }
// out: points значений L, затем points значений R; hz[0] = найденная частота, hz[1] = длительность окна, секунды
JF(void, metersScope)(JNIEnv* env, jobject, jfloatArray out, jint points, jint winLen, jfloat periods, jboolean track, jfloatArray info) {
    using namespace mdaw::meters; if (!gEngine || points < 8 || points > 2048 || env->GetArrayLength(out) < 2 * points) return;
    static float l[8192], r[8192], a[2048], b[2048]; gEngine->scopeCopy(l, r, 8192);
    float hz = 0; float dur = scopeWindow(l, r, 8192, 48000.f, points, winLen, periods, track == JNI_TRUE, a, b, &hz);
    FA o(env, out); for (int i = 0; i < points; i++) { o.p[i] = a[i]; o.p[points + i] = b[i]; }
    if (info && env->GetArrayLength(info) >= 2) { FA f(env, info); f.p[0] = hz; f.p[1] = dur; }
}
// xs, ys, band — по n значений; mode 0 Scaled, 1 Linear, 2 Lissajous
JF(void, metersVector)(JNIEnv* env, jobject, jfloatArray xs, jfloatArray ys, jfloatArray band, jint n, jint mode) {
    using namespace mdaw::meters; if (!gEngine || n < 1 || n > 8192) return;
    static float l[8192], r[8192]; static uint8_t bd[8192]; static float x[8192], y[8192]; gEngine->analyzerScope(l, r, n);
    vectorPoints(l, r, n, mode, x, y, bd); FA a(env, xs), b(env, ys), c(env, band);
    for (int i = 0; i < n; i++) { a.p[i] = x[i]; b.p[i] = y[i]; c.p[i] = (float)bd[i]; }
}
// 0 mom, 1 short, 2 integrated, 3 true peak, 4 peakL, 5 peakR, 6 rmsL, 7 rmsR, 8 corr, 9 balance, 10 width, 11 LRA, 12 PLR, 13 crest, 14 maxPeakL, 15 maxPeakR
JF(void, metersStats)(JNIEnv* env, jobject, jfloatArray out) {
    using namespace mdaw::meters; if (!gEngine || env->GetArrayLength(out) < 16) return;
    mdaw::Analyzer& an = gEngine->analyzer(); FA o(env, out);
    static float l[4096], r[4096]; gEngine->analyzerScope(l, r, 4096); float bal, wid; balanceWidth(l, r, 4096, &bal, &wid);
    float integ = an.integrated(), tp = an.truePeakDb.load();
    o.p[0] = an.momentary.load(); o.p[1] = an.shortTerm.load(); o.p[2] = integ; o.p[3] = tp;
    o.p[4] = an.peakL.load(); o.p[5] = an.peakR.load(); o.p[6] = an.rmsL.load(); o.p[7] = an.rmsR.load();
    o.p[8] = an.corr.load(); o.p[9] = bal; o.p[10] = wid; o.p[11] = loudnessRange(an);
    o.p[12] = (integ > -100.f && tp > -100.f) ? tp - integ : 0.f;
    float mp = std::max(an.maxPeakL.load(), an.maxPeakR.load()), rm = 0.5f * (an.rmsL.load() + an.rmsR.load()); o.p[13] = (rm > -100.f && mp > -100.f) ? mp - rm : 0.f;
    o.p[14] = an.maxPeakL.load(); o.p[15] = an.maxPeakR.load();
}
// Последние cols колонок waveform (старые -> новые), по 5 значений: min, max, rms низ, rms середина, rms верх. Возвращает число колонок.
JF(jint, metersWave)(JNIEnv* env, jobject, jfloatArray out, jint cols) {
    if (!gEngine || cols < 1 || cols > mdaw::Analyzer::WCOLS || env->GetArrayLength(out) < cols * 5) return 0;
    mdaw::Analyzer& an = gEngine->analyzer(); int wc = an.wcol.load(std::memory_order_acquire); FA o(env, out);
    for (int i = 0; i < cols; i++) { int c = wc - cols + i; mdaw::Analyzer::Col k = c >= 0 ? an.cols[c & (mdaw::Analyzer::WCOLS - 1)] : mdaw::Analyzer::Col{0, 0, 0, 0, 0};
        o.p[5 * i] = k.mn > 1e8f ? 0.f : k.mn; o.p[5 * i + 1] = k.mx < -1e8f ? 0.f : k.mx; o.p[5 * i + 2] = k.lo; o.p[5 * i + 3] = k.mid; o.p[5 * i + 4] = k.hi; }
    return std::min(cols, wc);
}
// Side-колонки waveform ((L-R)/2): по 2 значения на колонку (min, max), те же колонки, что у metersWave.
JF(jint, metersWaveSide)(JNIEnv* env, jobject, jfloatArray out, jint cols) {
    if (!gEngine || cols < 1 || cols > mdaw::Analyzer::WCOLS || env->GetArrayLength(out) < cols * 2) return 0;
    mdaw::Analyzer& an = gEngine->analyzer(); int wc = an.wcol.load(std::memory_order_acquire); FA o(env, out);
    for (int i = 0; i < cols; i++) { int c = wc - cols + i; mdaw::Analyzer::Col k = c >= 0 ? an.cols[c & (mdaw::Analyzer::WCOLS - 1)] : mdaw::Analyzer::Col{0, 0, 0, 0, 0, 0, 0};
        o.p[2 * i] = k.smn > 1e8f ? 0.f : k.smn; o.p[2 * i + 1] = k.smx < -1e8f ? 0.f : k.smx; }
    return std::min(cols, wc);
}
// Включает захват последних seconds секунд (выделение один раз, на UI-потоке). seconds = 0 выключает запись.
JF(jboolean, metersCapture)(JNIEnv*, jobject, jint seconds, jint sr) {
    if (!gEngine) return JNI_FALSE; mdaw::Analyzer& an = gEngine->analyzer();
    if (seconds <= 0) { an.cap.store(nullptr); return JNI_TRUE; }
    static float* buf = nullptr; static int lenAlloc = 0; gCapSr = sr > 0 ? sr : 48000; int need = seconds * gCapSr;
    if (buf == nullptr || need > lenAlloc) { an.cap.store(nullptr); buf = new (std::nothrow) float[(size_t)need * 2]; if (!buf) return JNI_FALSE; lenAlloc = need; std::memset(buf, 0, sizeof(float) * (size_t)need * 2); }
    an.capPos.store(0); an.capLen.store(need); an.cap.store(buf); return JNI_TRUE;
}
JF(void, audioFeatures)(JNIEnv* env, jobject, jfloatArray pcm, jint frames, jint channels, jint rate, jfloatArray out16) {
    if (!pcm || !out16 || env->GetArrayLength(out16) < 16) return;
    FA p(env, pcm); float tmp[16] = {};
    mdaw::meters::audioFeatures(p.p, std::min((int)frames, (int)env->GetArrayLength(pcm) / std::max(1, (int)channels)), channels, rate, tmp);
    jfloat* o = env->GetFloatArrayElements(out16, nullptr); for (int i = 0; i < 16; i++) o[i] = tmp[i]; env->ReleaseFloatArrayElements(out16, o, 0);
}
JF(jfloat, audioSimilarity)(JNIEnv* env, jobject, jfloatArray a, jfloatArray b) {
    if (!a || !b || env->GetArrayLength(a) < 16 || env->GetArrayLength(b) < 16) return 0.f;
    FA fa(env, a), fb(env, b); return mdaw::meters::audioSimilarity(fa.p, fb.p);
}
JF(jint, metersSave)(JNIEnv* env, jobject, jstring path, jfloat seconds) {
    if (!gEngine) return -1; const char* p = env->GetStringUTFChars(path, nullptr); int n = mdaw::meters::saveCapture(gEngine->analyzer(), p, seconds, gCapSr); env->ReleaseStringUTFChars(path, p); return n;
}

#include "Params.h"
// ================= Tree Arrangement =================
JF(jboolean, setSections)(JNIEnv* env, jobject, jfloatArray data, jint count) {
    if (!gEngine) return JNI_FALSE; FA a(env, data); return gEngine->setSections(a.p, count) ? JNI_TRUE : JNI_FALSE;
}
// action: 0 on/off (a = 0/1), 1 launch, 2 queue, 3 branch, 4 fill (a = node, b = held), 5 stop
JF(void, sectionCmd)(JNIEnv*, jobject, jint action, jint a, jint b) {
    if (!gEngine) return;
    switch (action) {
        case 0: gEngine->cmd(mdaw::OP_SEC_ON, a, b, 0, 0, 0); break;
        case 1: gEngine->cmd(mdaw::OP_SEC_LAUNCH, a, 0, 0, 0, 0); break;
        case 2: gEngine->cmd(mdaw::OP_SEC_QUEUE, a, 0, 0, 0, 0); break;
        case 3: gEngine->cmd(mdaw::OP_SEC_BRANCH, a, 0, 0, 0, 0); break;
        case 4: gEngine->cmd(mdaw::OP_SEC_FILL, a, b, 0, 0, 0); break;
        case 5: gEngine->cmd(mdaw::OP_SEC_STOP, 0, 0, 0, 0, 0); break;
    }
}
JF(void, sectionState)(JNIEnv* env, jobject, jfloatArray out) { if (!gEngine || env->GetArrayLength(out) < 4) return; FA o(env, out); gEngine->getSectionState(o.p); }

// Аудио клипа (interleaved стерео, 48 кГц) для сохранения в WAV проекта; null, если клип не аудио
JF(jfloatArray, clipAudio)(JNIEnv* env, jobject, jint t, jint s, jint frames) {
    if (!gEngine || frames <= 0) return nullptr;
    std::vector<float> tmp((size_t)frames * 2); int n = gEngine->copyClipAudio(t, s, tmp.data(), frames); if (n <= 0) return nullptr;
    jfloatArray r = env->NewFloatArray(n * 2); env->SetFloatArrayRegion(r, 0, n * 2, tmp.data()); return r;
}

JF(jstring, paramHint)(JNIEnv* env, jobject, jint scope, jint idx, jboolean ru) {
    const mdaw::params::Desc* d = mdaw::params::find(scope, idx); return env->NewStringUTF(d ? mdaw::params::hintText(*d, ru == JNI_TRUE) : "");
}

// ================= Audio -> MIDI =================
#include "AudioToMidi.h"
// mode: 0 мелодия, 1 ударные. Возвращает число нот; out: (start, len, pitch, vel) на ноту, старт/длина в долях клипа.
JF(jint, audioToMidi)(JNIEnv* env, jobject, jint t, jint s, jint frames, jfloat lenBeats, jint mode, jfloat sens, jfloat grid, jint mask, jfloatArray out) {
    if (!gEngine || frames < 2048 || lenBeats <= 0.f) return 0;
    std::vector<float> st((size_t)frames * 2); int n = gEngine->copyClipAudio(t, s, st.data(), frames); if (n < 2048) return 0;
    std::vector<float> l(n), r(n); for (int i = 0; i < n; i++) { l[i] = st[2 * i]; r[i] = st[2 * i + 1]; }
    mdaw::a2m::Opts o; o.lenBeats = lenBeats; o.sens = sens; o.grid = grid; o.scaleMask = mask;
    std::vector<mdaw::a2m::Note> v = mode == 1 ? mdaw::a2m::drums(l.data(), r.data(), n, 48000, o) : mdaw::a2m::melody(l.data(), r.data(), n, 48000, o);
    int cap = env->GetArrayLength(out) / 4; int cnt = std::min((int)v.size(), cap); FA f(env, out);
    for (int i = 0; i < cnt; i++) { f.p[4 * i] = v[i].start; f.p[4 * i + 1] = v[i].len; f.p[4 * i + 2] = (float)v[i].pitch; f.p[4 * i + 3] = (float)v[i].vel; }
    return cnt;
}

#include <algorithm>
#include <cmath>
#include "MidiFile.h"
// Разбирает .mid: out[0] = число нот, out[1] = длина в долях (вверх до целого такта), out[2] = bpm, далее четвёрки (start, len, pitch, vel), до 512 нот (out >= 3 + 4*512). Возвращает число нот или -1.
JF(jint, midiParse)(JNIEnv* env, jobject, jbyteArray data, jfloatArray out) {
    int n = env->GetArrayLength(data); std::vector<uint8_t> d((size_t)n);
    if (n > 0) env->GetByteArrayRegion(data, 0, n, (jbyte*)d.data());
    smf::Song s; if (!smf::parse(d, s)) return -1;
    std::sort(s.notes.begin(), s.notes.end(), [](const smf::Note& a, const smf::Note& b) { return a.start < b.start; });
    FA o(env, out); int cap = std::min(512, (env->GetArrayLength(out) - 3) / 4); int cnt = std::min((int)s.notes.size(), cap);
    double end = 0; for (int i = 0; i < cnt; i++) { const smf::Note& q = s.notes[i]; o.p[3 + 4 * i] = (float)q.start; o.p[4 + 4 * i] = (float)q.len; o.p[5 + 4 * i] = (float)q.pitch; o.p[6 + 4 * i] = (float)q.vel; end = std::max(end, q.start + q.len); }
    o.p[0] = (float)cnt; o.p[1] = (float)(std::max(1.0, std::ceil(end / 4.0 - 1e-6)) * 4.0); o.p[2] = (float)s.bpm; return cnt;
}
// Собирает Standard MIDI File (Type 1). notes: (track, start, len, pitch, vel) на ноту, старт/длина в долях; names/channels - по дорожкам.
JF(jbyteArray, midiBuild)(JNIEnv* env, jobject, jdouble bpm, jint tsNum, jint tsDen, jstring title, jobjectArray names, jintArray channels, jfloatArray notes, jint count) {
    smf::Song s; s.bpm = bpm; s.tsNum = tsNum; s.tsDen = tsDen;
    const char* tt = env->GetStringUTFChars(title, nullptr); s.title = tt; env->ReleaseStringUTFChars(title, tt);
    int nt = env->GetArrayLength(names); jint* ch = env->GetIntArrayElements(channels, nullptr);
    for (int i = 0; i < nt; i++) { jstring js = (jstring)env->GetObjectArrayElement(names, i); const char* c = env->GetStringUTFChars(js, nullptr);
        smf::Track tr; tr.name = c; tr.channel = ch[i]; s.tracks.push_back(tr); env->ReleaseStringUTFChars(js, c); env->DeleteLocalRef(js); }
    env->ReleaseIntArrayElements(channels, ch, JNI_ABORT);
    { FA f(env, notes); int n = std::min((int)count, env->GetArrayLength(notes) / 5);
      for (int i = 0; i < n; i++) { const float* q = f.p + 5 * i; s.notes.push_back({(int)q[0], q[1], q[2], (int)q[3], (int)q[4]}); } }
    std::vector<uint8_t> b = smf::build(s); jbyteArray o = env->NewByteArray((jsize)b.size()); env->SetByteArrayRegion(o, 0, (jsize)b.size(), (const jbyte*)b.data()); return o;
}

#include "MidiMap.h"
static midimap::Mapper gMidiMap;
static std::atomic<int> gMidiTrack{-1};
static std::atomic<int> gMidiLastCc{-1};
JF(void, midiSetTrack)(JNIEnv*, jobject, jint t) { gMidiTrack.store(t); }
// Вызывается из потока MidiReceiver. Возвращает midimap::Kind (3 = Param, 4 = Learned: привязка создана).
static inline int handleMidiMsg(int status, int d1, int d2) {
    if (!gEngine) return 0;
    midimap::Out o = gMidiMap.handle((uint8_t)status, (uint8_t)d1, (uint8_t)d2); int t = gMidiTrack.load();
    switch (o.kind) {
        case midimap::NoteOn: if (t >= 0) gEngine->cmd(mdaw::OP_NOTE_ON, t, o.a, o.b, 0, 0); break;
        case midimap::NoteOff: if (t >= 0) gEngine->cmd(mdaw::OP_NOTE_OFF, t, o.a, 0, 0, 0); break;
        case midimap::AllOff: gEngine->cmd(mdaw::OP_ALL_OFF, 0, 0, 0, 0, 0); break;
        case midimap::Param: tdaw_param_set_norm(reinterpret_cast<TdawEngine*>(gEngine.get()), o.id, o.norm); gMidiLastCc.store(o.a); break;
        case midimap::Learned: tdaw_param_set_norm(reinterpret_cast<TdawEngine*>(gEngine.get()), o.id, o.norm); gMidiLastCc.store(o.a); break;
        default: break;
    }
    return (int)o.kind;
}
JF(jint, midiIn)(JNIEnv*, jobject, jint status, jint d1, jint d2) { return (jint)handleMidiMsg(status, d1, d2); }
JF(jint, midiLastCc)(JNIEnv*, jobject) { return gMidiLastCc.exchange(-1); }
JF(void, midiLearn)(JNIEnv*, jobject, jint id) { if (id == 0) gMidiMap.cancelLearn(); else gMidiMap.learn((uint32_t)id); }
JF(jint, midiLearning)(JNIEnv*, jobject) { return (jint)gMidiMap.learning(); }
JF(void, midiBind)(JNIEnv*, jobject, jint ch, jint cc, jint id) { gMidiMap.bind(ch, cc, (uint32_t)id); }
JF(void, midiUnbindId)(JNIEnv*, jobject, jint id) { gMidiMap.unbindId((uint32_t)id); }
JF(void, midiMapClear)(JNIEnv*, jobject) { gMidiMap.clear(); }
JF(jint, midiMapList)(JNIEnv* env, jobject, jintArray out) {
    jint* p = env->GetIntArrayElements(out, nullptr); int n = gMidiMap.list(p, env->GetArrayLength(out)); env->ReleaseIntArrayElements(out, p, 0); return n;
}
JF(jint, paramId)(JNIEnv*, jobject, jint scope, jint obj, jint idx) { return (jint)tdaw_param_id(scope, obj, idx); }
JF(jint, paramCount)(JNIEnv*, jobject, jint scope) { return tdaw_param_count(scope); }
JF(jstring, paramName)(JNIEnv* env, jobject, jint scope, jint index) { TdawParamInfo i; return env->NewStringUTF(tdaw_param_info(scope, index, &i) ? i.name : ""); }
JF(jint, paramIdx)(JNIEnv*, jobject, jint scope, jint index) { TdawParamInfo i; return tdaw_param_info(scope, index, &i) ? i.idx : -1; }

// Транзиенты клипа для режима Beats и отрисовки маркеров: detect - пересчёт (UI-поток), get - текущие позиции в кадрах исходника.
JF(jboolean, detectTransients)(JNIEnv*, jobject, jint t, jint s, jfloat sens) { return gEngine && gEngine->detectTransients(t, s, sens) ? JNI_TRUE : JNI_FALSE; }
JF(jint, getTransients)(JNIEnv* env, jobject, jint t, jint s, jfloatArray out) {
    if (!gEngine) return 0; FA o(env, out); return gEngine->getTransients(t, s, o.p, env->GetArrayLength(out));
}

JF(jboolean, cropClip)(JNIEnv*, jobject, jint t, jint s) { return gEngine && gEngine->cropClip(t, s) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, duplicateLoop)(JNIEnv*, jobject, jint t, jint s) { return gEngine && gEngine->duplicateLoop(t, s) ? JNI_TRUE : JNI_FALSE; }
JF(jboolean, swapClips)(JNIEnv*, jobject, jint t, jint s, jint t2, jint s2) { return gEngine && gEngine->swapClips(t, s, t2, s2) ? JNI_TRUE : JNI_FALSE; }

// ---- Genome: Sample Evolve (блокирующий вызов из фонового потока Kotlin; аудио-поток не затрагивается)
namespace { mdaw::gn::EvolveCtl gGnCtl; std::atomic<bool> gGnBusy{false}; }
JF(jint, genomeEvolve)(JNIEnv* env, jobject, jfloatArray target, jint n, jint sr, jfloatArray start, jint seed, jint gens, jfloatArray outGenes, jfloatArray errHist) {
    if (gGnBusy.exchange(true)) return -1;
    int note = -1;
    if (n >= 2048 && gens > 0 && gens <= 200) {
        FA t(env, target); FA s(env, start); FA og(env, outGenes); FA eh(env, errHist);
        if (env->GetArrayLength(start) >= mdaw::gn::NG && env->GetArrayLength(outGenes) >= mdaw::gn::NG && env->GetArrayLength(errHist) >= gens) {
            gGnCtl.cancel = false; gGnCtl.progress = 0;
            note = mdaw::gn::evolve(t.p, n, (float)sr, s.p, (uint32_t)seed, gens, 16, og.p, eh.p, &gGnCtl);
        }
    }
    gGnBusy = false; return note;
}
JF(jint, genomeProgress)(JNIEnv*, jobject) { return gGnCtl.progress.load(); }
JF(void, genomeCancel)(JNIEnv*, jobject) { gGnCtl.cancel = true; }

/** MIDI Tools: op, ноты n×4, параметры, маска гаммы, длина клипа; результат в out (до cap нот), возвращает число нот. */
extern "C" JNIEXPORT jint JNICALL Java_com_minidaw_app_Native_midiTool(JNIEnv* env, jobject, jint op, jfloatArray data, jint n, jfloatArray prm, jint mask, jfloat clipLen, jfloatArray out) {
    jfloat* d = env->GetFloatArrayElements(data, nullptr); jfloat* p = env->GetFloatArrayElements(prm, nullptr); jfloat* o = env->GetFloatArrayElements(out, nullptr);
    const int cap = env->GetArrayLength(out) / 4; const int m = mdaw::mt::run(op, d, std::min(n, env->GetArrayLength(data) / 4), p, mask, clipLen, o, cap);
    env->ReleaseFloatArrayElements(out, o, 0); env->ReleaseFloatArrayElements(prm, p, JNI_ABORT); env->ReleaseFloatArrayElements(data, d, JNI_ABORT);
    return m;
}

// ---- Harmony Engine / Capture MIDI
#include "Harmony.h"
/** Название аккорда по высотам (пусто, если не распознан). */
JF(jstring, harmDetect)(JNIEnv* env, jobject, jintArray pitches, jint n, jboolean flats) {
    jint* p = env->GetIntArrayElements(pitches, nullptr); const int m = std::min((int)n, (int)env->GetArrayLength(pitches));
    mdaw::hm::Detected d = mdaw::hm::detect(p, m, flats); env->ReleaseIntArrayElements(pitches, p, JNI_ABORT);
    return env->NewStringUTF(d.ok ? d.name : "");
}
/** Тональность по 12 весам классов высот: root + 16 * scale (0 мажор, 1 минор). */
JF(jint, harmKey)(JNIEnv* env, jobject, jfloatArray hist) {
    jfloat* h = env->GetFloatArrayElements(hist, nullptr); int r = 0, s = 0; mdaw::hm::detectKey(h, r, s); env->ReleaseFloatArrayElements(hist, h, JNI_ABORT); return r + 16 * s;
}
/** Высоты аккорда пэда; возвращает число нот (с учётом расположения, без голосоведения). */
JF(jint, harmPad)(JNIEnv* env, jobject, jint root, jint scale, jint ext, jboolean borrow, jint pad, jint voicing, jintArray out) {
    int c[mdaw::hm::MAXN]; int n = mdaw::hm::chordForPad(root, scale, borrow, pad, ext, c); mdaw::hm::applyVoicing(c, n, voicing);
    jint* o = env->GetIntArrayElements(out, nullptr); const int m = std::min(n, (int)env->GetArrayLength(out)); for (int i = 0; i < m; i++) o[i] = c[i]; env->ReleaseIntArrayElements(out, o, 0); return m;
}
/** spec: root, scale, ext, voicing, mode, arpDir, rate, strumMs, voiceLead, borrowed, gate, bpm, beatsPerChord. pads: 8 слотов (-1 пусто). */
JF(jint, harmExport)(JNIEnv* env, jobject, jfloatArray spec, jintArray pads, jfloatArray out) {
    jfloat* s = env->GetFloatArrayElements(spec, nullptr); jint* p = env->GetIntArrayElements(pads, nullptr); jfloat* o = env->GetFloatArrayElements(out, nullptr);
    mdaw::hm::ExportSpec sp{ (int)s[0], (int)s[1], (int)s[2], (int)s[3], (int)s[4], (int)s[5], (int)s[6], (int)s[7], s[8] > 0.5f, s[9] > 0.5f, s[10], s[11], (int)s[12] };
    const int n = mdaw::hm::exportProgression(sp, p, std::min(8, (int)env->GetArrayLength(pads)), o, env->GetArrayLength(out) / 4);
    env->ReleaseFloatArrayElements(out, o, 0); env->ReleaseIntArrayElements(pads, p, JNI_ABORT); env->ReleaseFloatArrayElements(spec, s, JNI_ABORT); return n;
}
/** Capture MIDI: ноты дорожки из кольца в виде [start,len,pitch,vel]; lenOut[0] = длина клипа в долях. */
JF(jint, captureCommit)(JNIEnv*, jobject, jint trk, jint slot, jboolean overdub) { return gEngine ? gEngine->captureCommit(trk, slot, overdub != JNI_FALSE) : 0; }
JF(jint, captureGet)(JNIEnv* env, jobject, jint trk, jfloatArray out, jfloatArray lenOut) {
    if (!gEngine) return 0; jfloat* o = env->GetFloatArrayElements(out, nullptr); float L = 0.f;
    const int n = gEngine->captureGet(trk, o, env->GetArrayLength(out) / 4, &L); env->ReleaseFloatArrayElements(out, o, 0);
    jfloat* l = env->GetFloatArrayElements(lenOut, nullptr); l[0] = L; env->ReleaseFloatArrayElements(lenOut, l, 0); return n;
}

JF(jint, harmLast)(JNIEnv* env, jobject, jint trk, jintArray out) {
    if (!gEngine) return 0; jint* o = env->GetIntArrayElements(out, nullptr); int tmp[mdaw::hm::MAXN];
    const int n = gEngine->harmLast(trk, tmp, std::min((int)mdaw::hm::MAXN, (int)env->GetArrayLength(out))); for (int i = 0; i < n; i++) o[i] = tmp[i];
    env->ReleaseIntArrayElements(out, o, 0); return n;
}

JF(jint, harmStepGet)(JNIEnv* env, jobject, jint trk, jfloatArray out64) {
    if (!gEngine || !out64 || env->GetArrayLength(out64) < 51) return 0;
    float tmp[64] = {}; int n = gEngine->harmStepGet(trk, tmp);
    jfloat* o = env->GetFloatArrayElements(out64, nullptr);
    for (int i = 0; i < n; i++) o[i] = tmp[i];
    env->ReleaseFloatArrayElements(out64, o, 0); return n;
}

JF(jint, modStepGet)(JNIEnv* env, jobject, jint trk, jint slot, jfloatArray out20) {
    if (!gEngine || !out20 || env->GetArrayLength(out20) < 18) return 0;
    float tmp[20] = {}; int n = gEngine->modStepGet(trk, slot, tmp);
    jfloat* o = env->GetFloatArrayElements(out20, nullptr);
    for (int i = 0; i < n; i++) o[i] = tmp[i];
    env->ReleaseFloatArrayElements(out20, o, 0); return n;
}

JF(jboolean, gravScope)(JNIEnv* env, jobject, jint trk, jint fxSlot, jfloatArray out8) {
    if (!gEngine || !out8 || env->GetArrayLength(out8) < 8) return JNI_FALSE;
    float tmp[8] = {};
    if (!gEngine->getGravScope(trk, fxSlot, tmp)) return JNI_FALSE;
    jfloat* o = env->GetFloatArrayElements(out8, nullptr);
    for (int i = 0; i < 8; i++) o[i] = tmp[i];
    env->ReleaseFloatArrayElements(out8, o, 0);
    return JNI_TRUE;
}
JF(jstring, gravPresetName)(JNIEnv* env, jobject, jint idx) {
    char buf[64] = {}; mdaw::gravPresetName(idx, buf, sizeof(buf));
    return env->NewStringUTF(buf);
}
JF(jint, gravPresetBank)(JNIEnv*, jobject, jint idx) { return mdaw::gravPresetBank(idx); }
JF(jint, gravPresetCount)(JNIEnv*, jobject) { return mdaw::GRAV_PRESET_TOTAL; }

JF(void, sceneState)(JNIEnv* env, jobject, jfloatArray out259) {
    if (!gEngine || !out259 || env->GetArrayLength(out259) < 259) return;
    float tmp[259] = {};
    gEngine->getSceneState(tmp);
    jfloat* o = env->GetFloatArrayElements(out259, nullptr);
    for (int i = 0; i < 259; i++) o[i] = tmp[i];
    env->ReleaseFloatArrayElements(out259, o, 0);
}

JF(void, uiEqGeom)(JNIEnv* env, jobject, jfloatArray preDb, jfloatArray postDb, jfloatArray tele, jint selBand, jfloat rangeDb, jfloat w, jfloat h, jfloatArray out1312) {
    if (!preDb || !postDb || !tele || !out1312) return;
    if (env->GetArrayLength(preDb) < 160 || env->GetArrayLength(postDb) < 160 || env->GetArrayLength(tele) < 3296 || env->GetArrayLength(out1312) < 1312) return;
    jfloat* pre = env->GetFloatArrayElements(preDb, nullptr);
    jfloat* post = env->GetFloatArrayElements(postDb, nullptr);
    jfloat* tl = env->GetFloatArrayElements(tele, nullptr);
    jfloat* out = env->GetFloatArrayElements(out1312, nullptr);
    float freqs[16]{}, gains[16]{}, used[16]{};
    for (int b = 0; b < 16; b++) {
        const int base = 16 + b * 10;
        used[b] = tl[base + 0];
        freqs[b] = tl[base + 3];
        gains[b] = tl[base + 4];
    }
    mdaw::uigeom::buildEqGeometry(pre, post, tl + 576, tl + 736, freqs, gains, used, selBand, rangeDb, w, h, out);
    env->ReleaseFloatArrayElements(out1312, out, 0);
    env->ReleaseFloatArrayElements(tele, tl, JNI_ABORT);
    env->ReleaseFloatArrayElements(postDb, post, JNI_ABORT);
    env->ReleaseFloatArrayElements(preDb, pre, JNI_ABORT);
}

JF(void, uiWaveEnv)(JNIEnv* env, jobject, jfloatArray peaks, jint bins, jfloat x0, jfloat w, jfloat yTop, jfloat h, jfloat gain, jfloatArray out) {
    if (!peaks || !out || bins <= 0) return;
    if (env->GetArrayLength(peaks) < bins * 2 || env->GetArrayLength(out) < bins * 3) return;
    jfloat* pk = env->GetFloatArrayElements(peaks, nullptr);
    jfloat* o = env->GetFloatArrayElements(out, nullptr);
    mdaw::uigeom::buildWaveEnvelope(pk, bins, x0, w, yTop, h, gain, o);
    env->ReleaseFloatArrayElements(out, o, 0);
    env->ReleaseFloatArrayElements(peaks, pk, JNI_ABORT);
}

JF(jfloat, uiFreqNorm)(JNIEnv*, jobject, jfloat f) { return mdaw::uigeom::freqToNorm(f); }
JF(jfloat, uiNormFreq)(JNIEnv*, jobject, jfloat n) { return mdaw::uigeom::normToFreq(n); }
JF(jfloat, uiSnapBeat)(JNIEnv*, jobject, jfloat beat, jfloat grid, jboolean triplet) { return mdaw::uigeom::snapBeat(beat, grid, triplet == JNI_TRUE); }
JF(jint, uiSnapScale)(JNIEnv*, jobject, jint pitch, jint root, jint scaleMask) { return mdaw::uigeom::snapPitchToScale(pitch, root, scaleMask); }

JF(jint, uiTrimPlaces)(JNIEnv* env, jobject, jfloatArray inArr, jint count, jint tid, jfloat s0, jfloat s1, jfloatArray outArr) {
    if (!inArr || !outArr || count <= 0) return 0;
    const int maxOut = env->GetArrayLength(outArr) / 10;
    if (env->GetArrayLength(inArr) < count * 10 || maxOut <= 0) return 0;
    jfloat* pi = env->GetFloatArrayElements(inArr, nullptr);
    jfloat* po = env->GetFloatArrayElements(outArr, nullptr);
    const int n = mdaw::uigeom::trimPlaces(pi, count, maxOut, tid, s0, s1, po);
    env->ReleaseFloatArrayElements(outArr, po, 0);
    env->ReleaseFloatArrayElements(inArr, pi, JNI_ABORT);
    return n;
}

JF(jstring, presetEncode)(JNIEnv* env, jobject, jint trk, jint slot, jint kind, jstring jname) {
    if (!gEngine) return env->NewStringUTF("{}");
    const char* nm = jname ? env->GetStringUTFChars(jname, nullptr) : "Preset";
    std::string res = mdaw::preset::encode(*gEngine, trk, slot, kind, nm);
    if (jname) env->ReleaseStringUTFChars(jname, nm);
    return env->NewStringUTF(res.c_str());
}

JF(jboolean, presetDecode)(JNIEnv* env, jobject, jint trk, jint slot, jint kind, jstring jjson) {
    if (!gEngine || !jjson) return JNI_FALSE;
    const char* js = env->GetStringUTFChars(jjson, nullptr);
    bool ok = mdaw::preset::decode(*gEngine, trk, slot, kind, js ? js : "");
    env->ReleaseStringUTFChars(jjson, js);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JF(void, uiFilterCurve)(JNIEnv* env, jobject, jfloat p0, jfloat p1, jfloat p2, jfloat h, jfloatArray out121) {
    if (!out121 || env->GetArrayLength(out121) < 121) return;
    jfloat* o = env->GetFloatArrayElements(out121, nullptr);
    mdaw::uigeom::buildFilterCurve(p0, p1, p2, h, o);
    env->ReleaseFloatArrayElements(out121, o, 0);
}

JF(void, uiRackEqCurve)(JNIEnv* env, jobject, jfloat p0, jfloat p1, jfloat p2, jfloat p3, jfloat p4, jfloat w, jfloat h, jfloatArray out127) {
    if (!out127 || env->GetArrayLength(out127) < 127) return;
    jfloat* o = env->GetFloatArrayElements(out127, nullptr);
    mdaw::uigeom::buildRackEqCurve(p0, p1, p2, p3, p4, w, h, o);
    env->ReleaseFloatArrayElements(out127, o, 0);
}

JF(jfloat, uiWarpMap)(JNIEnv* env, jobject, jfloatArray mk, jint count, jfloat start, jfloat cb) {
    if (!mk || count <= 0 || env->GetArrayLength(mk) < count * 2) return start + cb;
    jfloat* pm = env->GetFloatArrayElements(mk, nullptr);
    float r = mdaw::uigeom::warpMapSorted(pm, count, start, cb);
    env->ReleaseFloatArrayElements(mk, pm, JNI_ABORT);
    return r;
}

JF(jfloat, uiWarpInv)(JNIEnv* env, jobject, jfloatArray mk, jint count, jfloat start, jfloat sb) {
    if (!mk || count <= 0 || env->GetArrayLength(mk) < count * 2) return sb - start;
    jfloat* pm = env->GetFloatArrayElements(mk, nullptr);
    float r = mdaw::uigeom::warpInvSorted(pm, count, start, sb);
    env->ReleaseFloatArrayElements(mk, pm, JNI_ABORT);
    return r;
}

JF(jfloat, uiGridStep)(JNIEnv*, jobject, jfloat ppb) { return mdaw::uigeom::gridStepBeats(ppb); }

JF(jfloat, uiParseBeat)(JNIEnv* env, jobject, jstring raw) {
    if (!raw) return -1.f;
    const char* s = env->GetStringUTFChars(raw, nullptr);
    float r = mdaw::uigeom::parseBeatText(s);
    env->ReleaseStringUTFChars(raw, s);
    return r;
}

JF(jint, uiAutoShape)(JNIEnv* env, jobject, jint shapeIdx, jfloat lo, jfloat s0, jfloat e0, jfloatArray outPts) {
    if (!outPts || env->GetArrayLength(outPts) < 17 * 4) return 0;
    jfloat* o = env->GetFloatArrayElements(outPts, nullptr);
    int n = mdaw::uigeom::buildAutoShape(shapeIdx, lo, s0, e0, o);
    env->ReleaseFloatArrayElements(outPts, o, 0);
    return n;
}

JF(jint, uiSplitPlaces)(JNIEnv* env, jobject, jfloatArray inArr, jint count, jint trackId, jfloat at, jboolean autoFade, jfloatArray outArr) {
    if (!inArr || !outArr || count <= 0) return 0;
    const int maxOut = env->GetArrayLength(outArr) / 10;
    if (env->GetArrayLength(inArr) < count * 10 || maxOut <= 0) return 0;
    jfloat* pi = env->GetFloatArrayElements(inArr, nullptr);
    jfloat* po = env->GetFloatArrayElements(outArr, nullptr);
    int n = mdaw::uigeom::splitPlacesAtBeat(pi, count, maxOut, trackId, at, autoFade == JNI_TRUE, po);
    env->ReleaseFloatArrayElements(outArr, po, 0);
    env->ReleaseFloatArrayElements(inArr, pi, JNI_ABORT);
    return n;
}

JF(jint, uiTrimOverlappedPlaces)(JNIEnv* env, jobject, jfloatArray inArr, jint count, jint keepIdx, jboolean autoFade, jfloatArray outArr) {
    if (!inArr || !outArr || count <= 0) return 0;
    const int maxOut = env->GetArrayLength(outArr) / 10;
    if (env->GetArrayLength(inArr) < count * 10 || maxOut <= 0) return 0;
    jfloat* pi = env->GetFloatArrayElements(inArr, nullptr);
    jfloat* po = env->GetFloatArrayElements(outArr, nullptr);
    int n = mdaw::uigeom::trimOverlappedPlaces(pi, count, maxOut, keepIdx, autoFade == JNI_TRUE, po);
    env->ReleaseFloatArrayElements(outArr, po, 0);
    env->ReleaseFloatArrayElements(inArr, pi, JNI_ABORT);
    return n;
}

JF(jint, uiBuildAutoPoly)(JNIEnv* env, jobject, jfloatArray ptsArr, jint count, jfloat maxBeat, jfloatArray outBV) {
    if (!ptsArr || !outBV || count <= 0) return 0;
    const int maxOut = env->GetArrayLength(outBV) / 2;
    if (env->GetArrayLength(ptsArr) < count * 4 || maxOut < 3) return 0;
    jfloat* pi = env->GetFloatArrayElements(ptsArr, nullptr);
    jfloat* po = env->GetFloatArrayElements(outBV, nullptr);
    int n = mdaw::uigeom::buildAutoPoly(pi, count, maxBeat, po, maxOut);
    env->ReleaseFloatArrayElements(outBV, po, 0);
    env->ReleaseFloatArrayElements(ptsArr, pi, JNI_ABORT);
    return n;
}

JF(void, uiHitAutoLane)(JNIEnv* env, jobject, jfloatArray ptsArr, jint count, jfloat beat, jintArray outHit2) {
    if (!outHit2 || env->GetArrayLength(outHit2) < 2) return;
    int res[2] = {-1, -1};
    if (ptsArr && count > 0 && env->GetArrayLength(ptsArr) >= count * 4) {
        jfloat* pi = env->GetFloatArrayElements(ptsArr, nullptr);
        mdaw::uigeom::hitAutoLane(pi, count, beat, res);
        env->ReleaseFloatArrayElements(ptsArr, pi, JNI_ABORT);
    }
    env->SetIntArrayRegion(outHit2, 0, 2, res);
}

JF(void, uiBuildCompCurve)(JNIEnv* env, jobject, jfloat p0, jfloat p1, jfloat kneeDb, jint subMode, jfloat h, jfloatArray outY41) {
    if (!outY41 || env->GetArrayLength(outY41) < 41) return;
    jfloat* po = env->GetFloatArrayElements(outY41, nullptr);
    mdaw::uigeom::buildCompCurve(p0, p1, kneeDb, subMode, h, po);
    env->ReleaseFloatArrayElements(outY41, po, 0);
}

JF(void, uiBuildAdsrPreview)(JNIEnv* env, jobject, jfloat a, jfloat d, jfloat s, jfloat r, jfloat w, jfloat h, jfloat pad, jfloatArray outXY10) {
    if (!outXY10 || env->GetArrayLength(outXY10) < 10) return;
    jfloat* po = env->GetFloatArrayElements(outXY10, nullptr);
    mdaw::uigeom::buildAdsrPreview(a, d, s, r, w, h, pad, po);
    env->ReleaseFloatArrayElements(outXY10, po, 0);
}

JF(void, uiBuildWtMiniLayers)(JNIEnv* env, jobject, jfloat x0, jfloat tw, jfloat h, jfloat pos, jfloat warp, jfloatArray outXY518) {
    if (!outXY518 || env->GetArrayLength(outXY518) < 518) return;
    jfloat* po = env->GetFloatArrayElements(outXY518, nullptr);
    mdaw::uigeom::buildWtMiniLayers(x0, tw, h, pos, warp, po);
    env->ReleaseFloatArrayElements(outXY518, po, 0);
}

JF(jint, uiHitNote)(JNIEnv* env, jobject, jfloatArray notes3, jint count, jfloat beat, jint pitch, jfloat tol) {
    if (!notes3 || count <= 0 || env->GetArrayLength(notes3) < count * 3) return -1;
    jfloat* pn = env->GetFloatArrayElements(notes3, nullptr);
    int r = mdaw::uigeom::hitNote(pn, count, beat, pitch, tol);
    env->ReleaseFloatArrayElements(notes3, pn, JNI_ABORT);
    return r;
}

JF(jint, uiLassoNotes)(JNIEnv* env, jobject, jfloatArray notes3, jint count, jintArray rowOf128, jfloat bw, jfloat sx, jfloat rh, jfloat sy,
                       jfloat l, jfloat t, jfloat r, jfloat b, jintArray outIdx) {
    if (!notes3 || !rowOf128 || !outIdx || count <= 0) return 0;
    const int maxOut = env->GetArrayLength(outIdx);
    if (env->GetArrayLength(notes3) < count * 3 || env->GetArrayLength(rowOf128) < 128 || maxOut <= 0) return 0;
    jfloat* pn = env->GetFloatArrayElements(notes3, nullptr);
    jint* pr = env->GetIntArrayElements(rowOf128, nullptr);
    jint* po = env->GetIntArrayElements(outIdx, nullptr);
    int n = mdaw::uigeom::lassoNotes(pn, count, pr, bw, sx, rh, sy, l, t, r, b, po, maxOut);
    env->ReleaseIntArrayElements(outIdx, po, 0);
    env->ReleaseIntArrayElements(rowOf128, pr, JNI_ABORT);
    env->ReleaseFloatArrayElements(notes3, pn, JNI_ABORT);
    return n;
}

JF(void, uiWarpedWaveCols)(JNIEnv* env, jobject, jfloatArray mkArr, jint mkCount, jfloatArray waveArr, jint nb,
                           jint fa, jint fb, jfloat srcFpb, jfloat vs, jfloat ppb, jfloat len, jint widthPx, jfloatArray outMinMax2) {
    if (!outMinMax2 || widthPx <= 0 || env->GetArrayLength(outMinMax2) < widthPx * 2) return;
    jfloat* pm = (mkArr && mkCount > 0 && env->GetArrayLength(mkArr) >= mkCount * 2) ? env->GetFloatArrayElements(mkArr, nullptr) : nullptr;
    jfloat* pw = (waveArr && nb > 0 && env->GetArrayLength(waveArr) >= nb * 2) ? env->GetFloatArrayElements(waveArr, nullptr) : nullptr;
    jfloat* po = env->GetFloatArrayElements(outMinMax2, nullptr);
    mdaw::uigeom::buildWarpedWaveCols(pm, pm ? mkCount : 0, pw, pw ? nb : 0, fa, fb, srcFpb, vs, ppb, len, widthPx, po);
    env->ReleaseFloatArrayElements(outMinMax2, po, 0);
    if (pw) env->ReleaseFloatArrayElements(waveArr, pw, JNI_ABORT);
    if (pm) env->ReleaseFloatArrayElements(mkArr, pm, JNI_ABORT);
}

JF(jstring, sessionMasterJson)(JNIEnv* env, jobject) {
    if (!gEngine) return env->NewStringUTF("{}");
    return env->NewStringUTF(mdaw::sjson::masterJson(*gEngine).c_str());
}

JF(jstring, sessionTrackJson)(JNIEnv* env, jobject, jint trk) {
    if (!gEngine) return env->NewStringUTF("{}");
    return env->NewStringUTF(mdaw::sjson::trackCoreJson(*gEngine, trk).c_str());
}

JF(jstring, sessionClipNotesJson)(JNIEnv* env, jobject, jint trk, jint scene) {
    if (!gEngine) return env->NewStringUTF("[]");
    return env->NewStringUTF(mdaw::sjson::clipNotesJson(*gEngine, trk, scene).c_str());
}
JF(void, sessionApplyMaster)(JNIEnv* env, jobject, jstring j) {
    if (!gEngine || !j) return;
    const char* s = env->GetStringUTFChars(j, nullptr);
    mdaw::sjson::applyMasterJson(*gEngine, s ? s : "");
    env->ReleaseStringUTFChars(j, s);
}
JF(jstring, sessionSeqToJson)(JNIEnv* env, jobject, jfloatArray dArr) {
    if (!dArr) return env->NewStringUTF("{\"lanes\":[]}");
    int n = env->GetArrayLength(dArr);
    jfloat* pd = env->GetFloatArrayElements(dArr, nullptr);
    std::string js = mdaw::sjson::seqToJson(pd, n);
    env->ReleaseFloatArrayElements(dArr, pd, JNI_ABORT);
    return env->NewStringUTF(js.c_str());
}

JF(void, sessionSeqFromJson)(JNIEnv* env, jobject, jstring jsStr, jfloatArray outPack) {
    if (!outPack || env->GetArrayLength(outPack) < 12417) return;
    const char* s = jsStr ? env->GetStringUTFChars(jsStr, nullptr) : "";
    jfloat* po = env->GetFloatArrayElements(outPack, nullptr);
    mdaw::sjson::seqFromJson(s ? s : "", po);
    env->ReleaseFloatArrayElements(outPack, po, 0);
    if (jsStr && s) env->ReleaseStringUTFChars(jsStr, s);
}

JF(jstring, sessionMidiMapToJson)(JNIEnv* env, jobject, jintArray bArr, jint count) {
    if (!bArr || count < 3 || env->GetArrayLength(bArr) < count) return env->NewStringUTF("[]");
    jint* pb = env->GetIntArrayElements(bArr, nullptr);
    std::string js = mdaw::sjson::midiMapToJson(pb, count);
    env->ReleaseIntArrayElements(bArr, pb, JNI_ABORT);
    return env->NewStringUTF(js.c_str());
}

JF(jint, sessionMidiMapFromJson)(JNIEnv* env, jobject, jstring jsStr, jintArray outRows5) {
    if (!jsStr || !outRows5) return 0;
    const int cap = env->GetArrayLength(outRows5);
    if (cap < 5) return 0;
    const char* s = env->GetStringUTFChars(jsStr, nullptr);
    std::vector<int> rows;
    int cnt = mdaw::sjson::midiMapFromJson(s ? s : "", rows);
    env->ReleaseStringUTFChars(jsStr, s);
    int copyInts = std::min((int)rows.size(), cap);
    if (copyInts > 0) env->SetIntArrayRegion(outRows5, 0, copyInts, rows.data());
    return copyInts / 5;
}

JF(jint, sessionApplyClipNotes)(JNIEnv* env, jobject, jint trk, jint sc, jstring nj, jfloat len) {
    if (!gEngine || !nj) return 0;
    const char* s = env->GetStringUTFChars(nj, nullptr);
    int n = mdaw::sjson::applyClipNotesJson(*gEngine, trk, sc, s ? s : "[]", len);
    env->ReleaseStringUTFChars(nj, s); return n;
}
JF(jstring, metaList)(JNIEnv* env, jobject, jint cat, jint idx) {
    return env->NewStringUTF(mdaw::meta::queryList(cat, idx).c_str());
}
JF(jstring, helpDescribe)(JNIEnv* env, jobject, jstring jkey, jboolean isRu) {
    const char* k = jkey ? env->GetStringUTFChars(jkey, nullptr) : "";
    std::string res = mdaw::help::describe(k ? k : "", isRu == JNI_TRUE);
    if (jkey) env->ReleaseStringUTFChars(jkey, k);
    return env->NewStringUTF(res.c_str());
}
JF(jstring, pfmtFx)(JNIEnv* env, jobject, jint type, jint idx, jfloat v) { return env->NewStringUTF(mdaw::pfmt::fmtFx(type, idx, v).c_str()); }
JF(jstring, pfmtSampler)(JNIEnv* env, jobject, jint idx, jfloat v) { return env->NewStringUTF(mdaw::pfmt::fmtSampler(idx, v).c_str()); }
JF(jstring, pfmtWt)(JNIEnv* env, jobject, jint idx, jfloat v) { return env->NewStringUTF(mdaw::pfmt::fmtWt(idx, v).c_str()); }
JF(jstring, pfmtCompLabel)(JNIEnv* env, jobject, jint cMode, jint idx, jstring fb) {
    const char* f = fb ? env->GetStringUTFChars(fb, nullptr) : "";
    std::string r = mdaw::pfmt::compLabel(cMode, idx, f);
    if (fb) env->ReleaseStringUTFChars(fb, f);
    return env->NewStringUTF(r.c_str());
}
JF(jstring, pfmtComp)(JNIEnv* env, jobject, jint cMode, jint idx, jfloat v) { return env->NewStringUTF(mdaw::pfmt::fmtComp(cMode, idx, v).c_str()); }
JF(jint, uiSnapPitch)(JNIEnv*, jobject, jint p, jint low, jint high, jint mask, jboolean lock) {
    return mdaw::uigeom::snapPitchToScale(p, low, high, mask, lock == JNI_TRUE);
}
JF(jint, uiRollRows)(JNIEnv* env, jobject, jintArray used, jint low, jint high, jint mask, jint mode, jintArray outRows) {
    if (!outRows || env->GetArrayLength(outRows) < (high - low)) return 0;
    int nu = used ? env->GetArrayLength(used) : 0;
    jint* pu = (used && nu > 0) ? env->GetIntArrayElements(used, nullptr) : nullptr;
    jint* po = env->GetIntArrayElements(outRows, nullptr);
    int n = mdaw::uigeom::buildRollRows(pu, nu, low, high, mask, mode, po);
    env->ReleaseIntArrayElements(outRows, po, 0);
    if (pu) env->ReleaseIntArrayElements(used, pu, JNI_ABORT);
    return n;
}
JF(jstring, pfmtFxEdit)(JNIEnv* env, jobject, jint type, jint idx, jfloat v, jfloatArray out6) {
    float b[6]{}; std::string u = mdaw::pfmt::fxEditSpec(type, idx, v, b);
    if (out6 && env->GetArrayLength(out6) >= 6) env->SetFloatArrayRegion(out6, 0, 6, b);
    return env->NewStringUTF(u.c_str());
}
JF(jfloat, pfmtFxInv)(JNIEnv*, jobject, jint type, jint idx, jfloat x) { return mdaw::pfmt::fxInvVal(type, idx, x); }
JF(jstring, notesToStrudel)(JNIEnv* env, jobject, jfloatArray n9, jint cnt, jfloat len) {
    if (!n9 || cnt <= 0) return env->NewStringUTF("note(\"~\")");
    jfloat* p = env->GetFloatArrayElements(n9, nullptr);
    std::string r = mdaw::pfmt::notesToStrudelSeq(p, cnt, len);
    env->ReleaseFloatArrayElements(n9, p, JNI_ABORT);
    return env->NewStringUTF(r.c_str());
}
JF(jfloat, uiMacroCurve)(JNIEnv*, jobject, jint curve, jfloat x) { return mdaw::uigeom::macroCurve(curve, x); }
JF(jint, uiFindModRoute)(JNIEnv* env, jobject, jfloatArray cfg, jint src, jint tgt, jint slot, jint param) {
    if (!cfg) return -1; int n = env->GetArrayLength(cfg); jfloat* p = env->GetFloatArrayElements(cfg, nullptr);
    int r = mdaw::uigeom::findModRoute(p, n, src, tgt, slot, param);
    env->ReleaseFloatArrayElements(cfg, p, JNI_ABORT); return r;
}
JF(jint, uiFreeModRoute)(JNIEnv* env, jobject, jfloatArray cfg) {
    if (!cfg) return -1; int n = env->GetArrayLength(cfg); jfloat* p = env->GetFloatArrayElements(cfg, nullptr);
    int r = mdaw::uigeom::findFreeModRoute(p, n);
    env->ReleaseFloatArrayElements(cfg, p, JNI_ABORT); return r;
}
JF(jint, uiKnobMods)(JNIEnv* env, jobject, jfloatArray cfg, jint tgt, jint slot, jint param, jfloat scale, jfloatArray out48) {
    if (!cfg || !out48 || env->GetArrayLength(out48) < 48) return 0;
    int n = env->GetArrayLength(cfg); jfloat* p = env->GetFloatArrayElements(cfg, nullptr);
    float b[48]{}; int cnt = mdaw::uigeom::collectKnobMods(p, n, tgt, slot, param, scale, b);
    env->ReleaseFloatArrayElements(cfg, p, JNI_ABORT);
    if (cnt > 0) env->SetFloatArrayRegion(out48, 0, cnt * 2, b);
    return cnt;
}
JF(jint, midiPreviewEvents)(JNIEnv* env, jobject, jfloatArray notes4, jint nNotes, jfloatArray out4) {
    if (!notes4 || !out4 || nNotes <= 0) return 0;
    jfloat* pn = env->GetFloatArrayElements(notes4, nullptr);
    int cap = std::min((int)nNotes, 512);
    std::vector<float> buf(cap * 8);
    int cnt = mdaw::pfmt::buildMidiPreviewEvents(pn, cap, buf.data());
    env->ReleaseFloatArrayElements(notes4, pn, JNI_ABORT);
    if (cnt > 0 && env->GetArrayLength(out4) >= cnt * 4) env->SetFloatArrayRegion(out4, 0, cnt * 4, buf.data());
    return cnt;
}
JF(jdouble, wavProbe)(JNIEnv* env, jobject, jstring jpath) {
    const char* p = jpath ? env->GetStringUTFChars(jpath, nullptr) : nullptr;
    double r = mdaw::wavio::probeSeconds(p);
    if (jpath) env->ReleaseStringUTFChars(jpath, p);
    return r;
}
JF(jfloatArray, wavDecode)(JNIEnv* env, jobject, jstring jpath, jint maxSec, jintArray meta3) {
    const char* p = jpath ? env->GetStringUTFChars(jpath, nullptr) : nullptr;
    std::vector<float> pcm; int meta[3]{};
    bool ok = mdaw::wavio::decodeFile(p, maxSec, pcm, meta);
    if (jpath) env->ReleaseStringUTFChars(jpath, p);
    if (!ok) return nullptr;
    if (meta3 && env->GetArrayLength(meta3) >= 3) env->SetIntArrayRegion(meta3, 0, 3, meta);
    jfloatArray out = env->NewFloatArray((jsize)pcm.size());
    if (out) env->SetFloatArrayRegion(out, 0, (jsize)pcm.size(), pcm.data());
    return out;
}
JF(jboolean, wavStream)(JNIEnv* env, jobject, jstring jwav, jstring jpl, jstring jpr, jfloatArray peaks2048, jintArray meta2) {
    const char* pw = jwav ? env->GetStringUTFChars(jwav, nullptr) : nullptr;
    const char* pl = jpl ? env->GetStringUTFChars(jpl, nullptr) : nullptr;
    const char* pr = jpr ? env->GetStringUTFChars(jpr, nullptr) : nullptr;
    float pk[2048]{}; int fr = 0, ch = 0;
    bool ok = mdaw::wavio::decodeToStream(pw, pl, pr, pk, fr, ch);
    if (jwav) env->ReleaseStringUTFChars(jwav, pw);
    if (jpl) env->ReleaseStringUTFChars(jpl, pl);
    if (jpr) env->ReleaseStringUTFChars(jpr, pr);
    if (!ok) return JNI_FALSE;
    if (peaks2048 && env->GetArrayLength(peaks2048) >= 2048) env->SetFloatArrayRegion(peaks2048, 0, 2048, pk);
    if (meta2 && env->GetArrayLength(meta2) >= 2) { int m[2] = {fr, ch}; env->SetIntArrayRegion(meta2, 0, 2, m); }
    return JNI_TRUE;
}
JF(jfloatArray, collectMidiPack)(JNIEnv* env, jobject, jintArray jtrkIds, jboolean useArr, jboolean rangeOnly, jfloat selS, jfloat selE, jfloatArray jplaces5, jint nPlaces) {
    if (!gEngine || !jtrkIds) return env->NewFloatArray(0);
    int nTrk = env->GetArrayLength(jtrkIds);
    jint* tids = env->GetIntArrayElements(jtrkIds, nullptr);
    jfloat* pl = (jplaces5 && nPlaces > 0) ? env->GetFloatArrayElements(jplaces5, nullptr) : nullptr;
    std::vector<float> out5;
    mdaw::pfmt::collectMidiNotes(
        tids, nTrk, useArr == JNI_TRUE, rangeOnly == JNI_TRUE, selS, selE,
        pl, nPlaces, mdaw::MAX_SCENES,
        [](int t, int s, float* b, int cap) { return gEngine->getNotes(t, s, b, cap, 4); },
        [](int t, int s) { float info[32]{}; return gEngine->getClipInfo(t, s, info) ? info[1] : 0.f; },
        [](int t, int s) { float info[32]{}; return gEngine->getClipInfo(t, s, info) ? (int)info[0] : 0; },
        out5);
    if (pl) env->ReleaseFloatArrayElements(jplaces5, pl, JNI_ABORT);
    env->ReleaseIntArrayElements(jtrkIds, tids, JNI_ABORT);
    jfloatArray res = env->NewFloatArray((jsize)out5.size());
    if (res && !out5.empty()) env->SetFloatArrayRegion(res, 0, (jsize)out5.size(), out5.data());
    return res;
}
JF(void, uiTreeLayout)(JNIEnv* env, jobject, jintArray jids, jintArray jpar, jintArray jflg, jint n, jfloatArray outXYH) {
    if (!jids || !jpar || !jflg || !outXYH || n <= 0 || env->GetArrayLength(outXYH) < n * 3) return;
    jint* pi = env->GetIntArrayElements(jids, nullptr);
    jint* pp = env->GetIntArrayElements(jpar, nullptr);
    jint* pf = env->GetIntArrayElements(jflg, nullptr);
    jfloat* po = env->GetFloatArrayElements(outXYH, nullptr);
    mdaw::uigeom::layoutTree(pi, pp, pf, n, po);
    env->ReleaseFloatArrayElements(outXYH, po, 0);
    env->ReleaseIntArrayElements(jflg, pf, JNI_ABORT);
    env->ReleaseIntArrayElements(jpar, pp, JNI_ABORT);
    env->ReleaseIntArrayElements(jids, pi, JNI_ABORT);
}
JF(void, uiTunnelInit)(JNIEnv* env, jobject, jfloatArray st) {
    if (!st || env->GetArrayLength(st) < 1695) return;
    jfloat* p = env->GetFloatArrayElements(st, nullptr);
    mdaw::uigeom::tunnelInit(p);
    env->ReleaseFloatArrayElements(st, p, 0);
}
JF(void, uiTunnelStep)(JNIEnv* env, jobject, jfloatArray st, jfloatArray spec, jint nb, jfloat speedMul, jfloat dt) {
    if (!st || !spec || env->GetArrayLength(st) < 1695 || nb <= 1) return;
    jfloat* pst = env->GetFloatArrayElements(st, nullptr);
    jfloat* psp = env->GetFloatArrayElements(spec, nullptr);
    mdaw::uigeom::tunnelStep(pst, psp, nb, speedMul, dt);
    env->ReleaseFloatArrayElements(spec, psp, JNI_ABORT);
    env->ReleaseFloatArrayElements(st, pst, 0);
}
JF(jstring, clipEnvToJson)(JNIEnv* env, jobject, jfloatArray packed) {
    if (!packed) return env->NewStringUTF("[]");
    int n = env->GetArrayLength(packed); jfloat* p = env->GetFloatArrayElements(packed, nullptr);
    std::string r = mdaw::sjson::clipEnvToJson(p, n);
    env->ReleaseFloatArrayElements(packed, p, JNI_ABORT);
    return env->NewStringUTF(r.c_str());
}
JF(jfloatArray, clipEnvFromJson)(JNIEnv* env, jobject, jstring jstr) {
    const char* s = jstr ? env->GetStringUTFChars(jstr, nullptr) : "[]";
    std::vector<float> out; mdaw::sjson::clipEnvFromJson(s ? s : "[]", out);
    if (jstr) env->ReleaseStringUTFChars(jstr, s);
    jfloatArray res = env->NewFloatArray((jsize)out.size());
    if (res && !out.empty()) env->SetFloatArrayRegion(res, 0, (jsize)out.size(), out.data());
    return res;
}
JF(jint, slicerBuildNotes)(JNIEnv* env, jobject, jfloatArray ext, jfloatArray out64) {
    if (!ext || !out64 || env->GetArrayLength(out64) < 64) return 0;
    int len = env->GetArrayLength(ext); jfloat* pe = env->GetFloatArrayElements(ext, nullptr);
    float b[64]{}; int n = mdaw::pfmt::slicerBuildNotes(pe, len, b);
    env->ReleaseFloatArrayElements(ext, pe, JNI_ABORT);
    if (n > 0) env->SetFloatArrayRegion(out64, 0, n * 4, b);
    return n;
}
JF(jint, slicerGenRhythm)(JNIEnv* env, jobject, jfloatArray ext, jint mode, jint presetIdx, jint seed) {
    if (!ext) return -1;
    int len = env->GetArrayLength(ext); jfloat* pe = env->GetFloatArrayElements(ext, nullptr);
    int r = mdaw::pfmt::slicerGenRhythm(pe, len, mode, presetIdx, (uint32_t)seed);
    env->ReleaseFloatArrayElements(ext, pe, 0);
    return r;
}
JF(jint, appendChordNotes)(JNIEnv* env, jobject, jfloatArray cur4, jint nCur, jintArray pitches, jfloat curLen, jfloat vel, jfloatArray out4, jfloatArray outLen1) {
    if (!pitches || !out4 || !outLen1) return -1;
    int np = env->GetArrayLength(pitches);
    jfloat* pc = (cur4 && nCur > 0) ? env->GetFloatArrayElements(cur4, nullptr) : nullptr;
    jint* pp = env->GetIntArrayElements(pitches, nullptr);
    jfloat* po = env->GetFloatArrayElements(out4, nullptr);
    float nl = curLen;
    int res = mdaw::pfmt::appendChordNotes(pc, nCur, pp, np, curLen, vel, po, &nl);
    env->ReleaseFloatArrayElements(out4, po, 0);
    env->ReleaseIntArrayElements(pitches, pp, JNI_ABORT);
    if (pc) env->ReleaseFloatArrayElements(cur4, pc, JNI_ABORT);
    env->SetFloatArrayRegion(outLen1, 0, 1, &nl);
    return res;
}
JF(jboolean, midiBytesIn)(JNIEnv* env, jobject, jbyteArray jdata, jint offset, jint count, jintArray runState1) {
    if (!gEngine || !jdata || !runState1 || count <= 0) return JNI_FALSE;
    int total = env->GetArrayLength(jdata);
    if (offset < 0 || offset + count > total) return JNI_FALSE;
    jbyte* pd = env->GetByteArrayElements(jdata, nullptr);
    int run = 0; env->GetIntArrayRegion(runState1, 0, 1, &run);
    bool learned = mdaw::pfmt::parseMidiBytes(reinterpret_cast<const uint8_t*>(pd), offset, count, run,
        [](int st, int d1, int d2) { return handleMidiMsg(st, d1, d2); });
    env->SetIntArrayRegion(runState1, 0, 1, &run);
    env->ReleaseByteArrayElements(jdata, pd, JNI_ABORT);
    return learned ? JNI_TRUE : JNI_FALSE;
}
