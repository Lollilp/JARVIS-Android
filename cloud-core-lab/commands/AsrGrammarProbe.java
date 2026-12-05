package com.desmond.cloudcore;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;

/** Aggregates the same reference and hypothesis through the actual library matcher. */
final class AsrGrammarProbe {
    private static final class Row {
        int samples, nameFirst, asrEqual, referenceRouteV5, referenceRouteV6, asrRouteV5, asrRouteV6;
        int asrGrammarMismatch, changedToAllowed, agreedTail, wordErrors, referenceWords;
    }

    public static void main(String[] args) throws Exception {
        IntentEngine v5 = load(args[0]);
        IntentEngine v6 = load(args[1]);
        var groups = new TreeMap<String, Row>();
        try (var stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = stdin.readLine()) != null;) {
                String[] row = line.split("\t", -1);
                String reference = row[1], raw = row[2];
                var count = groups.computeIfAbsent(row[0], unused -> new Row());
                var score = LabScore.compareText(reference, raw);
                var outcomesV5 = v5.evaluate(raw, 85);
                var outcomesV6 = v6.evaluate(raw, 85);
                count.samples++;
                if (score.exact()) count.asrEqual++;
                String normalized = LabScore.normalize(raw);
                if (LabScore.startsWithExactName(normalized)) count.nameFirst++;
                if (normalized.endsWith("новое сообщение") || normalized.endsWith("новые сообщения")
                        || normalized.endsWith("непрочитанные сообщения")) count.agreedTail++;
                if (IntentRouter.plan(v5.evaluate(reference, 85)).isPresent()) count.referenceRouteV5++;
                if (IntentRouter.plan(v6.evaluate(reference, 85)).isPresent()) count.referenceRouteV6++;
                if (IntentRouter.plan(outcomesV5).isPresent()) count.asrRouteV5++;
                if (IntentRouter.plan(outcomesV6).isPresent()) {
                    count.asrRouteV6++;
                    if (!score.exact()) count.changedToAllowed++;
                }
                if (GrammarEvidence.from(outcomesV6) == GrammarEvidence.AGREEMENT_MISMATCH) count.asrGrammarMismatch++;
                count.wordErrors += score.errors();
                count.referenceWords += score.referenceWords();
            }
        }
        groups.forEach((name, row) -> System.out.printf(java.util.Locale.ROOT,
                "%s trials=%d referenceRoutesV5=%d referenceRoutesV6=%d ASRequal=%d nameFirst=%d "
                        + "ASRroutesV5=%d ASRroutesV6=%d changedToAllowed=%d "
                        + "ASRgrammarMismatch=%d agreedTail=%d WER=%d/%d%n",
                name, row.samples, row.referenceRouteV5, row.referenceRouteV6, row.asrEqual, row.nameFirst,
                row.asrRouteV5, row.asrRouteV6, row.changedToAllowed, row.asrGrammarMismatch, row.agreedTail,
                row.wordErrors, row.referenceWords));
    }

    private static IntentEngine load(String name) throws Exception {
        try (var input = Files.newInputStream(Path.of(name))) {
            return CommandLibrary.load(input);
        }
    }
}
