package com.desmond.gptwake;

import android.content.Context;
import com.desmond.hybridcore.HybridCore;
import com.k2fsa.sherpa.onnx.Vad;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.vosk.Model;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RussianGateOracleParityTest {
    private static final String WAKE = "привет джарвис", INBOX = "джарвис сообщения";
    private static final String NEAR_INBOX = "джарвис сообщени";
    private static final Set<String> SUPPORTED = Set.of(INBOX, TdHandsFree.CHECK, TdHandsFree.REPLY);
    private static final List<String> TEXTS = List.of("", "[unk]", "джарвис", WAKE,
            "привет джар вис", "привет тебя весь", "Привет, Джарвис", "джарвис время",
            INBOX, TdHandsFree.CHECK, NEAR_INBOX, RussianWakeGate.DATE, "джарвис почта", "джарвис не проверяй сообщения",
            "джарвис без сообщений", "джарвис ответ", TdHandsFree.REPLY);

    @Test public void oracleMatchesProductionRouteAndGrammarForStableTestStates() throws Exception {
        for (Set<String> vocabulary : List.of(SUPPORTED, Set.of(TdHandsFree.CHECK), Set.<String>of())) {
            String builtIn = RussianGateOracle.grammar(), telegram = RussianWakeEngine.tdGrammar(vocabulary);
            for (boolean armed : new boolean[]{false, true}) {
                for (boolean allowed : new boolean[]{false, true}) {
                    boolean inbox = armed && allowed;
                    try (var handsFree = mockStatic(TdHandsFree.class, CALLS_REAL_METHODS)) {
                        handsFree.when(TdHandsFree::armed).thenReturn(armed);
                        handsFree.when(TdHandsFree::inboxMode).thenReturn(armed);
                        handsFree.when(() -> TdHandsFree.allowed(null)).thenReturn(allowed);
                        for (String free : TEXTS) {
                            for (String restricted : TEXTS) {
                                String route = RussianGateOracle.candidate(free, vocabulary, armed, inbox);
                                String expected = RussianGateOracle.match(route, free, restricted, vocabulary, inbox);
                                List<String> grammars = new ArrayList<>();
                                String actual = decode(vocabulary, (pcm, grammar) -> {
                                    grammars.add(grammar);
                                    return grammar == null ? free : restricted;
                                });
                                assertEquals(switch (route) {
                                    case "built-in" -> Arrays.asList(null, builtIn);
                                    case "telegram", "fallback" -> Arrays.asList(null, telegram);
                                    default -> Arrays.asList((String) null);
                                }, grammars);
                                assertEquals(expected, classify(actual));
                            }
                        }
                    }
                }
            }
        }
    }

    @Test public void nearInboxRejectsRevokedAccessBetweenFreeDecodeAndDispatchCandidate() throws Exception {
        try (var handsFree = mockStatic(TdHandsFree.class, CALLS_REAL_METHODS)) {
            handsFree.when(TdHandsFree::armed).thenReturn(true);
            handsFree.when(TdHandsFree::inboxMode).thenReturn(true);
            handsFree.when(() -> TdHandsFree.allowed(null)).thenReturn(true, false);
            String actual = decode(SUPPORTED, (pcm, grammar) -> grammar == null ? NEAR_INBOX : INBOX);
            assertNull(actual);
        }
    }

    @Test public void shadowSeesOneFreeDecodeAndCannotTurnARejectedRouteIntoAnAction() throws Exception {
        var assets = org.robolectric.RuntimeEnvironment.getApplication().getAssets();
        try (var contract = assets.open(HybridCore.CONTRACT_ASSET); var v7 = assets.open(HybridCore.LIBRARY_ASSET);
             var handsFree = mockStatic(TdHandsFree.class, CALLS_REAL_METHODS)) {
            handsFree.when(TdHandsFree::armed).thenReturn(false);
            var shadow = new HybridShadow(HybridCore.open(contract, v7));
            var grammars = new ArrayList<String>();
            var result = decode(SUPPORTED, (pcm, grammar) -> {
                grammars.add(grammar);
                return "джарвис открой список сообщений";
            }, shadow.begin(android.os.SystemClock.elapsedRealtime()));
            assertNull(result);
            assertEquals(Arrays.asList((String) null), grammars);
            assertEquals(1, shadow.snapshot().matches().get(HybridShadow.Match.SHADOW_ONLY).longValue());
            assertEquals(0, shadow.snapshot().legacyDispatches());
        }
    }

    @Test public void dateRequiresBothWholePhraseDecodersAndNeverBorrowsInboxPermission() throws Exception {
        try (var handsFree = mockStatic(TdHandsFree.class, CALLS_REAL_METHODS)) {
            handsFree.when(TdHandsFree::armed).thenReturn(false);
            String date = RussianWakeGate.DATE;
            assertEquals(date, decode(SUPPORTED, (pcm, grammar) -> date));
            assertNull(decode(SUPPORTED, (pcm, grammar) -> grammar == null ? date : ""));
            for (String bad : List.of("дарвис какая сегодня дата", "джарвис не говори какая сегодня дата",
                    "джарвис какая сегодня дата и сообщения", "джарвис")) {
                assertNull(decode(SUPPORTED, (pcm, grammar) -> grammar == null ? bad : date));
            }
        }
    }

    @Test public void dateKeepsAnExistingCustomBindingWithoutDispatchingTwoCommands() throws Exception {
        String date = RussianWakeGate.DATE;
        var rule = CommandRegistry.make("saved-date-phrase", date, CommandRegistry.Action.TIME, true, "");
        var commands = new CommandSnapshot(List.of(rule), word -> true);
        var grammars = new ArrayList<String>();
        String hit = decode(SUPPORTED, (pcm, grammar) -> {
            grammars.add(grammar);
            return date;
        }, null, commands);
        assertEquals(Arrays.asList(null, "custom"), grammars);
        assertEquals(CommandRegistry.Action.TIME, commands.rule(hit).action);
    }

    private static String decode(Set<String> vocabulary, RussianWakeEngine.Decoder decoder) throws Exception {
        return decode(vocabulary, decoder, null);
    }

    private static String decode(Set<String> vocabulary, RussianWakeEngine.Decoder decoder,
                                 HybridShadow.Attempt shadow) throws Exception {
        return decode(vocabulary, decoder, shadow, CommandSnapshot.empty());
    }

    private static String decode(Set<String> vocabulary, RussianWakeEngine.Decoder decoder,
                                 HybridShadow.Attempt shadow, CommandSnapshot commands) throws Exception {
        var constructor = RussianWakeEngine.class.getDeclaredConstructor(Context.class, Model.class, Vad.class,
                CommandSnapshot.class, String.class, TimerCatalog.class, String.class, AlarmCatalog.class,
                String.class, Set.class, String.class, VoiceDiagnostics.class, int.class);
        constructor.setAccessible(true);
        String builtIn = RussianGateOracle.grammar();
        var engine = constructor.newInstance(null, null, null, commands, "custom",
                TimerCatalog.empty(), builtIn, AlarmCatalog.empty(), builtIn, vocabulary,
                RussianWakeEngine.tdGrammar(vocabulary), null, vocabulary.size());
        var field = RussianWakeEngine.class.getDeclaredField("commandDecoder");
        field.setAccessible(true);
        field.set(engine, decoder);
        var engineType = RussianWakeEngine.class;
        var contextAttempt = Class.forName(engineType.getName() + "$ContextAttempt", false,
                engineType.getClassLoader());
        var method = engineType.getDeclaredMethod("decodeRoutedCommand", short[].class,
                VoiceDiagnostics.Operation.class, HybridShadow.Attempt.class, contextAttempt);
        method.setAccessible(true);
        // This suite compares the standalone route. Context input is covered by CoreContextHostTest.
        var recognition = method.invoke(engine, new short[0], null, shadow, null);
        if (recognition == null) return null;
        var legacy = method.getReturnType().getDeclaredMethod("legacy");
        legacy.setAccessible(true);
        return (String) legacy.invoke(recognition);
    }

    private static String classify(String hit) {
        if (hit == null) return "none";
        if (WAKE.equals(hit)) return "wake";
        return TdHandsFree.CHECK.equals(hit) ? "inbox" : "other";
    }
}
