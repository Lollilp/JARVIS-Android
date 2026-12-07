# C63-TTS-02 · Phoneme parity and ARM64 ORT probe

База — 32dad9a88248799c7ef995bd53616df09d01736a. Ветка — codex/beta63-ort-arm64-spike. Стенд проверяет точные ID Piper на Linux и передаёт фиксированные ID исходному графу Denis через C API ONNX Runtime. Android-пробник собран и проверен статически. Исполнение на Android и фонемизация на Android остаются отдельными проверками.

## Входные данные и права

| Проверенный объект | Значение |
| --- | --- |
| Denis ONNX, 63 221 984 байта | SHA-256 879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841 |
| JSON из аудирования | SHA-256 5891b94580ae739a8cdc5d17591db6800333f85164d13599aca893883d99b9eb |
| Текущий Android libonnxruntime.so | SHA-256 994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533 |
| Linux x86_64 libonnxruntime.so.1.27.0 из wheel | SHA-256 b5c9d4f124d24707f514dad926dc181820807178855df1c528e3addb2dd0e6f7 |
| Публичный AAR 1.27.0, источник только заголовков | SHA-256 077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb. Заголовок C API c4ed26d7bbc7b649c1c38622424d88dfb1a28e3d3594c5f1456cf458814e8381, ORT_API_VERSION 27. |

Карточки Denis и исходного rdh подтверждают цепочку записей CC0. MIT в общей карточке репозитория моделей сам по себе не разрешает распространение этого чекпойнта. Piper отдельно указывает, что не предоставляет лицензию на веса, а поле License у голоса относится к записям. Для распространения весов требуется подтверждение прав. В эксперименте использованы только локальные файлы по точным хешам. [Denis, ревизия аудирования](https://huggingface.co/rhasspy/piper-voices/tree/0e65c26a78e9a841beb05f417d0240aca74d38cb/ru/ru_RU/denis/medium) · [rdh, карточка базы](https://huggingface.co/rhasspy/piper-voices/blob/cf910fb59f1d79ab3b625a63993a108751c6c25d/nl/nl_BE/rdh/medium/MODEL_CARD) · [Разъяснение Piper](https://github.com/OHF-Voice/piper1-gpl/blob/71d01e8d40ca78e66723047d4464b445fa47e1ff/docs/LICENSING.md)

Piper 1.8.0 использует eSpeak-NG с русскими данными EXTRA_ru на коммите 724808c5a83f9ef95fdd0db886ba7ba537ff224a. Проверены wheel для Linux x86_64, SHA-256 espeakbridge.so **7ec4a80efda263303c257e77749c18f1d544b5ea3f5102c06b2c4fe2a6323fe6** и дерево из 373 файлов **f89f7ad976215c7788c7e6164b8a49584f7b59ded81ab9e3c4ed6f9dae2adedb**. Хеш дерева строится из отсортированных относительных путей UTF-8, нулевого разделителя и бинарного SHA-256 каждого файла. В него входят ru_dict, lang/zle/ru, phontab, phondata, phonindex и intonations. Механизм синтеза Piper — GPL-3.0-or-later. eSpeak-NG распространяется по GPL с отдельными условиями компонентов. Права на модель, данные фонемизатора и способ распространения его кода рассматриваются отдельно. POM Microsoft указывает MIT для ORT. [CMake Piper 1.8.0](https://github.com/OHF-Voice/piper1-gpl/blob/639388b6317fc4731e91d53da42aea68fd4166ff/CMakeLists.txt) · [eSpeak-NG COPYING](https://github.com/espeak-ng/espeak-ng/blob/724808c5a83f9ef95fdd0db886ba7ba537ff224a/COPYING) · [Версия заголовков и POM](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/)

## Точность фронтенда

- **22/22 фраз, 31 последовательность.** 12 исходных фраз и 10 новых задач на ударения, ё с декомпозицией, числа, время, пунктуацию, смешанный текст и явный IPA. Эталон использует PiperVoice.phonemize и phonemes_to_ids. Кандидат на Linux независимо обрабатывает ответ того же закреплённого espeakbridge, сравнение требует точного совпадения и символов, и каждой последовательности ID.
- **166/166 элементов словаря**, включая пять многосимвольных IPA. Два из пяти встретились в обычном выводе eSpeak на этих фразах. Из полного набора ничего не удаляется. Отдельные проверки покрывают NFD, BOS/PAD/EOS, знакомые группы и явный IPA. Для явного IPA Piper сохраняет поведение специального блока и разбирает его как кодовые точки. Если фонема отсутствует в словаре, стенд отклоняет случай, чтобы совпадение не могло скрыть потерю символа.
- SHA-256 воспроизводимого заголовка с эталонными ID — **04be2e17c4ed67e72c18c075bde8eba20afd44d26994d656800035c4cd358700**. В Git включён генератор. Android-пробник получает эти ID при сборке. У него нет фонемизатора, ввода пользовательского текста, микрофона или воспроизведения.

[Исходная фонемизация Piper](https://github.com/OHF-Voice/piper1-gpl/blob/639388b6317fc4731e91d53da42aea68fd4166ff/src/piper/phonemize_espeak.py) · [Формирование ID](https://github.com/OHF-Voice/piper1-gpl/blob/639388b6317fc4731e91d53da42aea68fd4166ff/src/piper/phoneme_ids.py)

## Нативный пробник

Исходный ONNX используется без модификаций. Пробник проверяет три входа input int64 [batch, phonemes], input_lengths int64 [batch] и scales float32 [3]. Выход — float32 [1,1,1,N] после вызова с batch=1. Частота из пинованного JSON — 22 050 Гц. Порядок scales — 0,667 / 1,0 / 0,8. Громкость 0,9 относится к последующему звуковому тракту. Здесь оценивается вычисление графа без пользовательского PCM и без преобразования в воспроизводимый файл.

ARM64 ELF модели исполнения и пробника имеют по четыре PT_LOAD с выравниванием 16 КиБ и совпадающими по модулю 16 КиБ p_offset и p_vaddr. Пробник — Android API 32, /system/bin/linker64, NDK r28c 28.2.13676358, без зависимости от второго ORT или libc++_shared. Проверенная библиотека из приложения экспортирует OrtGetApiBase@@VERS_1.27.0 и зависит от платформенных libdl, liblog, libm и libc. Пробник загружает только явно заданную библиотеку через dlopen, запрашивает версию C API 27, проверяет нужные указатели и версию 1.27.0. Фактическая таблица вызовов проверена на Linux; статические символы Android не доказывают работу загрузчика и операторов на устройстве. SHA-256 локального ARM64-исполняемого файла **d3397d459b84af2dc887fb3693266abf0bc725d618b4e5977ff83c0e0c031a5f** относится к этому окружению сборки, бинарник не опубликован.

Один синтез за раз, один внутренний и один межоператорный поток ORT в последовательном режиме. Верхние границы — 768 ID на сегмент, 330 750 отсчётов на результат, 15 с на операцию и 180 с на процесс в скрипте запуска. Границы PCM проверяются после вызова графа. Один RunOptions и один токен применяются на запрос. Отмена инвалидирует токен и вызывает SetTerminate. RunOptions, тензоры и сессия освобождаются после выхода вызова через RAII. При зависании за пределами кооперативного API внешний timeout завершает исследовательский процесс. Он не переносится в приложение как способ остановить Java/JNI.

## Исполненные проверки

| Проверка | Статус |
| --- | --- |
| Параллельные реализации формирования ID на Linux | 22/22 фраз, 31 последовательность и 166/166 элементов. 5/5 Python-тестов без пропусков. |
| Нативные защитные проверки на x86_64 | C++ self-test проверил устаревший и отменённый токены, недопустимые формы/длины PCM. Отдельно проверены отказ при неверном SHA-256 модели и отсутствие OrtGetApiBase у неподходящей библиотеки. |
| Исходный Denis, нативный C++ ORT 1.27.0 API 27 | Синтез и нативная отмена проверены на Linux. Замеры приведены ниже. |
| Кросс-сборка Android ARM64 | Успешно. ELF, загрузчик, зависимости и выравнивание 16 КиБ проверены. |
| ARM64 устройство или эмулятор | Запуск не проводился. ADB не обнаружил устройств, поддерживаемого Android ARM64 эмулятора в данном x86_64 окружении нет. |
| Android фонемизатор и телефонные ограничения | Не проверены. Пробник использует эталонные ID. Порог ≤750 мс для p95, RTF ≤0,5 и прирост пикового PSS ≤256 МиБ остаются критериями телефона. |
| Право распространять точные веса и код/данные фонемизатора | Не подтверждено. Исследование ограничено локальным использованием. |

### Linux x86_64 · AMD EPYC 9V74, g++ 14.2, ORT 1.27.0

Четыре новых процесса в порядке arena, no-arena, no-arena, arena. В каждом 22 фразы повторены дважды после первого рендера. Итого 176 прогретых рендеров. Диапазоны ниже относятся к отдельным прогонам, p95 — ближайший ранг внутри каждого прогона. PSS семплирован каждые 40 мс. RTF рассчитывается из фактической длительности PCM.

| CPU arena | Загрузка / первый рендер, мс | Прогретый p50 / p95, мс | RTF p50 / p95 | Максимум наблюдаемого PSS / после закрытия среды ORT |
| --- | --- | --- | --- | --- |
| Включена | 743–897 / 376–396 | 295–298 / 448–469 | 0,083–0,084 / 0,096–0,099 | 204,2 МиБ / 92,7 МиБ |
| Выключена | 790–854 / 341–423 | 310–311 / 471–532 | 0,087–0,089 / 0,101–0,107 | 283,3–285,2 МиБ / 161,7–162,6 МиБ |

Во всех четырёх прогонах нативный RunOptions вернул прерывание ORT через 5,38–5,76 мс от начала операции при запросе отмены через 5 мс. Отменённый результат содержал ноль выданных отсчётов. Следующий рендер в той же сессии прошёл. Отдельный тест трижды создал и закрыл сессию с CPU arena. PSS после рендера составил 144,7/147,7/147,9 МиБ, после закрытия сессий — 97,4/97,3/97,3 МиБ. После закрытия окружения и dlclose осталось 82,5 МиБ при исходных 1,1 МиБ. Замер отражает остаток процесса и его аллокаторов. Эти три цикла не устанавливают отсутствие утечек при длительном использовании.

Для первого телефона выбрать CPU arena. Полезность настройки измерена на Linux с другим бинарником той же версии. Сравнение не включает фонемизацию, аудиофокус или время до первого звука и не подтверждает выполнение целевых порогов на Android.

## Воспроизведение

Python 3.12 x86_64 и C++17. Установить инструменты только в отдельное окружение. Модель и JSON подготовить отдельно из пинованной ревизии аудирования. Загрузка AAR нужна только для заголовков. По сети не передаются данные для инференса.

    lab=tools/voice-lab/ort-arm64-spike
    model=/path/to/ru_RU-denis-medium.onnx
    work="$(mktemp -d)"
    python3.12 -m venv "$work/venv"
    . "$work/venv/bin/activate"
    python -m pip install piper-tts==1.8.0 onnxruntime==1.27.0 numpy==2.5.3
    export PYTHONDONTWRITEBYTECODE=1
    curl -fLsS https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/onnxruntime-android-1.27.0.aar -o "$work/headers.aar"
    DENIS_CONFIG="$model.json" python -m unittest discover -s "$lab" -v
    python "$lab/fixtures.py" --config "$model.json" --header "$work/fixtures.inc"
    bash "$lab/build.sh" host "$work/headers.aar" "$work/fixtures.inc" "$work/host"
    ort="$(find "$work/venv" -name libonnxruntime.so.1.27.0 -print -quit)"
    "$work/host/probe-host" --self-test
    bash "$lab/run-host.sh" "$work/host/probe-host" "$ort" "$model" release-check
    for mode in arena no-arena no-arena arena; do
      bash "$lab/run-host.sh" "$work/host/probe-host" "$ort" "$model" 2 "$mode"
    done
    export ANDROID_NDK_HOME=/path/to/ndk/28.2.13676358
    bash "$lab/build.sh" arm64 "$work/headers.aar" "$work/fixtures.inc" "$work/android"
    runtime=app/src/main/jniLibs/arm64-v8a/libonnxruntime.so
    readelf -W -h -l -d --dyn-syms "$runtime" "$work/android/probe-arm64"

На доверенном подключённом ARM64-устройстве создать уникальный закрытый каталог. Использовать ADB только для локальной отладки на устройстве с разрешением на исследовательские файлы. Проверить ABI, пины и отсутствие сети при запуске. Пример предполагает наличие sha256sum и timeout в shell устройства:

    adb devices -l
    adb shell getprop ro.product.cpu.abilist
    device_dir="$(adb shell 'mktemp -d /data/local/tmp/c63-ort.XXXXXXXX' | tr -d '\r')"
    [ -n "$device_dir" ] || exit 1
    adb shell chmod 700 "$device_dir"
    adb push "$work/android/probe-arm64" "$device_dir/probe-arm64"
    adb push "$runtime" "$device_dir/libonnxruntime.so"
    adb push "$model" "$device_dir/denis.onnx"
    printf '%s\n' '879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841  denis.onnx' '994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533  libonnxruntime.so' > "$work/device-pins"
    adb push "$work/device-pins" "$device_dir/pins"
    adb shell "cd '$device_dir' && sha256sum -c pins && chmod 700 probe-arm64 && ./probe-arm64 --self-test"
    adb shell "cd '$device_dir' && timeout 180 ./probe-arm64 '$device_dir/libonnxruntime.so' denis.onnx 2 arena"
    adb shell "cd '$device_dir' && timeout 180 ./probe-arm64 --release-check '$device_dir/libonnxruntime.so' denis.onnx"
    adb shell "rm -f '$device_dir/probe-arm64' '$device_dir/libonnxruntime.so' '$device_dir/denis.onnx' '$device_dir/pins' && rmdir '$device_dir'"

Для физической приёмки повторить обе конфигурации с чередованием, фиксируя Android, ABI, размер страницы, температуру, CPU, PSS и состояние ASR. Снять холодный запуск, прогретый рендер, RTF, отмену, повторный рендер после отмены и освобождение нескольких сессий. Прирост PSS сравнивать с тем же процессом приложения без TTS. Для отдельного Android-фронтенда сравнить точные ID всех 31 последовательности и затем выполнить прослушивание фраз. Время до первого слышимого звука измерять в отдельной серии.

Сохранить Eugene и готовые клипы. Если нативный ARM64-запуск и права подтверждены, подключение обсуждать после проверки фонемизатора. Использовать сериализованный WakeController.handoff и один запрос фокуса из WakeFeedback. Передавать PCM к воспроизведению только при совпадении токена фазы и сессии. Блокировка, остановка и потеря фокуса инвалидируют токен. После частичного звука повтор не запускается. Микрофон возвращается один раз после освобождения аудио. Правила безопасности, ASR, Telegram, V7 и работа Alpha1 остаются в своих треках.
