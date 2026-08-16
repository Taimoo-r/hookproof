package io.hookproof.suite;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackoffAnalysisTest {

    @Test
    @DisplayName("a clean doubling sequence is exponential with base 2")
    void detectsExponential() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(1_000L, 2_000L, 4_000L, 8_000L));

        assertEquals(BackoffAnalysis.Shape.EXPONENTIAL, analysis.shape());
        assertEquals(2.0, analysis.estimatedBase(), 0.1);
        assertEquals(1_000L, analysis.firstGapMillis());
    }

    @Test
    @DisplayName("real timings wobble, and small noise must not change the classification")
    void toleratesMeasurementNoise() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(1_040L, 1_950L, 4_120L, 7_880L));

        assertEquals(BackoffAnalysis.Shape.EXPONENTIAL, analysis.shape());
        assertEquals(2.0, analysis.estimatedBase(), 0.25);
    }

    @Test
    @DisplayName("equal gaps are constant, which usually means a polling tick")
    void detectsConstant() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(5_000L, 5_050L, 4_980L, 5_010L));

        assertEquals(BackoffAnalysis.Shape.CONSTANT, analysis.shape());
    }

    @Test
    @DisplayName("sub second constant retries are aggressive enough to be a defect")
    void flagsAggressiveConstantRetries() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(200L, 205L, 198L, 202L));

        assertEquals(BackoffAnalysis.Shape.CONSTANT, analysis.shape());
        assertTrue(analysis.isAggressive(), "a 200ms constant retry loop should be flagged");
    }

    @Test
    @DisplayName("a fixed increment is linear, not exponential")
    void detectsLinear() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(1_000L, 2_000L, 3_000L, 4_000L, 5_000L));

        assertEquals(BackoffAnalysis.Shape.LINEAR, analysis.shape());
    }

    @Test
    @DisplayName("growth that flattens is a ceiling being applied, not an irregular schedule")
    void detectsCappedExponential() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(1_000L, 2_000L, 4_000L, 5_000L, 5_000L, 5_000L));

        assertEquals(BackoffAnalysis.Shape.EXPONENTIAL_CAPPED, analysis.shape());
        assertEquals(5_000L, analysis.largestGapMillis());
    }

    @Test
    @DisplayName("a randomised schedule is growth with jitter, not an absence of pattern")
    void detectsJitteredExponential() {
        // Doubling with each delay randomised down to somewhere in the 50 to 100 percent band,
        // which is what the recommended policy actually emits.
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(700L, 1_800L, 2_200L, 6_400L));

        assertEquals(BackoffAnalysis.Shape.EXPONENTIAL_JITTERED, analysis.shape());
    }

    @Test
    @DisplayName("gaps that jump around without trending upward stay irregular")
    void doesNotMistakeNoiseForJitteredGrowth() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(5_000L, 1_000L, 4_000L, 1_200L));

        assertEquals(BackoffAnalysis.Shape.IRREGULAR, analysis.shape());
    }

    @Test
    @DisplayName("a clean linear ramp is still linear, not mistaken for jittered growth")
    void linearIsNotShadowedByTheJitterBucket() {
        BackoffAnalysis analysis = BackoffAnalysis.of(List.of(1_000L, 2_000L, 3_000L, 4_000L, 5_000L));

        assertEquals(BackoffAnalysis.Shape.LINEAR, analysis.shape());
    }

    @Test
    @DisplayName("too few attempts is reported as such rather than guessed at")
    void refusesToClassifyTooFewGaps() {
        assertEquals(BackoffAnalysis.Shape.NONE, BackoffAnalysis.of(List.of()).shape());
        assertEquals(BackoffAnalysis.Shape.INSUFFICIENT, BackoffAnalysis.of(List.of(1_000L)).shape());
    }
}
