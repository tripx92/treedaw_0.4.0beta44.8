#pragma once
// HelpCatalog.h — справочник подсказок интерфейса (RU/EN) и резолвер описаний.
#include <cctype>
#include <cstring>
#include <string>

namespace mdaw::help {

struct Entry { const char* key; const char* ru; const char* en; };

inline const Entry* table(int& count) {
    static const Entry kTable[] = {
    {"☰", "Меню проекта: новая сессия, демо, открыть/сохранить JSON, экспорт WAV, язык подсказок.", "Project menu: new project, demo, open/save JSON, export WAV, hint language."},
    {"Tap", "TAP: темп считается по среднему интервалу последних нажатий. Диапазон 20-300 BPM.", "TAP: tempo is set from the average interval of the last taps. Range 20-300 BPM."},
    {"♩", "Метроном (Click): акцентированный клик на каждую долю. Включается только для прослушивания, в экспорт не попадает.", "Metronome (Click): accented click on every beat. For monitoring only, it is not rendered into exports."},
    {"■", "Stop: остановка транспорта. Двойное нажатие возвращает на 1.1.1.", "Stop: halts the transport. Press twice to return to 1.1.1."},
    {"●", "Запись: в верхней панели - Global Record (запись действий в Arrangement); на дорожке - Arm (готовность записи с микрофона / входа).", "Record: in the top bar - Global Record (captures your actions into the Arrangement); on a track - Arm (ready to record from the mic / input)."},
    {"ALT", "ALT-запуск: клип стартует в режиме Synced (с текущей фазы такта) и не сбивает сетку других дорожек.", "ALT launch: the clip starts Synced (from the current bar phase) without disturbing the grid of other tracks."},
    {"Capture", "Capture: сохранить играющие клипы в новую сцену.", "Capture: store the clips that are playing into a new scene."},
    {"Stop All", "Остановить все клипы (по текущему квантованию).", "Stop all clips (at the current quantization)."},
    {"Limiter", "Master Limiter: защита от цифрового клиппинга на выходе. Включён - громкость не превысит 0 dBFS.", "Master Limiter: protects the output from digital clipping. When on, the level never exceeds 0 dBFS."},
    {"Lim", "Master Limiter: защита от цифрового клиппинга на выходе. Включён - громкость не превысит 0 dBFS.", "Master Limiter: protects the output from digital clipping. When on, the level never exceeds 0 dBFS."},
    {"A", "Crossfader Assign A: дорожка слышна, когда кроссфейдер смещён к A. Для Send - это Return A (Reverb).", "Crossfader Assign A: the track is heard when the crossfader leans to A. For Sends this is Return A (Reverb)."},
    {"–", "Crossfader Assign: дорожка вне кроссфейдера (звучит всегда).", "Crossfader Assign: the track is not affected by the crossfader (always audible)."},
    {"B", "Crossfader Assign B: дорожка слышна, когда кроссфейдер смещён к B. Для Send - это Return B (Delay).", "Crossfader Assign B: the track is heard when the crossfader leans to B. For Sends this is Return B (Delay)."},
    {"S", "Solo: слушать только эту дорожку. Диапазон: вкл / выкл.", "Solo: listen to this track only. Range: on / off."},
    {"In", "Monitor In: вход (микрофон) всегда слышен на этой дорожке. Осторожно: возможна обратная связь с динамиком.", "Monitor In: the input (mic) is always audible on this track. Careful: speaker feedback is possible."},
    {"Auto", "Monitor Auto: вход слышен только когда дорожка вооружена (Arm).", "Monitor Auto: the input is audible only while the track is armed."},
    {"Off", "Monitor Off: вход не слышен. Запись при этом работает.", "Monitor Off: the input is silent. Recording still works."},
    {"Files…", "Выбрать аудиофайлы через системный проводник (Downloads, SD). Затем ▶ - прослушать, Load - в выбранный слот.", "Pick audio files with the system file picker (Downloads, SD). Then ▶ to audition and Load to put one into the selected slot."},
    {"Folder…", "Открыть папку целиком и ходить по подпапкам.", "Open a whole folder and browse its subfolders."},
    {"+Audio", "Добавить аудио-дорожку (до 128).", "Add an audio track (up to 128)."},
    {"+MIDI", "Добавить MIDI/инструментальную дорожку.", "Add a MIDI / instrument track."},
    {"+Group", "Добавить групповую дорожку.", "Add a group track."},
    {"+ scene", "Добавить сцену (сцен может быть до 128).", "Add a scene (up to 128 scenes)."},
    {"SES", "Вид SESSION: сетка клипов.", "SESSION view: the clip grid."},
    {"ARR", "Вид ARRANGE: линейная аранжировка и автоматизация.", "ARRANGE view: linear arrangement and automation."},
    {"Beats (slices)", "Beats: сэмпл режется по транзиентам, каждый слайс играет со скоростью 1.0x от своей атаки, поэтому удары остаются чёткими при любом темпе. Envelope: длина звучащей части слайса (100 = целиком), →| один проход с затуханием, ⇄ хвост идёт туда-обратно.", "Beats: the sample is cut at its transients and every slice plays at 1.0x from its attack, so hits stay sharp at any tempo. Envelope: audible length of a slice (100 = whole), →| one pass then fade, ⇄ the tail ping-pongs."},
    {"Complex", "Complex: растяжение с фиксацией на транзиентах - атака ударных запускается точно по метке и не смазывается, тональные хвосты тянутся гладко, пред-эха нет.", "Complex: time-stretch with transient locking - drum attacks start exactly on their mark and are not smeared, tonal tails stretch smoothly, no pre-echo."},
    {"Complex Pro", "Complex Pro: как Complex плюс сохранение формант. Formants 0..100 % держит тембр голоса, баса и живых инструментов при сдвиге Transpose; Envelope - ширина сглаживания спектральной огибающей. Даёт задержку около 32 мс.", "Complex Pro: Complex plus formant preservation. Formants 0..100 % keeps the timbre of voice, bass and live instruments when Transpose shifts the pitch; Envelope sets how wide the spectral envelope is smoothed. Adds about 32 ms of latency."},
    {"Formants", "Formants: доля коррекции спектральной огибающей в Complex Pro (0 = форманты едут вместе с высотой, 100 % = остаются на месте).", "Formants: how much of the spectral-envelope correction Complex Pro applies (0 = formants move with the pitch, 100 % = they stay put)."},
    {"Set", "Set: ставит границу (Start, Loop или End) в позицию курсора на волне, а если курсора нет - в позицию воспроизведения.", "Set: puts the boundary (Start, Loop or End) at the wave cursor, or at the playhead when there is no cursor."},
    {"▶ Start", "Start ▶: точка старта клипа; может стоять левее петли - вступление играется один раз, затем звучит Loop Brace.", "Start ▶: where the clip starts; may sit left of the loop - the intro plays once, then the Loop Brace repeats."},
    {"End ◀", "End ◀: конец клипа; при выключенном Loop клип здесь останавливается.", "End ◀: end of the clip; with Loop off the clip stops here."},
    {"44.1 kHz", "Частота файла экспорта: 44.1 или 48 кГц. Движок всегда считает на 48 кГц, для 44.1 включается ресемплинг с антиалиасинг-фильтром (~20 кГц).", "Export file rate: 44.1 or 48 kHz. The engine always runs at 48 kHz; 44.1 kHz uses resampling with an anti-aliasing filter (~20 kHz)."},
    {"CLP", "Вид CLIP/WARP: волна клипа, маркеры, Warp.", "CLIP/WARP view: clip waveform, markers, Warp."},
    {"MIX", "Вид MIXER: микшер, эффекты.", "MIXER view: mixer and effects."},
    {"COD", "Вид SYNTH/CODE: инструменты и Strudel-код.", "SYNTH/CODE view: instruments and Strudel code."},
    {"TRE", "Вид TREE: дерево секций. Секция = набор клипов с длиной; ▶ запуск сразу, Q - смена в конце фразы (перед ней играет дочерний Fill), ⇄ - прыжок на параллельную ветку на ближайшем такте с сохранением позиции, FILL - сбивка, пока держите палец.", "TREE view: the section tree. A section is a set of clips with a length; ▶ launches now, Q switches at the end of the phrase (a child Fill plays before it), ⇄ jumps to a parallel branch on the next bar keeping the position, FILL plays a fill while you hold it."},
    {"PAD", "Аккордовые пэды I-VII тональности проекта: держите пэд - звучит аккорд на выбранной MIDI-дорожке. Triad / 7th / 9th и сдвиг по октавам.", "Chord pads I-VII of the project key: hold a pad to play the chord on the selected MIDI track. Triad / 7th / 9th and octave shift."},
    {"TREE ▶", "Включить режим дерева секций вместо линейной аранжировки.", "Switch the playback mode to the section tree instead of the linear arrangement."},
    {"Capture → Node", "Захватить играющие сейчас клипы Session в новый узел дерева.", "Capture the clips playing in Session into a new tree node."},
    {"+ Root", "Новая корневая секция.", "New root section."},
    {"+ Branch", "Дочерняя ветка выбранной секции.", "Child branch of the selected section."},
    {"+ Variant", "Вариант выбранной секции (копия с ссылкой на оригинал), для переключения Branch.", "A variant of the selected section (a copy linked to the original), for Branch switching."},
    {"+ Fill", "Сбивка: дочерний узел короткой длины. Играет перед сменой секции (Q) или по удержанию FILL.", "Fill: a short child node. Plays before a section change (Q) or while FILL is held."},
    {"BAR", "Панель анализаторов в виде полосы.", "Analyzer panel as a strip."},
    {"ONE", "Один анализатор крупно, с настройками.", "One analyzer shown large, with its settings."},
    {"QUAD", "Четыре анализатора одновременно.", "Four analyzers at once."},
    {"BRW", "Браузер файлов слева.", "File browser on the left."},
    {"DEV", "Нижняя панель Info / Device.", "Bottom Info / Device panel."},
    {"I/O", "Секция входа/выхода под сеткой.", "Input/output section under the grid."},
    {"SND", "Показать посылы Send A / B.", "Show the Send A / B controls."},
    {"XF", "Показать кроссфейдер.", "Show the crossfader."},
    {"VOL", "Показать фейдеры громкости.", "Show the volume faders."},
    {"TEL", "Телеметрия: спектр, LUFS, векторскоп. Анализаторы считаются только пока панель открыта (экономит CPU).", "Telemetry: spectrum, LUFS, vectorscope. Analyzers run only while the panel is open (saves CPU)."},
    {"\\u2192 Sampler track", "Создаёт MIDI-дорожку с Sampler, в который передан этот аудиоклип. Slice режет клип на слайсы (клавиши от C1) и пишет MIDI-клип, который играет петлю как оригинал.", "Creates a MIDI track with a Sampler holding this audio clip. Slice cuts the clip into slices (keys from C1) and writes a MIDI clip that plays the loop like the original."},
    {"LOCK", "Scale Lock: новые и перетаскиваемые ноты притягиваются к ближайшей ноте выбранной гаммы (по умолчанию F minor). Выключите для хроматики.", "Scale Lock: new and dragged notes snap to the nearest note of the chosen scale (F minor by default). Turn it off for chromatic work."},
    {"FIT", "Подогнать все ноты клипа под гамму: нота вне лада сдвигается к ближайшей ноте гаммы.", "Fit all notes of the clip to the scale: an out-of-key note moves to the nearest scale note."},
    {"⊡", "Capture MIDI: ретроспективная запись. Движок помнит последние 256 нот-событий, даже если запись не была включена; тап превращает сыгранное в MIDI-клип.", "Capture MIDI: retrospective recording. The engine remembers the last 256 note events even when you were not recording; tap to turn what you played into a MIDI clip."},
    {"Export to Clip", "Harmony Engine: записать прогрессию из 8 слотов в выбранный MIDI-клип (с расположением и Voice Leading).", "Harmony Engine: write the 8-slot progression into the selected MIDI clip (with voicing and Voice Leading)."},
    {"Voice Leading", "Voice Leading: каждый следующий аккорд расставляется так, чтобы голоса двигались минимально.", "Voice Leading: each next chord is voiced so the voices move as little as possible."},
    {"Borrowed", "Borrowed: пэды берут аккорды из параллельного лада (заимствованные аккорды).", "Borrowed: the pads take chords from the parallel mode (borrowed chords)."},
    {"EDIT", "Редактор прогрессии Harmony Engine: выберите слот и тапните пэд, чтобы записать аккорд в слот (8 слотов).", "Harmony Engine progression editor: pick a slot and tap a pad to store its chord (8 slots)."},
    {"CLR", "Очистить все 8 слотов прогрессии.", "Clear all 8 progression slots."},
    {"DEL", "Удалить аккорд из выбранного слота прогрессии.", "Delete the chord in the selected progression slot."},
    {"RUN", "MIDI Tools: применить выбранный инструмент (генератор или трансформацию) к клипу во временном предпросмотре.", "MIDI Tools: run the selected tool (generator or transform) on the clip as a preview."},
    {"ROLL", "MIDI Tools: показать результат в пианоролле до подтверждения.", "MIDI Tools: show the result in the piano roll before committing."},
    {"COMMIT", "MIDI Tools: записать результат в клип (отменяется Undo).", "MIDI Tools: write the result into the clip (undoable)."},
    {"Stems", "Поканальный рендер стемов из Arrangement: каждая дорожка в отдельный WAV, с общим хвостом.", "Per-track stem render from the Arrangement: one WAV per track, with a shared tail."},
    {"PRE", "Send PRE: посыл снимается до фейдера и панорамы (после insert-эффектов). Громкость дорожки на посыл не влияет. Автоматизация: track.preA / track.preB.", "Send PRE: the send is tapped before the fader and pan (after the inserts). Track level does not affect it. Automation: track.preA / track.preB."},
    {"POST", "Send POST: посыл снимается после фейдера и панорамы (по умолчанию). Автоматизация: track.preA / track.preB.", "Send POST: the send is tapped after the fader and pan (default). Automation: track.preA / track.preB."},
    {"Dly", "Track Delay: -100..+100 мс. Перетаскивание по горизонтали - значение, двойной тап - 0. Минус работает через PDC: остальные дорожки задерживаются на компенсирующее время. Автоматизация: track.delay.", "Track Delay: -100..+100 ms. Drag horizontally to set, double-tap resets to 0. Negative values use PDC: the other tracks are delayed by the compensating time. Automation: track.delay."},
    {"≈", "Sound Similarity: сравнить этот файл с остальными в текущей папке (длительность, crest, ZCR, спектр). Список сортируется по % сходства.", "Sound Similarity: compare this file with the others in the current folder (duration, crest, ZCR, spectrum). The list is sorted by % match."},
    {"≈ ✕", "Сбросить сортировку по сходству и вернуть обычный порядок файлов.", "Reset the similarity sort and restore the normal file order."},
    {"Follow Sel", "Осциллограф следует за выбранной дорожкой (сигнал после её FX и фейдера). Без выбора показывается Master.", "The scope follows the selected track (signal after its FX and fader). With no selection it shows Master."},
    {"MST", "Источник осциллографа: Master.", "Scope source: Master."},
    {"Clear", "Очистить список выбранных файлов.", "Clear the list of picked files."},
    {"CLIP", "Clip View: редактор аудиоклипа (волна, Warp-маркеры, транспозиция) или MIDI-клипа (Piano Roll, велосити).", "Clip View: audio clip editor (waveform, Warp markers, transpose) or MIDI clip editor (Piano Roll, velocity)."},
    {"DEVICE", "Device View: цепочка инструментов и эффектов выбранной дорожки, макросы и модуляция.", "Device View: instrument and audio effect chain for the selected track, macros and modulation."},
    {"MIX", "Mixer View: уровни, панорама, посылы Send A/B и роутинг всех дорожек.", "Mixer View: levels, panning, Send A/B and routing across all tracks."},
    {"FOC", "Focus Mode: сворачивает боковые панели, оставляя максимум места для рабочей области.", "Focus Mode: collapses side panels to maximize workspace area."},
    {"⤢", "Развернуть текущую вкладку на весь экран.", "Expand the current view to full screen."},
    {"✕", "Скрыть нижнюю панель Detail View.", "Hide the bottom Detail View panel."},
    {"+FX", "Добавить аудиоэффект в конец цепочки выбранной дорожки.", "Add an audio effect to the end of the selected track chain."},
    {"Macro", "Macro Controls (1–8): назначьте несколько параметров устройств на одну ручку с кривыми отклика.", "Macro Controls (1–8): map multiple device parameters to a single knob with response curves."}
    };
    count = (int)(sizeof(kTable) / sizeof(kTable[0]));
    return kTable;
}

inline bool isAllDigits(const char* s) {
    if (!s || !*s) return false;
    for (const char* p = s; *p; ++p) if (!std::isdigit((unsigned char)*p)) return false;
    return true;
}

inline std::string describe(const char* key, bool isRu) {
    if (!key) return "";
    int n = 0;
    const Entry* t = table(n);
    for (int i = 0; i < n; i++) {
        if (std::strcmp(t[i].key, key) == 0) return isRu ? t[i].ru : t[i].en;
    }
    if (isAllDigits(key)) {
        return isRu ? "Номер дорожки = Track Activator: нажатие включает/выключает (Mute) дорожку."
                    : "Track number = Track Activator: tap to switch the track on/off (Mute).";
    }
    return isRu ? (std::string("Кнопка «") + key + "».") : (std::string("Button \"") + key + "\".");
}

}  // namespace mdaw::help
