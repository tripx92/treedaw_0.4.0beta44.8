# TreeDAW

Мобильная/десктопная DAW: сессионный запуск клипов + модульная система и Next Actions + Strudel-подобный live-coding + линейный Arrangement.
Единое C++20-ядро (без Android-заголовков) собирается как **Android APK** (JNI + Oboe + Jetpack Compose) и как **Desktop Linux** (miniaudio + Dear ImGui).

## Состав
| Часть | Файлы |
|---|---|
| Ядро (общее) | `app/src/main/cpp/{DSP.h, Effects.h, Instruments.h, GravSynth.h, GravEngine.h, Engine.h, Engine.cpp, EngineAudio.cpp, EngineRender.cpp, Arrangement.cpp, Sections.cpp, Warp.h, Harmony.h, MidiTools.h, StepSeq.h, Analyzer.h, Stems.h, Strudel.h, VocalStrip.cpp, treedaw_api.cpp, Demo.cpp}` |
| Android | `native-lib.cpp` (JNI + Oboe), `app/src/main/java/com/minidaw/app/*.kt`, Gradle, `.github/workflows/build-all.yml` |
| Desktop | `desktop-app/` (Compose Desktop, `build.desktop.gradle.kts`), `desktop/CMakeLists.txt`, `desktop/main.cpp` (Dear ImGui / CLI) |

## Сборка APK и релизы
Залейте репозиторий на GitHub: Actions → *Build All (Android + Desktop)* → артефакты `TreeDAW-android-release-apk` (`app-release.apk`, подписанный) и `TreeDAW-android-debug-apk` (`app-debug.apk`), а также сборки для Linux/Windows/macOS и автопрогон хост-тестов (`test-core`). При создании тега `v*` все сборки автоматически публикуются на странице **Releases**.
Локально: `gradle wrapper && ./gradlew assembleDebug`. ABI: arm64-v8a (Xperia 5 II, Galaxy A24).

## Сборка для Ubuntu
```
sudo apt install build-essential cmake libglfw3-dev libgl1-mesa-dev libasound2-dev
cmake -S desktop -B build-desktop -DTREEDAW_GUI=ON && cmake --build build-desktop -j
./build-desktop/treedaw                      # окно ImGui + звук
./build-desktop/treedaw --render out.wav --bars 8 --bits 32     # офлайн-рендер демо-сета
./build-desktop/treedaw --strudel 'note("c3 e3 g3").s("sawtooth")'
```
Без `-DTREEDAW_GUI=ON` запускается консольный режим (`play`, `scene N`, `eval T S <код>`).

## Strudel-движок (в слоте клипа)
`s("bd*2 [hh oh] sn <hh cp>")`, `note("c3 e3 g3")`, `n("0 3 7")`; мини-нотация `[ ] < > * / ~ ! @ ? (k,n)`;
методы `.fast .slow .rev .add .gain .lpf(x | sine.range(a,b)) .hpf .s("sawtooth|square|sine|fm|wavetable|pluck|drums") .every(n,"rev")`.
Барабаны: `bd sn hh oh cp rm cy sh fx lt mt ht cb`. 1 цикл = 4 доли. Паттерн компилируется в MIDI-клип, шаги подсвечиваются по позиции в тексте.

## Звук, ввод и диагностика
* Вывод Oboe: Shared, буфер 4 burst + LatencyTuner. Микрофон/интерфейс открывается только при Arm или Monitor = In и закрывается, когда они не нужны.
* Send A/B: переключатель PRE/POST (до/после фейдера). В PRE сигнал снимается до фейдера и панорамы, но с учётом gate-огибающей; в POST — после фейдера/панорамы. Громкость send'а квадратичная (`sa *= sa`), поэтому 50% в UI соответствует 25% gain.
* Анализаторы (панель TEL) считаются только пока она открыта; по умолчанию панель закрыта. Опрос движка ~30 Гц.
* Sample-accurate C++20 ядро сессии: Scene Follow Actions, Return Envelope Clips, Capture MIDI commit, Automation Override (`↩Auto`), спектрограмма и Sound Similarity полностью работают в C++ без аллокаций в аудиопотоке.
* Тема по умолчанию - серая в стиле Ableton Live 11 (панели #8F8F8F/#AAAAAA, яркие заголовки дорожек, Return A/B и Master); меню ☰ → Theme переключает на Sci-Fi HUD. Панель анализаторов (TEL) всегда тёмная.
* Кнопка **?** - режим подсказок: нажатие на кнопку или ручку показывает описание; при вращении ручки показывается её значение, двойной тап/долгое нажатие - сброс.
* Падение Kotlin сохраняется в crash.txt и при следующем запуске копируется в буфер обмена. Падения нативного кода: `adb logcat -b crash`.
* Файлы: кнопка Files... (системный проводник, несколько файлов) и Folder... (дерево папок). Разрешение MANAGE_EXTERNAL_STORAGE не используется.

## Честные ограничения
* Экран зафиксирован в альбомной ориентации (sensorLandscape); портретная раскладка и сетка 6x6 с банками дорожек не реализованы.
* **Split Stems** — DSP-разделение (HPSS + бас по частоте + центр стерео), а не нейросеть; сумма стэмов равна исходнику, но вокал/драмс разделяются приблизительно.
* Desktop-GUI (Dear ImGui) и miniaudio скачиваются при конфигурации CMake (нужен интернет); кроссплатформенный Compose UI собирается для Android и Desktop через Gradle.
* Ядро проверено хост-тестами (микс 128 дорожек, экспорт/бонс, арранжировка, анализатор, стэмы, Strudel).

## Авторство и товарные знаки
Код оригинальный. Названия Ableton, Live, Bitwig, Strudel/TidalCycles — товарные знаки или проекты их владельцев; TreeDAW с ними не связан и не одобрен ими.
Используются идеи рабочих процессов (запуск клипов, квантование, модуляторы, мини-нотация), без использования чужого кода, звуков и графики.
Сторонние компоненты: Google Oboe (Apache-2.0), miniaudio (public domain / MIT-0), Dear ImGui (MIT), AndroidX/Compose (Apache-2.0).

## Благодарности и лицензии
Идеи отдельных возможностей (виды Arrangement / Session / Modular, граф модуляции, история версий, C ABI между движком и интерфейсом) вдохновлены публичным описанием проекта [Nota](https://github.com/nota-daw/nota) (AGPL-3.0). Код Nota не использовался и не копировался, всё реализовано независимо. Ableton Live - торговая марка Ableton AG; здесь лишь схожая компоновка интерфейса, проект не связан с Ableton. Strudel - проект сообщества TidalCycles; здесь собственная реализация мини-нотации.

## Теория
Модуль Harmony и теоретические уроки опираются на общеизвестную теорию тональной гармонии; тематический ориентир - M. Hewitt, "Harmony for Computer Musicians". Текст и примеры книги в проекте не используются.

## Gravitational Wave Engine (`GravSynth` & `GravFX`)
* **GravSynth (Instrument 13)**: C++20 General Relativity binary merger synthesizer (Post-Newtonian inspiral, ISCO plunge-merger, Kerr QNM ringdown 220/221/330/210, 4x oversampling) with **370 presets** across 6 banks and live `Compose Canvas` spacetime curvature + chirp telemetry.
* **GravFX (Effect 28)**: Spacetime laser interferometer effect (`+` / `×` polarizations, Hermite fractional delay Doppler modulation, LFO & transient-triggered modes) with **50 presets** (**420 presets total**).

---

# TreeDAW (English Overview)

Mobile & desktop DAW combining Session clip launching, modular routing & Next Actions, Strudel-style live coding, linear Arrangement, Video Track, and a shared C++20 audio engine (zero Android headers) targeting **Android APK** (JNI + Oboe + Jetpack Compose) and **Desktop** (Windows / Linux / macOS via Compose Desktop & miniaudio / Dear ImGui).

## Key Capabilities
* **Session & Arrangement**: 128-track engine, interactive 64-marker clip `Warp` (transient grab & `Shift+Drag` slip), flexible inter-track `Audio/MIDI From & To` routing, 32-slot `Freeze & Flatten`, `Take Lanes` loop comping, `MIDI Learn (Ctrl+M)`, non-destructive `Consolidate` (`[Cons]`), real-time clip `Time Stretch`, clip envelopes, cached Peak+RMS waveform geometry, and 60+ FPS playhead extrapolation.
* **Instruments (14) & Effects (29)**: Analog/Hybrid/Wavetable/FM/Vortex 4/Pure Sub/Pluck/Genome/Drum Kit/Drum Synth/Sampler/Super Slicer/**GravSynth (GR Black Hole Merger)** with user presets; EQ Eight, **Studio EQ (16-band Dynamic EQ + External Sidechain)**, **External Sidechain** on Compressor/Gate/Multi-FX, Vocal Strip, Looplet, Beat Repeat, MB/M-S Rack, S4BR, **GravFX (Spacetime Interferometer)**, plus **16-Step Arpeggiator Matrix & 16-Step Modulator**.
* **Multi-Format Stems & LUFS Export**: One-click export of Tracks, Group buses, Return A/B buses, and Master with `Preserve Master FX` (Return + 4x HQ Clipper + Limiter) and **ITU-R BS.1770-4 LUFS** normalization (`-14`, `-16`, `-23 LUFS` & `Peak -0.3 dBFS`).
* **Video Track**: Supports `.mp4`, `.mkv`, `.mov`, `.avi`, `.webm` with automatic audio extraction, 24 FPS frame cache, floating/fullscreen window, and `Sync: Arr / Free` scrubbing.
* **Build & CI**: GitHub Actions (`.github/workflows/build-all.yml`) builds Android APK (`arm64-v8a`), Desktop Linux/Windows/macOS bundles, and runs 65 CTest host suites (`test-core`).
