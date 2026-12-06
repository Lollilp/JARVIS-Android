package com.desmond.cloudcore;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.os.PowerManager;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

public class CloudLabActivity extends Activity {
    private static final int MIC_PERMISSION = 1;
    private static final int EXPORT_REPORT = 2;
    private static final int IMPORT_LIBRARY = 3;
    private static final VoiceExperiment.Lane[] LANES = VoiceExperiment.Lane.values();
    private static final String[] INTENT_PROFILES = {
            "Строгий", "Морфологический · основной кандидат", "Нечёткий", "Семантический · диагностическая оценка"
    };
    private static final int[] INTENT_THRESHOLDS = {80, IntentEngine.DEFAULT_THRESHOLD, 90, 95};
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final LocalVosk vosk = new LocalVosk();
    private final AtomicLong zipEpoch = new AtomicLong();
    private final AdaptiveAsrRuntime adaptive = new AdaptiveAsrRuntime(worker, SystemClock::elapsedRealtime,
            this::openAdaptiveZipformer, () -> ui.post(this::renderRuntime));
    private RuntimeTelemetry runtimeTelemetry = new RuntimeTelemetry(), preloadTelemetry = new RuntimeTelemetry();
    private CloudVerification.Mode previousMode = CloudVerification.Mode.LOCAL_ONLY;
    private VoiceExperiment.Selection previousExperiment = VoiceExperiment.Selection.OFF;
    private Button retryZip, cancelZip;
    private TextView runtimeStatus;
    private boolean zipPreloading, zipCancelPending;
    private VoiceExperiment.Lane lastHybridLane;
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) leaveScreen(AdaptiveAsrRuntime.Release.SCREEN_OFF);
        }
    };
    private final EnumMap<LabScore.Scenario, TrialStats[]> stats = new EnumMap<>(LabScore.Scenario.class);
    private final TrialRunner.Result[] lastResults = new TrialRunner.Result[LANES.length];
    private final VoiceExperiment.Observation[] lastExperiments = new VoiceExperiment.Observation[LANES.length];
    private Spinner mode, condition, intentThreshold, voiceExperiment, seriesEnvironment, seriesSpeech;
    private final ContextualDialogue dialogue = new ContextualDialogue();
    private final Runnable dialogueTick = this::renderDialogue;
    private final EnumMap<DualAsr.End, Long> dualEndings = new EnumMap<>(DualAsr.End.class);
    private boolean zipformerFirst;
    private int dualProgress;
    private Button cancelDual;
    private android.widget.ProgressBar dualBar;
    private TextView dualStatus;
    private IntentEngine intentEngine;
    private CheckBox useContext;
    private Button cancelDialogue, reviewCloud, cancelVerification;
    private TextView dialogueStatus, hybridStatus;
    private ContextualDialogue.Result lastContextual;
    private HybridIntelligenceRouter.Decision lastHybrid;
    private AlertDialog reviewDialog;
    private PcmClip reviewAudio;
    private CloudVerification verification = new CloudVerification();
    private final Runnable expireReview = this::expireVerification;
    private LanguageLibraryStore libraryStore;
    private LanguageLibraryStore.Selection librarySelection;
    private TestSeries testSeries;
    private Button record, play, run, viewTranscript, clear, export, editGatewayToken, saveGateway, loadGateway, forgetGateway;
    private Button downloadLibrary, importLibrary, rollbackLibrary;
    private GatewayCredentials credentials;
    private EditText origin;
    private TextView tokenStatus, prompt, state, pcmStatus, counters, libraryStatus;
    private AlertDialog tokenDialog, transcriptDialog;
    private String gatewayToken = "";
    private ManualCapture capture;
    private Runnable captureDeadline;
    private ClipPlayback playback;
    private PcmClip clip;
    private PcmDiagnostics audioDiagnostics;
    private ManualCapture.Timing lastCaptureTiming;
    private long captureReadyUiQueueMs = -1;
    private VoiceMetrics.Mic micStats = new VoiceMetrics.Mic();
    private LabScore.Scenario lastScenario;
    private Run active;
    private long generation, captureOwner;
    private DialogueCapture capturedDialogue;

    private record DialogueCapture(ContextualDialogue.Ticket ticket) {}
    private boolean visible, captureReady, stopping;
    private boolean libraryBusy, choosingLibrary;
    private final AtomicBoolean destroyed = new AtomicBoolean();
    private String message = "";
    private String pendingReport;
    private long reservedMicros;

    private static final class Run {
        final AtomicBoolean cancelled = new AtomicBoolean();
        final CloudClient cloud;
        final boolean dual, zip;
        Run(CloudClient cloud, boolean dual, boolean zip) {
            this.cloud = cloud;
            this.dual = dual;
            this.zip = zip;
        }
        synchronized void deliver(Handler handler, Runnable update) {
            if (!cancelled.get()) handler.postAtTime(update, this, SystemClock.uptimeMillis());
        }
        synchronized void cancel(Handler handler) {
            cancelled.set(true);
            handler.removeCallbacksAndMessages(this);
            if (cloud != null) cloud.cancel();
        }
    }

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        content.setPadding(pad, pad, pad, pad);
        var scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
        label(content, "Запишите тестовую фразу до 10 секунд. Обработка начнётся после нажатия отдельной кнопки.");
        mode = spinner(content, new String[]{"LOCAL_ONLY · без облака", "CLOUD_MOCK · офлайн-имитация",
                "CLOUD_VERIFICATION · через шлюз по подтверждению"});
        mode.setId(R.id.lab_mode);
        mode.setSaveEnabled(false);
        voiceExperiment = spinner(content, new String[]{"Штатный PCM · без экспериментов",
                "Сравнить PCM: громкость, шум, края", "То же сравнение и N-best Vosk", "Dual ASR · Vosk и Zipformer INT8", "Local Zipformer INT8 · эксперимент"});
        voiceExperiment.setSaveEnabled(false);
        runtimeStatus = label(content, "");
        retryZip = button(content, "Загрузить Zipformer", view -> preloadZip(true));
        cancelZip = button(content, "Остановить Zipformer", view -> cancelZip());
        useContext = new CheckBox(this);
        useContext.setText(R.string.hybrid_opt_in);
        useContext.setSaveEnabled(false);
        content.addView(useContext);
        dialogueStatus = label(content, "");
        cancelDialogue = button(content, "Закончить уточнение", view -> {
            endDialogue(ContextualDialogue.End.MANUAL_RESET);
            lastContextual = null;
            render();
        });
        useContext.setOnCheckedChangeListener((button, enabled) -> {
            endDialogue(ContextualDialogue.End.MODE_CHANGED);
            lastContextual = null;
            lastHybrid = null;
            dropReviewAudio();
            render();
        });
        hybridStatus = label(content, "");
        reviewCloud = button(content, "Сверить намерение", view -> askCloudReview());
        cancelVerification = button(content, "Отменить сверку", view -> {
            endVerification(CloudVerification.Cause.USER);
            message = "Сверка отменена.";
            render();
        });
        String[] scenarios = Arrays.stream(LabScore.Scenario.values())
                .map(item -> item.title).toArray(String[]::new);
        condition = spinner(content, scenarios);
        prompt = label(content, "");
        seriesEnvironment = spinner(content, Arrays.stream(TestSeries.Environment.values())
                .map(value -> value.title).toArray(String[]::new));
        seriesSpeech = spinner(content, Arrays.stream(TestSeries.Speech.values())
                .map(value -> value.title).toArray(String[]::new));
        IntentEngine builtIn;
        try (var input = getAssets().open(CommandLibrary.ASSET)) {
            builtIn = CommandLibrary.load(input);
        } catch (java.io.IOException | org.json.JSONException invalidLibrary) {
            builtIn = new IntentEngine(0, java.util.List.of());
        }
        libraryStore = new LanguageLibraryStore(getNoBackupFilesDir().toPath().resolve("language-library"),
                builtIn, SignedLibraryUpdate.trustedKey());
        librarySelection = libraryStore.current();
        intentEngine = librarySelection.engine();
        libraryStatus = label(content, "");
        downloadLibrary = button(content, "Загрузить подписанную библиотеку", view -> updateLibrary(this::downloadUpdate));
        importLibrary = button(content, "Импортировать пакет языка", view -> chooseLibrary());
        rollbackLibrary = button(content, "Откатить библиотеку", view -> updateLibrary(libraryStore::rollback));
        intentThreshold = spinner(content, Arrays.stream(INTENT_THRESHOLDS)
                .mapToObj(value -> "Порог нечёткой гипотезы · " + value + "%").toArray(String[]::new));
        intentThreshold.setSelection(1);
        origin = field(content, "Адрес шлюза https://…", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        origin.setId(R.id.gateway_origin);
        tokenStatus = label(content, "");
        tokenStatus.setId(R.id.gateway_token_status);
        editGatewayToken = button(content, "Ввести токен шлюза", view -> showGatewayTokenDialog());
        editGatewayToken.setId(R.id.gateway_token_edit);
        credentials = new GatewayCredentials(this);
        origin.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                gatewayToken = "";
                render();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        saveGateway = button(content, "Сохранить шлюз в Keystore", view -> saveGateway());
        loadGateway = button(content, "Загрузить сохранённый шлюз", view -> loadGateway());
        forgetGateway = button(content, "Удалить сохранённый шлюз", view -> forgetGateway());
        label(content, "Любая проба сначала обрабатывается локально. Для реальной сверки используйте тестовые фразы без личных данных.");
        record = button(content, "Записать фрагмент", view -> recordClick());
        playback = new ClipPlayback(this, ui, played -> {
            message = played ? "Прослушивание завершено." : "Прослушивание прервано.";
            render();
        });
        play = button(content, "Прослушать фрагмент", view -> playClick());
        run = button(content, "Обработать фрагмент", view -> startTrial());
        dualBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        dualBar.setMax(100);
        content.addView(dualBar);
        dualStatus = label(content, "");
        cancelDual = button(content, "Остановить Dual ASR", view -> {
            if (active == null || !active.dual || active.cancelled.get()) return;
            active.cancel(ui);
            dualEndings.merge(DualAsr.End.CANCELLED, 1L, Long::sum);
            message = "Остановка после текущего шага…";
            render();
        });
        viewTranscript = button(content, "Текст последней пробы", view -> showTranscript());
        viewTranscript.setId(R.id.last_transcript);
        export = button(content, "Сохранить обезличенный отчёт JSON", view -> exportReport());
        clear = button(content, "Отменить и очистить", view -> {
            discard(ContextualDialogue.End.MANUAL_RESET);
            zipEpoch.incrementAndGet();
            zipPreloading = zipCancelPending = false;
            worker.execute(adaptive::reset);
            verification = new CloudVerification();
            runtimeTelemetry = new RuntimeTelemetry();
            preloadTelemetry = new RuntimeTelemetry();
            dialogue.clearHistory();
            stats.clear();
            dualEndings.clear();
            zipformerFirst = false;
            dualProgress = 0;
            micStats = new VoiceMetrics.Mic();
            testSeries = null;
            pendingReport = null;
            reservedMicros = 0;
            message = "Сеанс очищен.";
            render();
        });
        state = label(content, "");
        pcmStatus = label(content, "");
        counters = label(content, "");
        var callback = new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (parent == mode || parent == voiceExperiment) syncSelection();
                render();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        };
        mode.setOnItemSelectedListener(callback);
        condition.setOnItemSelectedListener(callback);
        voiceExperiment.setOnItemSelectedListener(callback);
    }

    private static TextView label(LinearLayout layout, String text) {
        TextView label = new TextView(layout.getContext());
        label.setTextSize(16);
        label.setText(text);
        layout.addView(label);
        return label;
    }

    private Spinner spinner(LinearLayout layout, String[] values) {
        Spinner spinner = new Spinner(this);
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, values);
        spinner.setAdapter(adapter);
        layout.addView(spinner);
        return spinner;
    }

    private EditText field(LinearLayout layout, String hint, int inputType) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(inputType);
        field.setSingleLine(true);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        layout.addView(field);
        return field;
    }

    private Button button(LinearLayout layout, String title, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(title);
        button.setOnClickListener(listener);
        layout.addView(button);
        return button;
    }

    @Override protected void onStart() {
        super.onStart();
        var filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenOff, filter);
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        if (zipSelected()) preloadZip(false);
        render();
    }

    @Override protected void onPause() {
        leaveScreen(AdaptiveAsrRuntime.Release.BACKGROUND);
        super.onPause();
    }

    private void leaveScreen(AdaptiveAsrRuntime.Release reason) {
        if (!visible) return;
        visible = false;
        if (tokenDialog != null) tokenDialog.dismiss();
        if (zipSelected()) invalidateZip(reason, true);
        endVerification(reason == AdaptiveAsrRuntime.Release.SCREEN_OFF
                ? CloudVerification.Cause.LOCKED : CloudVerification.Cause.BACKGROUND);
        discard(ContextualDialogue.End.BACKGROUND);
        message = "";
    }

    @Override protected void onStop() {
        unregisterReceiver(screenOff);
        gatewayToken = "";
        super.onStop();
    }

    @SuppressWarnings("deprecation")
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) handleMemoryPressure();
    }

    @SuppressWarnings("deprecation")
    @Override public void onLowMemory() {
        super.onLowMemory();
        handleMemoryPressure();
    }

    private void handleMemoryPressure() {
        if (destroyed.get()) return;
        if (active != null && active.zip && !active.cancelled.get()) {
            active.cancel(ui);
            runtimeTelemetry.outcomes.merge(AdaptiveAsrRuntime.Outcome.RESOURCE_LIMIT, 1L, Long::sum);
        }
        if (zipSelected()) {
            endDialogue(ContextualDialogue.End.REFUSED);
            dropReviewAudio();
            message = "Zipformer остановлен из-за нехватки памяти.";
        }
        invalidateZip(AdaptiveAsrRuntime.Release.MEMORY, true);
        render();
    }

    @Override protected void onDestroy() {
        endVerification(CloudVerification.Cause.BACKGROUND);
        destroyed.set(true);
        zipEpoch.incrementAndGet();
        worker.execute(() -> {
            try {
                adaptive.release(AdaptiveAsrRuntime.Release.DESTROYED);
                vosk.close();
            } finally {
                timer.shutdown();
            }
        });
        worker.shutdown();
        super.onDestroy();
    }

    private void showTranscript() {
        if (!visible || active != null || capture != null || lastScenario == null || transcriptDialog != null) return;
        var columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        columns.setPadding(pad, pad / 2, pad, pad / 2);
        columns.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        columns.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        var body = new ScrollView(this);
        body.addView(columns);
        label(columns, lastScenario.title + (lastScenario.reference.isEmpty() ? "" : "\nЭталон: " + lastScenario.reference));
        label(columns, "Ожидаемое намерение · " + intentTitle(lastScenario.expectedIntent));
        for (int i = 0; i < lastResults.length; i++) {
            var item = lastResults[i];
            if (item == null) continue;
            boolean mock = item.cloud() != null && item.cloud().mock();
            label(columns, "\n" + LANES[i].title + (mock ? " · имитация" : ""));
            var experimental = lastExperiments[i];
            if (experimental != null && experimental.pcm() != null) {
                label(columns, formatPcm(experimental.pcm()));
                label(columns, String.format(Locale.ROOT, "Подготовка PCM %.2f мс", experimental.preparationNs() / 1e6));
                label(columns, hybridText(experimental.hybrid()));
            }
            if (item.error() != null) {
                label(columns, errorText(item.error()));
                continue;
            }
            var recognition = item.recognition();
            label(columns, "Ответ движка");
            label(columns, displayTranscript(recognition.raw()));
            label(columns, "После нормализации");
            label(columns, displayTranscript(recognition.normalized()));
            label(columns, "Форма ASR · " + grammarTitle(GrammarEvidence.from(item.intents()))
                    + (recognition.score().exact() ? " · совпала с эталоном" : " · отличается от эталона"));
            IntentRouter.plan(item.intents()).ifPresent(route ->
                    label(columns, "Маршрут диагностики · " + route.intentId()));
            if (experimental != null && LANES[i] == VoiceExperiment.Lane.NBEST) {
                label(columns, "Нижние гипотезы · " + experimental.alternatives()
                        + (experimental.lowerNameOnly() ? " · точное имя найдено только ниже первого варианта" : "")
                        + (experimental.lowerCommand() ? " · найдена полная фраза в нижней гипотезе" : ""));
            }
            for (int profile = 0; profile < item.intents().length; profile++) {
                var outcome = item.intents()[profile];
                var intent = outcome.decision();
                label(columns, INTENT_PROFILES[profile] + " · " + decisionText(intent));
                label(columns, intentReasonText(intent.reason()));
                if (outcome.candidate() != null) label(columns, "Гипотеза · "
                        + intentTitle(outcome.candidate().intent()) + " · " + outcome.candidate().score() + "%");
            }
        }
        if (lastHybrid != null) label(columns, hybridText(lastHybrid));
        if (lastContextual != null) {
            label(columns, "Контекст · " + decisionText(lastContextual.decision()));
            label(columns, intentReasonText(lastContextual.decision().reason()));
        }
        var dialog = new AlertDialog.Builder(this)
                .setTitle("Текст последней пробы")
                .setView(body)
                .setPositiveButton("Закрыть", null)
                .create();
        java.util.Objects.requireNonNull(dialog.getWindow()).addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(ignored -> {
            for (int i = 0; i < columns.getChildCount(); i++) ((TextView) columns.getChildAt(i)).setText("");
            if (transcriptDialog == dialog) transcriptDialog = null;
        });
        transcriptDialog = dialog;
        dialog.show();
    }

    private static String displayTranscript(String text) {
        return text.isEmpty() ? "⟨пустой результат⟩" : text;
    }

    private static String intentTitle(IntentEngine.Intent intent) {
        return intent.equals(IntentEngine.Intent.NONE) ? "нет команды" : intent.id();
    }

    private static String decisionText(IntentEngine.Decision decision) {
        return switch (decision.disposition()) {
            case ACCEPT -> "Принято для диагностики · " + intentTitle(decision.intent());
            case CLARIFICATION_REQUIRED -> "Нужно уточнение · " + choicesText(decision.choices());
            case REJECT -> "Отклонено";
        };
    }

    private static String choicesText(java.util.Set<IntentEngine.Intent> choices) {
        return choices.stream().map(choice -> switch (choice.id()) {
            case "SHOW_TIME" -> "время";
            case "SHOW_DATE" -> "дата";
            case "BATTERY_STATUS" -> "заряд";
            case "SMART_INBOX" -> "сообщения";
            default -> choice.id();
        }).sorted().collect(java.util.stream.Collectors.joining(" / "));
    }

    private static String grammarTitle(GrammarEvidence evidence) {
        return switch (evidence) {
            case APPROVED_TEMPLATE -> "совпала со скомпилированным шаблоном";
            case APPROVED_LITERAL -> "совпала с явной разрешённой фразой";
            case AGREEMENT_MISMATCH -> "распознано нарушение согласования";
            case SAFETY_REJECTED -> "отклонена защитными правилами";
            case INVALID_FORMAT -> "неподдерживаемый формат";
            case UNREGISTERED -> "формулировка вне известных шаблонов";
            case UNAVAILABLE -> "библиотека недоступна";
        };
    }

    private static String intentReasonText(IntentEngine.Reason reason) {
        return switch (reason) {
            case ALLOWED_PHRASE -> "Полная фраза совпала с разрешённой формой. Результат диагностики.";
            case INFLECTED_FORM -> "Полная фраза совпала со словоформой из словаря.";
            case SYNONYM -> "Полная фраза совпала с указанным в библиотеке синонимом.";
            case ALTERNATIVE -> "Полная фраза совпала с указанной в библиотеке формулировкой.";
            case PHONETIC_FORM -> "Полная фраза совпала с явным фонетическим вариантом команды.";
            case EMPTY -> "В ответе распознавателя нет слов.";
            case NEGATION -> "Обнаружено отрицание.";
            case NAME_REQUIRED -> "Первое слово не совпало с именем «Джарвис».";
            case COMMAND_MISSING -> "После имени нет команды.";
            case EXTRA_WORDS -> "После полного совпадения команды есть лишние слова.";
            case UNSUPPORTED_COMMAND -> "Формулировка неизвестна выбранному профилю.";
            case AMBIGUOUS_FORM -> "Формат фразы неоднозначен. Проверьте знаки препинания и разделители.";
            case TOO_LONG -> "Фраза превышает лимит длины.";
            case CONFLICT -> "Обнаружен конфликт намерений или несколько команд.";
            case AGREEMENT_MISMATCH -> "Распознанные словоформы не согласованы в известном шаблоне.";
            case CLARIFICATION_REQUIRED -> "Эта фраза соответствует нескольким диагностическим намерениям.";
            case SEMANTIC_HYPOTHESIS -> "Подходит диагностическая гипотеза. Допуск команды не предоставлен.";
            case PROFILE_UNAVAILABLE -> "Для семантической оценки нужна библиотека V6.";
            case FUZZY_CANDIDATE -> "Найдена текстовая гипотеза. Допуска команды нет.";
            case FUZZY_AMBIGUOUS -> "Оценки нескольких намерений слишком близки.";
            case LIBRARY_UNAVAILABLE -> "Библиотека команд недоступна.";
            case CONTEXT_CHOICE -> "Распознан выбор из предложенных вариантов.";
            case CONTEXT_INVALID_CHOICE -> "Ответ не совпал с одним из предложенных вариантов.";
            case CONTEXT_CANCELLED -> "Уточнение отменено.";
            case CONTEXT_NO_PENDING -> "Для этого ответа нет открытого уточнения.";
            case CONTEXT_STALE_REPLY -> "Запись относится к завершившемуся уточнению.";
        };
    }

    private void showGatewayTokenDialog() {
        if (!visible || tokenDialog != null || capture != null || active != null || playback.isPlaying()) return;
        var content = new LinearLayout(this);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, 0, padding, 0);
        EditText input = field(content, "64 символа",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setId(R.id.gateway_token_input);
        input.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Токен шлюза")
                .setView(content)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Применить", null)
                .create();
        // Protect the dialog before attaching the password field to a visible window.
        var window = java.util.Objects.requireNonNull(dialog.getWindow());
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.setOnDismissListener(ignored -> {
            input.getText().clear();
            if (tokenDialog == dialog) tokenDialog = null;
        });
        tokenDialog = dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().strip();
            if (!value.matches("[0-9a-f]{64}")) {
                input.setError("Введите 64 шестнадцатеричных символа (0–9, a–f).");
                return;
            }
            gatewayToken = value;
            dialog.dismiss();
            render();
        });
    }

    private void saveGateway() {
        try {
            credentials.save(new GatewayCredentials.Values(
                    origin.getText().toString().strip(), gatewayToken));
            message = "Адрес и токен сохранены в зашифрованном виде.";
        } catch (Exception failure) {
            message = "Сохранение недоступно. Проверьте адрес, токен и блокировку экрана.";
        }
        render();
    }

    private void loadGateway() {
        try {
            GatewayCredentials.Values values = credentials.load();
            origin.setText(values.origin());
            gatewayToken = values.token();
            message = "Сохранённый шлюз загружен.";
        } catch (Exception failure) {
            message = "Загрузка недоступна. Введите адрес и токен заново.";
        }
        render();
    }

    private void forgetGateway() {
        gatewayToken = "";
        try {
            credentials.forget();
            message = "Сохранённый шлюз удалён.";
        } catch (Exception failure) {
            message = "Удаление не подтверждено. Очистите хранилище приложения в настройках Android.";
        }
        render();
    }

    private void endDialogue(ContextualDialogue.End reason) {
        endVerification(switch (reason) {
            case BACKGROUND -> CloudVerification.Cause.BACKGROUND;
            case MODE_CHANGED -> CloudVerification.Cause.MODE_CHANGED;
            default -> CloudVerification.Cause.RESET;
        });
        dialogue.end(reason, SystemClock.elapsedRealtime());
        ui.removeCallbacks(dialogueTick);
    }

    private void discard(ContextualDialogue.End reason) {
        generation++;
        endDialogue(reason);
        capturedDialogue = null;
        playback.stop();
        if (captureDeadline != null) ui.removeCallbacks(captureDeadline);
        if (capture != null) capture.discard();
        stopping = capture != null;
        if (clip != null) {
            clip.close();
            clip = null;
        }
        if (active != null) active.cancel(ui);
        clearLastTrial();
        pcmStatus.setText("");
    }

    private void clearLastTrial() {
        endVerification(CloudVerification.Cause.NEW_TRIAL);
        lastHybrid = null;
        lastHybridLane = null;
        if (transcriptDialog != null) transcriptDialog.dismiss();
        audioDiagnostics = null;
        lastCaptureTiming = null;
        lastScenario = null;
        lastContextual = null;
        Arrays.fill(lastResults, null);
        Arrays.fill(lastExperiments, null);
    }

    private void playClick() {
        if (!visible || libraryBusy || choosingLibrary || clip == null || capture != null || active != null) return;
        if (playback.isPlaying()) {
            playback.stop();
            message = "Прослушивание остановлено.";
        } else {
            message = playback.start(clip) ? "Прослушивание фрагмента…" : "Не удалось воспроизвести фрагмент.";
        }
        render();
    }

    private void recordClick() {
        if (!visible || libraryBusy || choosingLibrary || active != null || playback.isPlaying()) return;
        if (capture != null) {
            if (captureReady && !stopping) {
                stopping = true;
                if (capturedDialogue != null) dialogue.progress(capturedDialogue.ticket(), SystemClock.elapsedRealtime(),
                        ContextualDialogue.Phase.STOP_REQUESTED);
                capture.finishClip();
                message = "Завершение захвата…";
                render();
            }
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
            message = "После разрешения нажмите кнопку записи ещё раз.";
            render();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (clip != null) {
            clip.close();
            if (capturedDialogue != null) dialogue.abandon(capturedDialogue.ticket(), now, null);
        }
        clip = null;
        clearLastTrial();
        long id = ++generation;
        captureOwner = id;
        capturedDialogue = contextEnabled() ? new DialogueCapture(dialogue.captureRequested(now)) : null;
        captureReady = false;
        captureReadyUiQueueMs = -1;
        capture = new ManualCapture(() -> {
            long queuedAt = SystemClock.elapsedRealtime();
            ui.post(() -> {
                if (!visible || generation != id || captureOwner != id || capture == null) return;
                long delivered = SystemClock.elapsedRealtime();
                if (capturedDialogue != null) dialogue.captureReady(capturedDialogue.ticket(), delivered);
                captureReadyUiQueueMs = delivered - queuedAt;
                captureReady = true;
                message = "Говорите. После фразы нажмите «Закончить запись».";
                render();
            });
        }, result -> ui.post(() -> captureFinished(id, result)));
        message = "Подготовка микрофона…";
        new Thread(capture, "cloud-lab-capture").start();
        captureDeadline = () -> {
            if (id == generation && capture != null) capture.timeout();
        };
        ui.postDelayed(captureDeadline, 11_500);
        render();
    }

    private void captureFinished(long id, ManualCapture.Result result) {
        if (capture == null || captureOwner != id) {
            if (result.clip() != null) result.clip().close();
            return;
        }
        if (captureDeadline != null) ui.removeCallbacks(captureDeadline);
        captureDeadline = null;
        capture = null;
        captureReady = stopping = false;
        if (!visible || generation != id) {
            if (result.clip() != null) result.clip().close();
        } else {
            clip = result.clip();
            if (capturedDialogue != null) {
                long now = SystemClock.elapsedRealtime();
                if (clip == null) {
                    dialogue.abandon(capturedDialogue.ticket(), now, ContextualDialogue.Phase.CAPTURE_FAILED);
                    capturedDialogue = null;
                } else dialogue.progress(capturedDialogue.ticket(), now, ContextualDialogue.Phase.CLIP_READY);
            }
            audioDiagnostics = result.diagnostics();
            lastCaptureTiming = result.timing();
            micStats.add(lastCaptureTiming, captureReadyUiQueueMs, audioDiagnostics);
            message = clip != null ? "Фрагмент готов."
                    : result.failed() ? "Ошибка микрофона." : "Фрагмент короче 250 мс.";
        }
        render();
    }

    private void startTestSeriesIfNeeded() {
        if (testSeries == null) {
            testSeries = TestSeries.start(TestSeries.Environment.values()[seriesEnvironment.getSelectedItemPosition()],
                    TestSeries.Speech.values()[seriesSpeech.getSelectedItemPosition()], intentEngine.libraryVersion);
        }
    }

    private void startTrial() {
        if (!visible || libraryBusy || choosingLibrary || clip == null || capture != null || active != null
                || playback.isPlaying()) return;
        IntentEngine engine = intentEngine;
        startTestSeriesIfNeeded();
        var scenario = scenario();
        int threshold = INTENT_THRESHOLDS[intentThreshold.getSelectedItemPosition()];
        var experiment = selectedExperiment();
        boolean dual = experiment == VoiceExperiment.Selection.DUAL_ASR;
        boolean zip = experiment == VoiceExperiment.Selection.LOCAL_ZIPFORMER;
        if (zip) zipCancelPending = false;
        long scope = zipEpoch.get();
        long requestedAt = SystemClock.elapsedRealtime();
        boolean alternateOrder = zipformerFirst;
        if (dual) {
            zipformerFirst = !zipformerFirst;
            dualProgress = 0;
        }
        Run job = new Run(null, dual, zip);
        active = job;
        lastScenario = scenario;
        PcmClip sample = clip;
        clip = null;
        var dialogCapture = contextEnabled() ? capturedDialogue : null;
        capturedDialogue = null;
        boolean cloudReview = dialogCapture != null && selectedMode() != CloudVerification.Mode.LOCAL_ONLY;
        if (cloudReview && dialogCapture.ticket() == null && selectedMode() == CloudVerification.Mode.CLOUD_VERIFICATION
                && reviewGatewayConfigured() && screenAvailable()) {
            byte[] copy = new byte[sample.length];
            sample.copyChunk(0, copy);
            reviewAudio = new PcmClip(copy, copy.length);
        }
        if (dialogCapture != null) {
            dialogue.progress(dialogCapture.ticket(), SystemClock.elapsedRealtime(), ContextualDialogue.Phase.ASR_STARTED);
        }
        message = "Обработка…";
        var context = getApplicationContext();
        worker.execute(() -> {
            try {
                if (dual) {
                    compareEngines(job, sample, alternateOrder, scenario, engine, threshold);
                } else if (zip) {
                    runAdaptive(job, sample, scope, requestedAt, scenario, engine, threshold, dialogCapture, cloudReview);
                } else if (experiment == VoiceExperiment.Selection.OFF) {
                    TrialRunner.run(TrialRunner.Mode.LOCAL, new TrialRunner.Variant[0], scenario, sample,
                            pcm -> recognizeLocal(pcm, job.cancelled::get),
                            null, engine, threshold, job.cancelled::get, result -> job.deliver(ui, () -> {
                                if (visible && active == job && !job.cancelled.get()) {
                                    update(scenario, result, dialogCapture, cloudReview,
                                            VoiceExperiment.Lane.ORIGINAL, requestedAt);
                                }
                            }));
                } else {
                    var comparison = new ArrayList<VoiceExperiment.Observation>();
                    VoiceExperiment.run(experiment, scenario, sample,
                            (pcm, nbest) -> nbest ? vosk.alternatives(context, pcm, job.cancelled::get)
                                    : new VoskAlternatives.Decoded(recognizeLocal(pcm, job.cancelled::get),
                                            java.util.List.of()),
                            engine, threshold, job.cancelled::get, comparison::add);
                    job.deliver(ui, () -> {
                        if (!visible || active != job || job.cancelled.get()) return;
                        if (comparison.isEmpty()) return;
                        var baseline = comparison.get(0);
                        for (var row : comparison) {
                            int laneIndex = row.lane().ordinal();
                            var statsRow = statsRow(scenario, laneIndex);
                            statsRow.add(row);
                            if (row != baseline) statsRow.pair.add(baseline, row);
                            lastResults[laneIndex] = row.result();
                            lastExperiments[laneIndex] = row;
                        }
                    });
                }
            } finally {
                ui.post(() -> {
                    if (active != job) return;
                    active = null;
                    if (visible && !job.zip) {
                        if (job.cancelled.get()) message = job.dual ? "Сравнение остановлено." : "Сеанс очищен.";
                        else if (!job.dual) message = "Проба завершена.";
                    }
                    render();
                });
            }
        });
        render();
    }

    private void syncSelection() {
        var mode = selectedMode();
        var experiment = selectedExperiment();
        if (mode == previousMode && experiment == previousExperiment) return;
        boolean leavingZip = previousExperiment == VoiceExperiment.Selection.LOCAL_ZIPFORMER;
        previousMode = mode;
        previousExperiment = experiment;
        endDialogue(ContextualDialogue.End.MODE_CHANGED);
        lastContextual = null;
        lastHybrid = null;
        lastHybridLane = null;
        dropReviewAudio();
        if (leavingZip) invalidateZip(AdaptiveAsrRuntime.Release.MODE_CHANGED, false);
        if (visible && zipSelected()) preloadZip(false);
    }

    DualAsr.Session openAdaptiveZipformer(BooleanSupplier stopped) throws Exception {
        if (stopped.getAsBoolean()) throw new IOException("Zipformer opening cancelled");
        vosk.close();
        if (stopped.getAsBoolean()) throw new IOException("Zipformer opening cancelled");
        return new LocalZipformer(getAssets());
    }

    private void preloadZip(boolean retry) {
        if (!visible || !zipSelected() || zipPreloading || (active != null && !active.cancelled.get())) return;
        var state = adaptive.snapshot().state();
        if (retry && state != AdaptiveAsrRuntime.State.FAILED && state != AdaptiveAsrRuntime.State.SUSPENDED
                && state != AdaptiveAsrRuntime.State.UNLOADED) return;
        zipCancelPending = false;
        zipPreloading = true;
        long scope = zipEpoch.get();
        worker.execute(() -> {
            BooleanSupplier stopped = () -> destroyed.get() || zipEpoch.get() != scope;
            try {
                if (stopped.getAsBoolean() || (!retry && adaptive.snapshot().state() != AdaptiveAsrRuntime.State.UNLOADED)) return;
                var context = getApplicationContext();
                if (lowMemory(context)) {
                    adaptive.release(AdaptiveAsrRuntime.Release.MEMORY);
                    vosk.close();
                    return;
                }
                var monitor = new VoiceLoadMonitor(context, timer);
                if (monitor.tooHot()) {
                    ui.post(() -> {
                        if (visible && zipEpoch.get() == scope) {
                            message = "Загрузка Zipformer отложена из-за нагрева.";
                            render();
                        }
                    });
                    return;
                }
                var before = RuntimeTelemetry.Energy.read(context);
                var sample = monitor.start();
                DualAsr.Load load;
                try {
                    adaptive.preload(stopped, monitor::tooHot, retry);
                } finally {
                    load = sample.finish();
                }
                var after = RuntimeTelemetry.Energy.read(context);
                ui.post(() -> {
                    if (visible && zipEpoch.get() == scope) preloadTelemetry.addLoad(load, before, after);
                });
            } finally {
                ui.post(() -> {
                    if (zipEpoch.get() != scope) return;
                    zipPreloading = false;
                    renderRuntime();
                });
            }
        });
        renderRuntime();
    }

    private void invalidateZip(AdaptiveAsrRuntime.Release reason, boolean releaseVosk) {
        zipEpoch.incrementAndGet();
        zipPreloading = false;
        zipCancelPending = reason == AdaptiveAsrRuntime.Release.CANCELLED;
        long scope = zipEpoch.get();
        worker.execute(() -> {
            try {
                adaptive.release(reason);
                if (releaseVosk) vosk.close();
            } finally {
                if (reason == AdaptiveAsrRuntime.Release.CANCELLED) ui.post(() -> {
                    if (zipEpoch.get() != scope) return;
                    zipCancelPending = false;
                    if (visible && zipSelected()) message = "Zipformer остановлен.";
                    render();
                });
            }
        });
    }

    private void cancelZip() {
        if (zipCancelPending) return;
        if (active != null && active.zip && !active.cancelled.get()) {
            active.cancel(ui);
            runtimeTelemetry.outcomes.merge(AdaptiveAsrRuntime.Outcome.CANCELLED, 1L, Long::sum);
            endDialogue(ContextualDialogue.End.MANUAL_RESET);
            dropReviewAudio();
        }
        invalidateZip(AdaptiveAsrRuntime.Release.CANCELLED, true);
        message = "Остановка Zipformer…";
        render();
    }

    private void runAdaptive(Run job, PcmClip pcm, long scope, long requestedAt, LabScore.Scenario scenario,
                             IntentEngine engine, int threshold, DialogueCapture capture, boolean cloudReview) {
        BooleanSupplier stopped = () -> job.cancelled.get() || zipEpoch.get() != scope || destroyed.get();
        try (pcm) {
            if (stopped.getAsBoolean()) return;
            long began = SystemClock.elapsedRealtime();
            var context = getApplicationContext();
            var monitor = new VoiceLoadMonitor(context, timer);
            var before = RuntimeTelemetry.Energy.read(context);
            var sample = monitor.start();
            AdaptiveAsrRuntime.Result response;
            DualAsr.Load load;
            try {
                if (lowMemory(context)) {
                    adaptive.release(AdaptiveAsrRuntime.Release.MEMORY);
                    vosk.close();
                }
                response = adaptive.decode(pcm, buffer -> recognizeLocal(buffer, stopped), stopped,
                        () -> monitor.tooHot() || SystemClock.elapsedRealtime() - requestedAt >= DualAsr.LIMIT_MS);
                if (!stopped.getAsBoolean() && response.text() != null && lowMemory(context)) {
                    adaptive.release(AdaptiveAsrRuntime.Release.MEMORY);
                    vosk.close();
                    response = new AdaptiveAsrRuntime.Result(null, AdaptiveAsrRuntime.Outcome.RESOURCE_LIMIT);
                }
            } finally {
                load = sample.finish();
            }
            var decoded = response;
            if (stopped.getAsBoolean() || decoded.outcome() == AdaptiveAsrRuntime.Outcome.CANCELLED) return;
            long elapsed = SystemClock.elapsedRealtime() - began;
            var after = RuntimeTelemetry.Energy.read(context);
            boolean fallback = decoded.outcome() == AdaptiveAsrRuntime.Outcome.VOSK_FALLBACK;
            var lane = fallback ? VoiceExperiment.Lane.LOCAL_FALLBACK : VoiceExperiment.Lane.LOCAL_ZIPFORMER;
            var result = decoded.text() == null ? TrialRunner.Result.failed(null,
                    decoded.outcome() == AdaptiveAsrRuntime.Outcome.RESOURCE_LIMIT ? TrialRunner.Error.ASR_RESOURCE : TrialRunner.Error.LOCAL,
                    elapsed) : TrialRunner.Result.recognized(null, decoded.text(), elapsed, null, engine, threshold, scenario);
            job.deliver(ui, () -> {
                if (!visible || active != job || stopped.getAsBoolean()) return;
                runtimeTelemetry.outcomes.merge(decoded.outcome(), 1L, Long::sum);
                runtimeTelemetry.workerQueue.add(began - requestedAt);
                runtimeTelemetry.addLoad(load, before, after);
                update(scenario, result, capture, cloudReview, lane, requestedAt);
                runtimeTelemetry.endToEnd.add(SystemClock.elapsedRealtime() - requestedAt);
                message = switch (decoded.outcome()) {
                    case ZIPFORMER -> "Проба завершена · Zipformer.";
                    case VOSK_FALLBACK -> "Проба завершена · Vosk после технического сбоя Zipformer.";
                    case RESOURCE_LIMIT -> "Лимит ресурсов. Zipformer освобождён.";
                    default -> "Ошибка локальной обработки.";
                };
            });
        }
    }

    boolean lowMemory(Context context) {
        try {
            var manager = context.getSystemService(ActivityManager.class);
            if (manager != null) {
                var info = new ActivityManager.MemoryInfo();
                manager.getMemoryInfo(info);
                return info.lowMemory;
            }
        } catch (RuntimeException unavailable) { /* The pressure callbacks remain active. */ }
        return false;
    }

    private void renderRuntime() {
        if (!visible || runtimeStatus == null) return;
        boolean show = zipSelected();
        var state = adaptive.snapshot().state();
        runtimeStatus.setVisibility(show ? View.VISIBLE : View.GONE);
        boolean loading = zipPreloading || state == AdaptiveAsrRuntime.State.LOADING;
        boolean decoding = active != null && active.zip;
        cancelZip.setVisibility(show && (loading || decoding) ? View.VISIBLE : View.GONE);
        cancelZip.setEnabled(!zipCancelPending && (!decoding || !active.cancelled.get()));
        retryZip.setVisibility(show && !loading && !decoding && state != AdaptiveAsrRuntime.State.RELEASING
                ? View.VISIBLE : View.GONE);
        retryZip.setEnabled(state == AdaptiveAsrRuntime.State.FAILED || state == AdaptiveAsrRuntime.State.SUSPENDED
                || state == AdaptiveAsrRuntime.State.UNLOADED);
        runtimeStatus.setText(switch (loading ? AdaptiveAsrRuntime.State.LOADING : state) {
            case UNLOADED -> "Zipformer · модель освобождена";
            case LOADING -> "Zipformer · загрузка";
            case READY, IDLE -> "Zipformer · готов, модель в памяти";
            case DECODING -> "Zipformer · декодирование";
            case RELEASING -> "Zipformer · освобождение";
            case FAILED -> "Zipformer · технический сбой, доступен Vosk";
            case SUSPENDED -> "Zipformer · остановлен из-за ресурсов";
        });
    }

    DualAsr.Session openComparisonEngine(DualAsr.Engine engine, java.util.function.BooleanSupplier stopped) throws Exception {
        var context = getApplicationContext();
        if (engine == DualAsr.Engine.ZIPFORMER) return new LocalZipformer(context.getAssets());
        var session = new LocalVosk();
        try {
            session.load(context, stopped);
        } catch (Exception | LinkageError failure) {
            session.close();
            throw failure;
        }
        return new DualAsr.Session() {
            @Override public String decode(PcmClip pcm, java.util.function.BooleanSupplier cancelled) throws Exception {
                return session.recognize(context, pcm, cancelled);
            }
            @Override public void close() { session.close(); }
        };
    }

    private void compareEngines(Run job, PcmClip sample, boolean alternateOrder, LabScore.Scenario scenario,
                                IntentEngine intent, int threshold) {
        try {
            // The normal-route cache must be empty before either comparison session opens.
            vosk.close();
            var comparison = DualAsr.run(sample, alternateOrder, scenario, intent, threshold,
                    this::openComparisonEngine, new VoiceLoadMonitor(getApplicationContext(), timer),
                    SystemClock::elapsedRealtime, job.cancelled::get, progress -> job.deliver(ui, () -> {
                        if (!visible || active != job || job.cancelled.get()) return;
                        dualProgress = progress;
                        renderDual();
                    }));
            job.deliver(ui, () -> {
                if (!visible || active != job || job.cancelled.get()) return;
                updateDual(scenario, comparison);
            });
        } catch (RuntimeException | LinkageError unavailable) {
            sample.close();
            job.deliver(ui, () -> {
                if (visible && active == job && !job.cancelled.get()) {
                    updateDual(scenario, new DualAsr.Comparison(DualAsr.End.FAILED, java.util.List.of()));
                }
            });
        }
    }

    private void updateDual(LabScore.Scenario scenario, DualAsr.Comparison comparison) {
        dualEndings.merge(comparison.end(), 1L, Long::sum);
        VoiceExperiment.Observation raw = null, zipformer = null;
        for (var output : comparison.results()) {
            var row = output.row();
            int lane = row.lane().ordinal();
            var scores = statsRow(scenario, lane);
            scores.add(row);
            scores.dual.add(scenario, output);
            lastResults[lane] = row.result();
            lastExperiments[lane] = row;
            if (row.lane() == VoiceExperiment.Lane.DUAL_VOSK) raw = row;
            else zipformer = row;
        }
        if (raw != null && zipformer != null) statsRow(scenario, zipformer.lane().ordinal()).pair.add(raw, zipformer);
        message = switch (comparison.end()) {
            case COMPLETE -> "Парное сравнение завершено.";
            case CANCELLED -> "Сравнение остановлено.";
            case THERMAL_LIMIT -> "Сравнение остановлено из-за теплового состояния устройства.";
            case TIME_LIMIT -> "Достигнут лимит времени сравнения.";
            case FAILED -> "Ошибка при запуске или декодировании Dual ASR.";
        };
    }

    private void renderDual() {
        boolean comparing = active != null && active.dual;
        dualBar.setVisibility(comparing ? View.VISIBLE : View.GONE);
        dualStatus.setVisibility(comparing ? View.VISIBLE : View.GONE);
        cancelDual.setVisibility(comparing ? View.VISIBLE : View.GONE);
        cancelDual.setEnabled(comparing && !active.cancelled.get());
        if (comparing) {
            dualBar.setProgress(dualProgress);
            dualStatus.setText(getString(R.string.dual_asr_progress, dualProgress));
        }
    }

    String recognizeLocal(PcmClip clip, java.util.function.BooleanSupplier cancelled) throws Exception {
        return vosk.recognize(getApplicationContext(), clip, cancelled);
    }

    private void update(LabScore.Scenario scenario, TrialRunner.Result result, DialogueCapture captured,
                        boolean cloudReview, VoiceExperiment.Lane lane, long requestedAt) {
        int index = lane.ordinal();
        var statsRow = statsRow(scenario, index);
        statsRow.add(result);
        if (result.variant() == null && audioDiagnostics != null) statsRow.signal.add(audioDiagnostics);
        if (captured != null && contextEnabled() && result.variant() == null) {
            long now = SystemClock.elapsedRealtime();
            if (result.error() == null) {
                lastContextual = dialogue.turn(captured.ticket(), result.recognition().raw(),
                        result.intents()[IntentEngine.Profile.SEMANTIC.ordinal()].decision(), now);
                statsRow.add(lastContextual);
                lastHybrid = HybridIntelligenceRouter.route(result.intents(), lastContextual, cloudReview);
            } else {
                dialogue.abandon(captured.ticket(), now, ContextualDialogue.Phase.ASR_FAILED);
                lastHybrid = HybridIntelligenceRouter.asrError();
            }
            statsRow.hybrid.local(scenario, result, lastHybrid);
            lastHybridLane = lane;
            if (cloudReview && (lastHybrid.disposition() == HybridIntelligenceRouter.Disposition.NEEDS_CLOUD
                    || lastHybrid.disposition() == HybridIntelligenceRouter.Disposition.REJECT)) {
                var mode = selectedMode();
                long deadline = requestedAt + ContextualDialogue.TTL_MS;
                boolean blocked = captured.ticket() != null || !screenAvailable()
                        || (mode == CloudVerification.Mode.CLOUD_VERIFICATION && reviewAudio == null);
                verification.propose(mode, deadline, lastHybrid, blocked, now);
                if (verification.offer() != null) ui.postDelayed(expireReview, deadline - now);
            }
            if (verification.offer() == null) dropReviewAudio();
        }
        lastResults[index] = result;
        var cloud = result.cloud();
        if (cloud != null && !cloud.mock()) reservedMicros = Math.max(reservedMicros, cloud.reservedMicros());
    }

    private boolean reviewGatewayConfigured() {
        if (gatewayToken.isEmpty()) return false;
        try {
            CloudClient.endpoint(origin.getText().toString().strip());
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    boolean screenAvailable() {
        var keyguard = getSystemService(KeyguardManager.class);
        var power = getSystemService(PowerManager.class);
        return keyguard != null && !keyguard.isKeyguardLocked() && power != null && power.isInteractive();
    }

    private boolean canReviewCloud(CloudVerification.Offer offer) {
        return verification.available(offer, selectedMode(), offer != null && visible && active == null && contextEnabled()
                        && offer.candidate() == lastHybrid && screenAvailable()
                        && (selectedMode() == CloudVerification.Mode.CLOUD_MOCK
                            || (reviewAudio != null && reviewGatewayConfigured())),
                SystemClock.elapsedRealtime());
    }

    private void dropReviewAudio() {
        if (reviewAudio != null) {
            reviewAudio.close();
            reviewAudio = null;
        }
        if (reviewDialog != null) reviewDialog.dismiss();
    }

    private void endVerification(CloudVerification.Cause cause) {
        ui.removeCallbacks(expireReview);
        var request = verification.active();
        verification.end(cause, SystemClock.elapsedRealtime());
        if (request != null && active != null && active.cloud != null) active.cancel(ui);
        dropReviewAudio();
    }

    private void expireVerification() {
        endVerification(CloudVerification.Cause.EXPIRED);
        if (visible) message = "Время облачной сверки истекло.";
        render();
    }

    private void askCloudReview() {
        var offer = verification.offer();
        if (!canReviewCloud(offer) || reviewDialog != null) return;
        boolean mock = offer.mode() == CloudVerification.Mode.CLOUD_MOCK;
        String gateway = origin.getText().toString().strip();
        var dialog = new AlertDialog.Builder(this).setTitle(mock ? "Запустить имитацию сверки?" : "Отправить тестовую запись?")
                .setMessage(mock ? "Имитация выполняется на устройстве. Данные не передаются."
                        : "В " + gateway + " уйдёт только эта запись (" + reviewAudio.length
                        + " байт, PCM16, 16 кГц, моно). Для входа в шлюз используется сохранённый или введённый токен. "
                        + "Шлюз передаст аудио OpenAI, без текста локального ASR, истории и подсказок. "
                        + "Один запрос может расходовать бюджет шлюза.")
                .setNegativeButton("Не отправлять", (ignored, which) -> declineReview(offer))
                .setPositiveButton(mock ? "Запустить имитацию" : "Отправить один запрос",
                        (ignored, which) -> startCloudReview(offer, gateway))
                .create();
        dialog.setOnCancelListener(ignored -> declineReview(offer));
        dialog.setOnDismissListener(ignored -> {
            if (reviewDialog == dialog) reviewDialog = null;
        });
        reviewDialog = dialog;
        dialog.show();
    }

    private void declineReview(CloudVerification.Offer offer) {
        if (verification.offer() != offer) return;
        endVerification(CloudVerification.Cause.USER);
        render();
    }

    CloudVerification.Transport reviewTransport(CloudClient client) { return client; }

    private void startCloudReview(CloudVerification.Offer offer, String gateway) {
        if (!gateway.equals(origin.getText().toString().strip())) return;
        var session = verification;
        var request = session.confirm(offer, selectedMode(), canReviewCloud(offer), SystemClock.elapsedRealtime());
        if (request == null) return;
        var localLane = lastHybridLane;
        var scenario = lastScenario;
        var engine = intentEngine;
        var threshold = INTENT_THRESHOLDS[intentThreshold.getSelectedItemPosition()];
        var audio = reviewAudio;
        reviewAudio = null;
        dropReviewAudio();
        // The mock also owns a Run so that it has the same cancellation and single-flight rules.
        var job = new Run(new CloudClient(gateway, gatewayToken, timer), false, false);
        active = job;
        message = "Облачная сверка…";
        worker.execute(() -> {
            var receipt = requestVerification(session, job, request, audio);
            ui.post(() -> {
                if (active != job) return;
                active = null;
                finishVerification(session, request, receipt, localLane, scenario, engine, threshold);
                render();
            });
        });
        render();
    }

    private CloudVerification.Receipt requestVerification(CloudVerification session, Run job,
                                                         CloudVerification.Request request, PcmClip audio) {
        long start = SystemClock.elapsedRealtime();
        var offer = request.offer();
        BooleanSupplier stopped = () -> job.cancelled.get() || destroyed.get() || !screenAvailable()
                || SystemClock.elapsedRealtime() >= offer.deadline();
        boolean sent = false;
        try (audio) {
            if (stopped.getAsBoolean()) return new CloudVerification.Receipt(null, TrialRunner.Error.OFFLINE, false, 0);
            sent = true;
            ui.post(() -> session.started(request, SystemClock.elapsedRealtime()));
            var reply = offer.mode() == CloudVerification.Mode.CLOUD_MOCK ? CloudVerification.mock(request)
                    : reviewTransport(job.cloud).verify(audio, request, offer.deadline() - start, stopped);
            return new CloudVerification.Receipt(reply, null, true, SystemClock.elapsedRealtime() - start);
        } catch (TrialRunner.CloudFailure failure) {
            return new CloudVerification.Receipt(null, failure.error, sent, SystemClock.elapsedRealtime() - start);
        } catch (RuntimeException failure) {
            return new CloudVerification.Receipt(null, TrialRunner.Error.API, sent, SystemClock.elapsedRealtime() - start);
        }
    }

    private void finishVerification(CloudVerification session, CloudVerification.Request request,
                                    CloudVerification.Receipt receipt, VoiceExperiment.Lane lane, LabScore.Scenario scenario,
                                    IntentEngine engine, int threshold) {
        long now = SystemClock.elapsedRealtime();
        boolean safe = visible && screenAvailable() && contextEnabled() && session == verification
                && request.offer().mode() == selectedMode() && lastHybrid == request.offer().candidate()
                && intentEngine == engine && dialogue.status(now).remainingMs() == 0;
        HybridIntelligenceRouter.Decision recheck = null;
        TrialRunner.Result evidence = null;
        if (safe && session.active() == request && now < request.offer().deadline()
                && receipt.error() == null && CloudVerification.validReply(request, receipt.reply())) {
            var local = lastResults[lane.ordinal()];
            if (local != null && local.error() == null) {
                var outcomes = engine.evaluate(local.recognition().raw(), threshold);
                var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
                var single = new ContextualDialogue.Result(semantic, ContextualDialogue.Event.SINGLE_TURN, null);
                recheck = HybridIntelligenceRouter.route(outcomes, single, true);
                var evidenceReply = receipt.reply().evidence();
                evidence = TrialRunner.Result.recognized(TrialRunner.Variant.NONE, evidenceReply.text(),
                        receipt.elapsedMs(), new TrialRunner.CloudReplyTimes(evidenceReply), engine, threshold, scenario);
            }
        }
        var decision = session.finish(request, receipt, recheck, evidence, safe, now);
        if (decision == null) return;
        ui.removeCallbacks(expireReview);
        lastHybrid = decision;
        var error = receipt.error();
        if (error == null && !CloudVerification.validReply(request, receipt.reply())) error = TrialRunner.Error.RESPONSE;
        if (evidence != null) {
            statsRow(scenario, lane.ordinal()).hybrid.cloud(evidence, decision);
            var cloud = evidence.cloud();
            if (!cloud.mock()) reservedMicros = Math.max(reservedMicros, cloud.reservedMicros());
        } else if (error != null) {
            statsRow(scenario, lane.ordinal()).hybrid.cloud(
                    TrialRunner.Result.failed(TrialRunner.Variant.NONE, error, receipt.elapsedMs()), decision);
        }
        message = error == null ? "Сверка завершена." : errorText(error);
    }

    private static String hybridText(HybridIntelligenceRouter.Decision decision) {
        return "Hybrid · " + decision.disposition() + " · " + decision.reason()
                + (decision.detail() == null ? "" : " · " + decision.detail())
                + (decision.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT
                    ? " · " + intentTitle(decision.intent()) : "");
    }

    private TrialStats statsRow(LabScore.Scenario scenario, int index) {
        var rows = stats.computeIfAbsent(scenario, unused -> new TrialStats[LANES.length]);
        if (rows[index] == null) rows[index] = new TrialStats(scenario);
        return rows[index];
    }

    private interface LibraryAction {
        LanguageLibraryStore.Selection run() throws IOException, java.security.GeneralSecurityException, org.json.JSONException;
    }

    private boolean canChangeLibrary() {
        return !libraryBusy && !choosingLibrary && capture == null && clip == null && active == null
                && !playback.isPlaying() && testSeries == null && !librarySelection.damaged();
    }

    private LanguageLibraryStore.Selection downloadUpdate()
            throws IOException, java.security.GeneralSecurityException, org.json.JSONException {
        return libraryStore.update(() -> {
            byte[] bundle = LibraryDownload.fetch();
            if (destroyed.get()) throw new IOException("Cancelled library download");
            return bundle;
        });
    }

    private void chooseLibrary() {
        if (!visible || !canChangeLibrary()) return;
        try {
            choosingLibrary = true;
            var picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*");
            startActivityForResult(picker, IMPORT_LIBRARY);
        } catch (android.content.ActivityNotFoundException failure) {
            choosingLibrary = false;
            message = "Диалог выбора файла недоступен.";
        }
        render();
    }

    private void updateLibrary(LibraryAction action) {
        if (!canChangeLibrary()) return;
        libraryBusy = true;
        message = "Проверка пакета языка…";
        worker.execute(() -> {
            LanguageLibraryStore.Selection updated;
            String status;
            try {
                if (destroyed.get()) return;
                updated = action.run();
                status = "Активна библиотека " + updated.engine().libraryVersion + ".";
            } catch (java.security.GeneralSecurityException | org.json.JSONException rejected) {
                updated = libraryStore.current();
                status = "Пакет отклонён. Проверьте подпись, совместимость и номер версии.";
            } catch (IOException | SecurityException failure) {
                updated = libraryStore.current();
                status = "Не удалось получить или сохранить пакет. Доступно локальное распознавание.";
            }
            var selection = updated;
            String finalStatus = status;
            ui.post(() -> {
                if (destroyed.get()) return;
                libraryBusy = false;
                librarySelection = selection;
                intentEngine = selection.engine();
                endDialogue(ContextualDialogue.End.MODE_CHANGED);
                testSeries = null;
                message = finalStatus;
                render();
            });
        });
        render();
    }

    private void exportReport() {
        if (!visible || active != null || capture != null || playback.isPlaying() || (stats.isEmpty() && micStats.recordings == 0)
                || clip != null || pendingReport != null) return;
        try {
            startTestSeriesIfNeeded();
            endDialogue(ContextualDialogue.End.BACKGROUND);
            pendingReport = DiagnosticReport.create(stats, testSeries,
                    INTENT_THRESHOLDS[intentThreshold.getSelectedItemPosition()], dialogue.trace(), micStats, dualEndings,
                    new RuntimeTelemetry.Report(adaptive.snapshot(), runtimeTelemetry, preloadTelemetry), verification.trace());
            var file = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "jarvis-voice-diagnostics.json");
            startActivityForResult(file, EXPORT_REPORT);
        } catch (org.json.JSONException | android.content.ActivityNotFoundException failure) {
            pendingReport = null;
            message = "Не удалось открыть сохранение отчёта.";
            render();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == IMPORT_LIBRARY) {
            choosingLibrary = false;
            if (result == RESULT_OK && data != null && data.getData() != null) {
                var selected = data.getData();
                updateLibrary(() -> {
                    byte[] packageBytes;
                    try (var input = getContentResolver().openInputStream(selected)) {
                        if (input == null) throw new IOException("Library document unavailable");
                        packageBytes = LanguageLibraryStore.readLimited(input, SignedLibraryUpdate.MAX_BUNDLE_BYTES);
                    }
                    if (destroyed.get()) throw new IOException("Cancelled library import");
                    return libraryStore.install(packageBytes);
                });
            }
            render();
            return;
        }
        if (request != EXPORT_REPORT) return;
        String report = pendingReport;
        pendingReport = null;
        if (result != RESULT_OK || data == null || data.getData() == null || report == null) return;
        var target = data.getData();
        worker.execute(() -> {
            boolean saved = false;
            try (var stream = getContentResolver().openOutputStream(target, "wt")) {
                if (stream == null) throw new IOException("Document unavailable");
                stream.write(report.getBytes(StandardCharsets.UTF_8));
                stream.flush();
                saved = true;
            } catch (IOException | SecurityException failure) {
                saved = false;
            }
            boolean success = saved;
            ui.post(() -> {
                if (!visible) return;
                message = success ? "Обезличенный отчёт сохранён." : "Не удалось сохранить отчёт.";
                render();
            });
        });
    }

    private LabScore.Scenario scenario() {
        return LabScore.Scenario.values()[condition.getSelectedItemPosition()];
    }

    private CloudVerification.Mode selectedMode() {
        return CloudVerification.Mode.values()[mode.getSelectedItemPosition()];
    }

    private VoiceExperiment.Selection selectedExperiment() {
        return VoiceExperiment.Selection.values()[voiceExperiment.getSelectedItemPosition()];
    }

    private boolean zipSelected() { return selectedExperiment() == VoiceExperiment.Selection.LOCAL_ZIPFORMER; }

    private boolean contextAvailable() {
        return intentEngine.libraryVersion >= 6
                && (selectedExperiment() == VoiceExperiment.Selection.OFF || zipSelected());
    }

    private boolean contextEnabled() {
        return contextAvailable() && useContext.isChecked();
    }

    private void renderDialogue() {
        ui.removeCallbacks(dialogueTick);
        if (!visible || !contextEnabled()) {
            dialogueStatus.setVisibility(View.GONE);
            cancelDialogue.setVisibility(View.GONE);
            return;
        }
        var status = dialogue.status(SystemClock.elapsedRealtime());
        dialogueStatus.setVisibility(View.VISIBLE);
        if (status.remainingMs() > 0) {
            long seconds = (status.remainingMs() + 999) / 1000;
            int instruction = status.finishing() ? R.string.dialogue_finish_countdown : R.string.dialogue_reply_countdown;
            dialogueStatus.setText(getString(instruction, seconds, choicesText(status.offered())));
            long untilNextSecond = status.remainingMs() - (seconds - 1) * 1000;
            ui.postDelayed(dialogueTick, untilNextSecond);
        } else if (status.lastEnd() == ContextualDialogue.End.TIMEOUT) {
            dialogueStatus.setText("Время уточнения истекло.");
        } else {
            dialogueStatus.setText(lastContextual == null || lastContextual.event() == ContextualDialogue.Event.OPENED
                    ? "Контекст не активен." : "Контекст · " + decisionText(lastContextual.decision()));
        }
        cancelDialogue.setVisibility(status.remainingMs() == 0 ? View.GONE : View.VISIBLE);
    }

    private void render() {
        if (run == null || !visible) return;
        var scenario = scenario();
        boolean cloud = selectedMode() == CloudVerification.Mode.CLOUD_VERIFICATION;
        boolean playing = playback.isPlaying();
        boolean updating = libraryBusy || choosingLibrary;
        boolean busy = capture != null || active != null || playing || updating;
        prompt.setText(scenario.reference.isEmpty() ? "Сохраняйте тишину." : "Фраза: «" + scenario.reference + "»");
        mode.setEnabled(!busy);
        voiceExperiment.setEnabled(!busy && clip == null);
        useContext.setVisibility(contextAvailable() ? View.VISIBLE : View.GONE);
        useContext.setEnabled(!busy && clip == null && stats.isEmpty());
        boolean hybrid = contextEnabled();
        hybridStatus.setVisibility(hybrid && lastHybrid != null ? View.VISIBLE : View.GONE);
        hybridStatus.setText(lastHybrid == null ? "" : hybridText(lastHybrid));
        var offer = verification.offer();
        reviewCloud.setVisibility(offer != null ? View.VISIBLE : View.GONE);
        reviewCloud.setEnabled(canReviewCloud(offer));
        cancelVerification.setVisibility(verification.active() != null ? View.VISIBLE : View.GONE);
        renderDialogue();
        renderDual();
        renderRuntime();
        condition.setEnabled(!busy && clip == null);
        seriesEnvironment.setEnabled(!busy && clip == null && testSeries == null);
        seriesSpeech.setEnabled(!busy && clip == null && testSeries == null);
        intentThreshold.setEnabled(!busy && testSeries == null && intentEngine.libraryVersion != 0);
        if (librarySelection.damaged()) {
            libraryStatus.setText(getString(R.string.language_library_damaged, intentEngine.libraryVersion));
        } else {
            int status = librarySelection.usingFallback() ? R.string.language_library_fallback : R.string.language_library_status;
            libraryStatus.setText(getString(status, intentEngine.libraryVersion, librarySelection.highest()));
        }
        downloadLibrary.setEnabled(canChangeLibrary());
        importLibrary.setEnabled(canChangeLibrary());
        rollbackLibrary.setEnabled(canChangeLibrary() && librarySelection.canRollback());

        origin.setVisibility(cloud ? View.VISIBLE : View.GONE);
        tokenStatus.setVisibility(cloud ? View.VISIBLE : View.GONE);
        tokenStatus.setText(gatewayToken.isEmpty() ? "Токен шлюза не задан" : "Токен шлюза: ••••••••");
        editGatewayToken.setVisibility(cloud ? View.VISIBLE : View.GONE);
        editGatewayToken.setEnabled(!busy);
        saveGateway.setVisibility(cloud ? View.VISIBLE : View.GONE);
        loadGateway.setVisibility(cloud && credentials.hasSaved() ? View.VISIBLE : View.GONE);
        forgetGateway.setVisibility(cloud && credentials.hasSaved() ? View.VISIBLE : View.GONE);
        saveGateway.setEnabled(!busy);
        loadGateway.setEnabled(!busy);
        forgetGateway.setEnabled(!busy);
        origin.setEnabled(!busy);
        record.setEnabled(!updating && active == null && !playing && (capture == null || captureReady && !stopping));
        record.setText(capture == null ? "Записать фрагмент" : "Закончить запись");
        play.setEnabled(clip != null && capture == null && active == null);
        play.setText(playing ? "Остановить прослушивание" : "Прослушать фрагмент");
        run.setEnabled(clip != null && !busy);
        run.setText("Обработать локально");
        viewTranscript.setEnabled(!busy && Arrays.stream(lastResults).anyMatch(java.util.Objects::nonNull));
        clear.setEnabled(capture != null || active != null || micStats.recordings > 0 || !stats.isEmpty());
        export.setEnabled(!busy && clip == null && (micStats.recordings > 0 || !stats.isEmpty()) && pendingReport == null);
        state.setText(message);
        pcmStatus.setText(getString(R.string.pcm_and_mic_status, formatPcm(audioDiagnostics),
                formatCaptureTiming(lastCaptureTiming, captureReadyUiQueueMs)));
        StringBuilder summary = new StringBuilder();
        TrialStats[] rows = stats.get(scenario);
        if (rows != null) {
            for (int i = 0; i < rows.length; i++) {
                TrialStats data = rows[i];
                if (data == null) continue;
                var lane = LANES[i];
                summary.append(lane.title).append('\n');
                if (data.done > 0) {
                    summary.append(String.format(Locale.ROOT,
                            "ASR точно %d/%d · пусто %d · имя %d · вставка имени %d · ложная фраза ASR %d\n",
                            data.exact, data.done, data.empty, data.names, data.inserted, data.falseCommands));
                    if (data.words > 0) summary.append(String.format(Locale.ROOT,
                            "WER %.1f%% (%d ошибок / %d слов) · ", data.werPercent(), data.errors, data.words));
                    else summary.append("WER — нет слов в эталоне · вставлено слов: ").append(data.errors).append('\n');
                    summary.append("Среднее ").append(data.elapsed / data.done).append(" мс\n");
                    if (!lane.cloud()) summary.append("Точное имя в начале ").append(data.namesFirst)
                            .append('/').append(data.done).append('\n');
                    summary.append(String.format(Locale.ROOT,
                            "Замены %d · пропуски %d · вставки %d · близкие окончания %d\n",
                            data.substitutions, data.deletions, data.insertions, data.nearEndingSubstitutions));
                    if (lane == VoiceExperiment.Lane.NBEST) summary.append(String.format(Locale.ROOT,
                            "Нижние гипотезы %d · имя %d · имя только ниже первого %d · полная фраза %d\n",
                            data.lowerAlternatives, data.lowerNames, data.lowerNameOnly, data.lowerCommands));
                    if (data.preparationNs > 0) summary.append(String.format(Locale.ROOT,
                            "Подготовка PCM %.3f мс\n", (double) data.preparationNs / data.done / 1e6));
                    appendIntentSummary(summary, data.intents);
                    if (!data.contextEvents.isEmpty()) appendDecisionSummary(summary, "Контекст", data.contextual);
                    if (lane.cloud()) summary.append(String.format(Locale.ROOT,
                            "Провайдер %d мс · шлюз %d мс · сеть и клиент ≈ %d мс\n"
                                    + "Оценка $%.6f · по длительности API %d/%d\n",
                            data.provider / data.done, data.gateway / data.done, data.transport / data.done,
                            data.estimates / 1e6, data.providerEstimates, data.done));
                }
                if (data.pair.completed + data.pair.failed > 0) summary.append(String.format(Locale.ROOT,
                        "Парно · меньше ошибок %d · столько же %d · больше %d · сбой %d\n",
                        data.pair.wordErrorsImproved, data.pair.wordErrorsTied, data.pair.wordErrorsWorse, data.pair.failed));
                if (data.dual.evaluated > 0) summary.append(String.format(Locale.ROOT,
                        "Dual ASR · верные решения %d/%d · защитные отказы %d/%d\n",
                        data.dual.correct, data.dual.evaluated, data.dual.guardRejected, data.dual.guardTrials));
                if (data.mocked > 0) summary.append("Имитация API, без оценки точности: ").append(data.mocked).append('\n');
                if (data.failures > 0) summary.append("Ошибки: ").append(data.failures).append(' ')
                        .append(errorText(data.recentFailure)).append('\n');
                summary.append('\n');
            }
        }
        if (reservedMicros > 0) summary.append(String.format(Locale.ROOT, "Резерв шлюза $%.3f", reservedMicros / 1e6));
        counters.setText(summary);
    }

    private static void appendIntentSummary(StringBuilder summary, TrialStats.IntentStats[] intents) {
        for (int profile = 0; profile < intents.length; profile++) {
            var data = intents[profile];
            if (data.total() == 0) continue;
            summary.append(String.format(Locale.ROOT,
                    "%s · Intent Accuracy %s · %.3f мс\nFAR %s · FRR %s\n",
                    INTENT_PROFILES[profile], rate(data.accuracy(), data.correct, data.total()),
                    (double) data.elapsedNs / data.total() / 1_000_000,
                    rate(data.far(), data.falseAccepts, data.negatives),
                    rate(data.frr(), data.falseRejects, data.positives)));
            if (data.decisions.clarificationTrials > 0) {
                appendDecisionSummary(summary, "Решения", data.decisions);
            }
            if (data.candidates > 0) summary.append(String.format(Locale.ROOT,
                    "Гипотез верно %d/%d · ошибочных %d\n", data.correctCandidates,
                    data.candidates, data.candidates - data.correctCandidates));
        }
    }

    private static void appendDecisionSummary(StringBuilder summary, String title, TrialStats.DecisionStats data) {
        summary.append(String.format(Locale.ROOT,
                "%s · намерение %d/%d · уточнение %d/%d · безопасный отказ %d/%d · грамматика: отказ %d/%d\n",
                title, data.intentCorrect, data.intentTrials, data.clarificationCorrect, data.clarificationTrials,
                data.safeRejectCorrect, data.safeRejectTrials, data.grammarRejected, data.grammarTrials));
        if (data.cancelTrials + data.timeoutTrials + data.afterResetTrials > 0) {
            summary.append(String.format(Locale.ROOT, "Отмена %d/%d · тайм-аут %d/%d · отказ после сброса %d/%d\n",
                    data.cancelCorrect, data.cancelTrials, data.timeoutCorrect, data.timeoutTrials,
                    data.afterResetCorrect, data.afterResetTrials));
        }
    }

    private static String rate(double percent, long numerator, long denominator) {
        return denominator == 0 ? "—" : String.format(Locale.ROOT, "%.1f%% (%d/%d)", percent, numerator, denominator);
    }

    private static String formatPcm(PcmDiagnostics audio) {
        if (audio == null) return "";
        String rms = Double.isFinite(audio.rmsDbfs()) ? String.format(Locale.ROOT, "%.1f", audio.rmsDbfs()) : "−∞";
        var details = new StringBuilder(String.format(Locale.ROOT,
                "PCM16 моно · %d Гц · %d мс · %d отсчётов\nRMS %s dBFS · пик %d/32768 · клиппинг %d (%.2f%%)\n",
                audio.sampleRateHz(), audio.durationMs(), audio.samples(), rms, audio.peak(), audio.clippedSamples(),
                100.0 * audio.clippedSamples() / audio.samples()));
        details.append(String.format(Locale.ROOT, "Активные окна %d/%d · нулевые отсчёты %d\n",
                audio.activeWindows(), audio.totalWindows(), audio.zeroSamples()));
        if (audio.hasSignal()) {
            int leading = audio.signalStartMs();
            int trailing = audio.durationMs() - audio.signalEndMs();
            details.append(String.format(Locale.ROOT,
                    "Активность по уровню ≈ %d–%d мс · запас у начала %d мс, у конца %d мс",
                    audio.signalStartMs(), audio.signalEndMs(), leading, trailing));
            if (leading < PcmDiagnostics.EDGE_MARGIN_MS || trailing < PcmDiagnostics.EDGE_MARGIN_MS) {
                details.append("\nСигнал близок к краю записи. Проверьте фразу на слух.");
            }
        } else {
            details.append("Активность выше −42 dBFS не обнаружена.");
        }
        if (audio.reachedLimit()) details.append("\nPCM достиг предела 10 с.");
        return details.toString();
    }

    private static String formatCaptureTiming(ManualCapture.Timing timing, long uiQueueMs) {
        if (timing == null) return "";
        return "\nМикрофон · " + timing.end() + " · открытие " + milliseconds(timing.openMs())
                + " · первые данные " + milliseconds(timing.firstReadMs()) + " · готовность "
                + milliseconds(timing.readyMs()) + " · очередь интерфейса " + milliseconds(uiQueueMs)
                + " · после остановки " + milliseconds(timing.stopToEndMs());
    }

    private static String milliseconds(long value) { return value < 0 ? "—" : value + " мс"; }

    private static String errorText(TrialRunner.Error error) {
        if (error == null) return "";
        return switch (error) {
            case CONFIG -> "Проверьте HTTPS, сертификат и токен.";
            case OFFLINE -> "Шлюз недоступен. Проверьте подключение.";
            case TIMEOUT -> "Время ожидания истекло.";
            case AUTH -> "Шлюз отклонил токен.";
            case BUDGET -> "Лимит расходов исчерпан.";
            case RATE -> "Слишком много запросов в минуту.";
            case API -> "Ошибка шлюза или провайдера.";
            case RESPONSE -> "Некорректный ответ шлюза.";
            case PROTOCOL_UNAVAILABLE -> "Шлюз не поддерживает текущий протокол сверки.";
            case DUPLICATE -> "Повторный запрос отклонён шлюзом.";
            case LOCAL -> "Ошибка локального распознавания.";
            case ASR_RESOURCE -> "Ограничение памяти, нагрева или времени локального ASR.";
        };
    }
}
