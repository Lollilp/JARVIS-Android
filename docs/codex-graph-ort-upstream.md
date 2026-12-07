# C63-TTS-05 · Microsoft ONNX Runtime для стенда графа Denis

База — `84a0127f57b7fc2555c02119595c4d70b28c3a55`. Ветка — `codex/beta63-graph-ort-upstream`. Объём изменений ограничен лабораторией `tools/voice-lab/graph-device-handoff/` и этим отчётом. [Issue №6](https://github.com/Lollilp/JARVIS-Android/issues/6)

## Решение

**GO для воспроизводимой локальной неподписанной сборки Microsoft-профиля.** Найдено точное совпадение полного AAR в двух каналах Microsoft, зафиксированы официальный коммит и идентификатор сборки. Профиль использует собственный package ID и ровно один ARM64 ORT. [Maven Central](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/) · [Пакет Microsoft в NuGet](https://www.nuget.org/packages/Microsoft.ML.OnnxRuntime/1.27.0)

**NO-GO для последующей подписи и передачи бинарника на текущих доказательствах.** Пакет Microsoft содержит применимые общие уведомления, включая Eigen/MPL-2.0. Не подтверждён точный состав файлов, вошедших в Android ELF, и способ получения соответствующих исходников компонентов с требованиями MPL §3.2. Также не подтверждён комплект уведомлений конкретного NDK r28, использованного Microsoft для ORT. Отдельная подпись и аппаратный прогон требуют решения после закрытия этих пунктов. Пакетные уведомления приложены к локальной сборке в исходном виде. [Ведомость пакета Microsoft](https://api.nuget.org/v3/catalog0/data/2026.06.16.15.00.29/microsoft.ml.onnxruntime.1.27.0.json) · [MPL 2.0 §3.2](https://www.mozilla.org/en-US/MPL/2.0/#distribution-of-executable-form)

## Что подтверждено

| Объект или свойство | Результат |
| --- | --- |
| Maven `com.microsoft.onnxruntime:onnxruntime-android:1.27.0` | 44 532 227 байт. SHA-256 `077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb`. Опубликованный Maven SHA-1 тоже совпал. |
| NuGet `Microsoft.ML.OnnxRuntime 1.27.0` | 134 994 248 байт. SHA-256 `c725e8cefdfe4de08befb9f79b3f218c162439cdcdb97cbbb5192888d58ea669`. SHA-512 совпал с публичным каталогом NuGet. Вложенный `runtimes/android/native/onnxruntime.aar` побайтово идентичен Maven AAR. |
| Коммит и сборка Microsoft | В `.nuspec` указаны `refs/heads/rel-1.27.0`, полный Git SHA `8f0278c77bf44b0cc83c098c6c722b92a36ac4b5` и Azure DevOps build `1263613`. Строка сборки в ELF содержит `8f0278c77b`. Анонимный запрос точного дерева исходников через API GitHub и codeload вернул HTTP 404. Страница и API сборки Azure вместо отчёта вернули HTML входа (HTTP 203). |
| Точный Android ARM64 ELF Microsoft | 27 985 944 байта. SHA-256 `12c870ee77349d0e80e0d85eb293849ebe8f56717a81eec62b53ecb1446e7de8`. ELF64 AArch64, записанная в ELF цель API 24, NDK r28 `13004108`, GNU Build ID `e66542e7cab1dc1fa620f99b5f50b01746d403d4`. Все загрузочные сегменты совместимы с 16 КиБ. |
| Интерфейс и системные зависимости | Заголовок `onnxruntime_c_api.h` объявляет API 27, SHA-256 `c4ed26d7bbc7b649c1c38622424d88dfb1a28e3d3594c5f1456cf458814e8381`. ELF экспортирует `OrtGetApiBase@@VERS_1.27.0` и CPU provider. `DT_NEEDED` содержит только `libdl.so`, `liblog.so`, `libandroid.so`, `libm.so`, `libc.so`. Вызов `GetApi(27)` с этим ELF и запуск на Android остаются аппаратной проверкой. |

Источники по идентичности артефакта и сборке. Detached-подпись Maven опубликована. Доверенную проверку ключа в этой среде подтвердить не удалось, поэтому результат опирается на HTTPS-координаты, каталог NuGet и полное побайтовое совпадение AAR. `sources.jar` содержит исходники Java-обёртки, без нативной части и ведомости линковки. Лицензионные файлы находятся в корне NuGet, рядом с вложенным точным Android AAR. [Maven AAR и материалы](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/) · [Каталог NuGet](https://api.nuget.org/v3/catalog0/data/2026.06.16.15.00.29/microsoft.ml.onnxruntime.1.27.0.json) · [Сборка Microsoft](https://aiinfra.visualstudio.com/Lotus/_build/results?buildId=1263613) · [Коммит Microsoft](https://github.com/microsoft/onnxruntime/commit/8f0278c77bf44b0cc83c098c6c722b92a36ac4b5)

## Ведомость APK и открытый вопрос

| Что включено | Происхождение и документы |
| --- | --- |
| Один `libonnxruntime.so` Microsoft | Точный ARM64-файл из Maven AAR, подтверждённый NuGet. MIT/LICENSE из того же NuGet имеет SHA-256 `c250d6278f0b47a6439fb7592b08b58a55eb9f535aa49a1db63211c3f982b674`. Пакетный ThirdPartyNotices имеет SHA-256 `fb0af774b4d7cffc5b9d046f2aaeade2f37df2f80abf8033c95dfffcc77a8866`. |
| `libc63graph.so` | Исходный C API-пробник и JNI стенда. Статический C++ runtime из NDK r28c `28.2.13676358`. В APK включён его `NOTICE.toolchain`, SHA-256 `789714a9076571c580cf531bdcebec776a4d889c12c3c1108adafc6e4338710a`. Заголовки ORT взяты из того же Maven AAR. |
| Kotlin/Java-библиотеки, прочие ABI, данные голоса | В APK входят только Java-код стенда, манифест, два ARM64 ELF и три уведомления. Обёртка ORT Java/JNI, Sherpa, веса Denis, конфигурация модели, eSpeak, словари и аудио отсутствуют. |

Метки в ELF сопоставлены с разделами официального ThirdPartyNotices для ONNX, Protobuf, FlatBuffers, Abseil, RE2, SafeInt, GSL, cpuinfo, nlohmann/json, Eigen и XNNPACK. В бинарнике присутствуют признаки нативного C++ runtime и NNAPI. Наблюдения указывают на компоновку, но не задают исчерпывающий SBOM или точные версии всех статически связанных единиц. Условия MIT, Apache-2.0, BSD и MPL проверяются по конкретным компонентам. В частности, наличие текста MPL в APK не закрывает предоставление исходной формы файлов, к которым применяется §3.2. Следующий достаточный шаг — получить опубликованную ведомость/логи **build 1263613** либо эквивалентную связку точного ревью исходников, зафиксированных зависимостей, конфигурации Android ARM64 и информации об исходной форме MPL-компонентов, а также полные уведомления инструментария ORT. С Microsoft и сторонними сборщиками контакта не было. [Каталог NuGet](https://api.nuget.org/v3/catalog0/data/2026.06.16.15.00.29/microsoft.ml.onnxruntime.1.27.0.json) · [Android NDK r28](https://github.com/android/ndk/wiki/Changelog-r28)

### Штатный JARVIS ORT

Бинарник JARVIS остаётся `994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533`. Его строка `8f0278c` согласуется с префиксом коммита Microsoft. Происхождение пакета Sherpa от точного ELF установлено в C63-TTS-04. В ELF есть Abseil `lts_20250814`, тогда как опубликованный сценарий сборщика ссылается на `deps.txt` с Abseil 20240116.0. Новых авторитетных материалов, связывающих полный состав сборки с этим SHA-256, нет. Microsoft AAR имеет другие байты, размер и системные зависимости. Его результаты нельзя использовать как показатели штатного ORT. [Аудит штатного бинарника](codex-graph-device-handoff.md#точный-ort-в-существующем-android-приложении)

## Воспроизведение и аппаратный протокол

Linux x86_64, JDK 17+, Python 3.11+, SDK `android-37.0`, Build Tools `37.0.0`, NDK r28c `28.2.13676358`. Сборка не использует Gradle основного приложения. AAR и NuGet проверяются перед упаковкой, в том числе совпадение вложенного AAR, ARM64-файла и уведомлений. Скрипт сохраняет `upstream-provenance.json` и `SHA256SUMS.txt` локально. Для прежнего профиля сохранена исходная команда из C63-TTS-04. В обоих профилях добавлены поля `ort_profile` и `ort_sha256` в числовой отчёт, из-за чего хеш старого APK изменился при неизменном штатном ORT. [Рецепт прежнего профиля](codex-graph-device-handoff.md#воспроизведение-без-подписи)

```bash
lab=tools/voice-lab/graph-device-handoff
work="$(mktemp -d)"
export JAVA_HOME=/path/to/jdk ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
curl -fLsS https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/onnxruntime-android-1.27.0.aar -o "$work/microsoft.aar"
curl -fLsS https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/1.27.0/microsoft.ml.onnxruntime.1.27.0.nupkg -o "$work/microsoft.nupkg"
python3 -B "$lab/test/test_upstream_inputs.py" "$work/microsoft.aar" "$work/microsoft.nupkg"
bash "$lab/build.sh" --upstream "$work/microsoft-one" "$work/microsoft.aar" "$work/microsoft.nupkg"
bash "$lab/build.sh" --upstream "$work/microsoft-two" "$work/microsoft.aar" "$work/microsoft.nupkg"
cmp "$work/microsoft-one/denis-graph-upstream-unsigned.apk" "$work/microsoft-two/denis-graph-upstream-unsigned.apk"
```

Профиль Microsoft — `io.jarvis.c63graphlab.upstream`, минимальный API 32, CPU arena включена. Пакет графовой лаборатории со штатным ORT сохраняет `io.jarvis.c63graphlab`. Оба варианта используют тот же локальный SAF-импорт исходных файлов Denis, пины, кэш, `synthetic-ipa-1` (12 наборов / 16 последовательностей), ограничение по памяти и месту, стоп при выходе с экрана, блокировку и защиту от устаревших результатов. Для будущей проверки использовать тот же протокол C63-TTS-04, сверяя в JSON `ort_profile=microsoft-maven-1.27.0` и полный хеш ORT. Снять холодное открытие, p95 прогретого рендера ≤750 мс, p95 RTF ≤0,5 и прирост пика PSS ≤256 МиБ. Отдельно проверить нативную отмену, отмену кнопкой, возврат после блокировки и три цикла закрытия сессий. Подпись, если будет отдельно разрешена после закрытия лицензионных пунктов, выполняется лабораторным сертификатом по уже согласованной процедуре. После установки для этих шагов ПК не нужен. [Аппаратный протокол и отдельная подпись](codex-graph-device-handoff.md#последующая-подпись-и-тест-без-компьютера)

## Фактические результаты

| Проверка | Статус |
| --- | --- |
| Верификация поставки Microsoft | 2/2 интеграционных теста. Проверены точная пара AAR/NuGet, SHA-256 ARM64 и оригинальных уведомлений, отклонение повреждённого AAR и подмены NuGet. |
| JVM и JNI-регрессия | Пройдены предохранители ABI/API/RAM/места, атомарный импорт и очистка, отмена и отбрасывание устаревшей/повторной доставки, фиксированные последовательности. Linux JNI smoke прошёл нативную отмену, следующий рендер и три освобождения сессии на Linux ORT. Прошлый бенчмарк Linux не повторялся. |
| Android ARM64 | Две Microsoft-сборки совпали побайтово. Контрольная сборка с прежним ORT прошла. Проверены ZIP и ELF 16 КиБ, одиночный ORT правильного профиля, маркеры отчёта, манифест без разрешений, уведомления и отсутствие подписи. |
| Смартфон | **NOT RUN.** ADB не обнаружил устройств. Совместимость исполнения графа с точным Android ELF, аппаратные метрики и жизненный цикл ожидают проверки. |

| Неподписанный локальный файл | Размер | SHA-256 |
| --- | ---: | --- |
| `denis-graph-upstream-unsigned.apk` | 35 129 993 байта | `e1837d97747f1578653b37b988fd7f4d7b8d21bcbe0f61db795608a1de7cf363` |
| `denis-graph-unsigned.apk` с прежним ORT | 28 832 969 байт | `05866a171378a349e1ee4a47161f3e1608548b02a67c25c3a5645fd48519f35d` |
| `libc63graph.so` в обоих | Одинаковые байты | `d3a50008a3d8b20bff54057efbd7d3802102525aecb79ccefbf4d81bc9683333` |

Если ведомость для обоих готовых ELF останется недоступной, сохранить Eugene и продолжить основной трек. Для отдельного стенда рассмотреть один согласованный вариант ORT, поставляемый с проверяемой Android-ведомостью и соответствующими исходниками, либо собрать лабораторный ORT из такой ревизии с фиксированными зависимостями и полным комплектом уведомлений. Сравнение проводить только на том же Denis и `synthetic-ipa-1` под отдельной меткой. Штатный runtime, `main`, Alpha1, ASR, V7 и Telegram этим изменением не затронуты.
