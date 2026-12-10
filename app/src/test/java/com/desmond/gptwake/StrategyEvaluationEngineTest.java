package com.desmond.gptwake;

import com.desmond.gptwake.GoalDependencyEngine.Scenario;
import com.desmond.gptwake.GoalRiskEngine.Evidence;
import com.desmond.gptwake.GoalRiskEngine.Risk;
import com.desmond.gptwake.GoalStep.Id;
import com.desmond.gptwake.StrategyEvaluationEngine.Constraint;
import com.desmond.gptwake.StrategyEvaluationEngine.Route;
import com.desmond.gptwake.StrategyEvaluationEngine.Verdict;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import org.junit.Test;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static org.junit.Assert.*;

public class StrategyEvaluationEngineTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2030-02-09T10:00:00Z");

    @Test public void alternativesExposeManualEffortAndRisksWithoutClaimingAFasterRoute() {
        var analysis = analyze(30, OptionalInt.of(75));
        var result = StrategyEvaluationEngine.evaluate(analysis);
        var mandatory = result.option(Route.REQUIRED);
        var verified = result.option(Route.WITH_CHECK);
        assertEquals(Verdict.TRADE_OFF, result.verdict());
        assertEquals(Duration.ofMinutes(30), result.reviewWindow());
        assertNull(result.recommended());
        assertNull(result.blocker());
        assertEquals(List.of(Id.REVIEW_DEADLINE, Id.CONFIRM_MANUALLY), steps(mandatory));
        assertEquals(List.of(Id.VERIFY_INDICATOR, Id.REVIEW_DEADLINE, Id.CONFIRM_MANUALLY), steps(verified));
        assertFalse(mandatory.extraCheck());
        assertTrue(verified.extraCheck());
        assertEquals(List.of(Id.REVIEW_DEADLINE), verified.steps().get(2).prerequisites());
        assertEquals(GoalRiskEngine.Hazard.INDICATOR_DISAGREEMENT, verified.steps().get(0).risk().hazard());
        assertTrue(result.options().stream().flatMap(option -> option.steps().stream())
                .allMatch(step -> step.risk().probability().isEmpty()));
    }

    @Test public void knownConstraintsAndMissingReadingsExcludeRoutesBeforeRanking() {
        assertBlocked(Constraint.DEADLINE, 0, OptionalInt.of(75));
        assertBlocked(Constraint.DEADLINE, 4, OptionalInt.of(75));
        assertBlocked(Constraint.MEASUREMENT_REQUIRED, 5, OptionalInt.empty());
        assertBlocked(Constraint.CHARGING_REQUIRED, 60, OptionalInt.of(59));
        assertEquals(Verdict.TRADE_OFF, evaluate(5, OptionalInt.of(60)).verdict());
    }

    @Test public void invalidOrOutOfOrderPrerequisitesDoNotCompeteWithAValidRoute() {
        var analysis = analyze(30, OptionalInt.of(75));
        var scenario = analysis.scenarios().get(0);
        var wrongOrder = new Scenario(scenario.observation(), scenario.steps(),
                List.of(Id.CONFIRM_MANUALLY, Id.REVIEW_DEADLINE), scenario.withOptionalCheck(),
                scenario.criticalPath(), false);
        var result = StrategyEvaluationEngine.evaluate(new GoalPlanAnalysis(analysis.plan(), List.of(wrongOrder), analysis.risks()));
        assertEquals(Verdict.ONLY_ELIGIBLE, result.verdict());
        assertEquals(1, result.options().size());
        assertEquals(Route.WITH_CHECK, result.recommended());
        assertNull(result.option(Route.REQUIRED));
    }

    @Test public void identicalRoutesAreDeduplicatedWithoutChoosingForTheUser() {
        var analysis = analyze(30, OptionalInt.of(75));
        var scenario = analysis.scenarios().get(0);
        var same = new Scenario(scenario.observation(), scenario.steps(), scenario.recommended(),
                scenario.recommended(), scenario.criticalPath(), false);
        var result = StrategyEvaluationEngine.evaluate(new GoalPlanAnalysis(analysis.plan(), List.of(same), analysis.risks()));
        assertEquals(Verdict.EQUIVALENT, result.verdict());
        assertEquals(1, result.options().size());
        assertNull(result.recommended());
    }

    @Test public void unknownEvidenceSurvivesComparisonAndMissingRiskBlocksTheRoute() {
        var analysis = analyze(30, OptionalInt.of(75));
        var risks = new EnumMap<Id, Risk>(analysis.risks());
        var hazard = risks.get(Id.VERIFY_INDICATOR).hazard();
        risks.put(Id.VERIFY_INDICATOR, new Risk(hazard, Evidence.UNKNOWN, OptionalDouble.empty()));
        var result = StrategyEvaluationEngine.evaluate(new GoalPlanAnalysis(analysis.plan(), analysis.scenarios(), risks));
        assertEquals(Evidence.UNKNOWN, result.option(Route.WITH_CHECK).steps().get(0).risk().evidence());
        assertNull(result.recommended());
        var missing = StrategyEvaluationEngine.evaluate(new GoalPlanAnalysis(analysis.plan(), analysis.scenarios(), Map.of()));
        assertEquals(Constraint.DEPENDENCIES, missing.blocker());
        assertTrue(missing.options().isEmpty());
    }

    private static void assertBlocked(Constraint cause, int minutes, OptionalInt charge) {
        var result = evaluate(minutes, charge);
        assertEquals(cause, result.blocker());
        assertEquals(Verdict.NO_ELIGIBLE, result.verdict());
        assertTrue(result.options().isEmpty());
        assertNull(result.recommended());
    }

    private static StrategyEvaluationEngine.Comparison evaluate(int minutes, OptionalInt charge) {
        return StrategyEvaluationEngine.evaluate(analyze(minutes, charge));
    }

    private static GoalPlanAnalysis analyze(int minutes, OptionalInt charge) {
        var request = new DeparturePlanner.Request(NOW.plusMinutes(minutes), 60, null);
        var snapshot = DeparturePlanner.plan(request, NOW, charge);
        return GoalPlanAnalysis.analyze(GoalDecompositionEngine.decompose(PREPARE_PHONE, snapshot, null));
    }

    private static List<Id> steps(StrategyEvaluationEngine.Option option) {
        return option.steps().stream().map(StrategyEvaluationEngine.Step::id).toList();
    }
}
