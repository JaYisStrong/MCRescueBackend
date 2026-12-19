package com.group3.mcrescue.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FareCalculatorTest {

    @Test
    void tierBoundaries() {
        assertEquals(50.0, FareCalculator.fare(1.0, 0.0, false));
        assertEquals(60.0, FareCalculator.fare(1.0, 1.0, false));
        assertEquals(75.0, FareCalculator.fare(3.0, 0.0, false));
        assertEquals(120.0, FareCalculator.fare(3.0, 3.0, false));
        assertEquals(200.0, FareCalculator.fare(5.0, 5.0, false));
        assertEquals(400.0, FareCalculator.fare(10.0, 10.0, false));
    }

    @Test
    void midTierDistanceUsesThatTiersRate() {
        // 2 km under a 3 km search: 75 + 2*15 = 105 (the TC-06 expectation).
        assertEquals(105.0, FareCalculator.fare(3.0, 2.0, false));
    }

    @Test
    void freeIsAlwaysZeroAndNegativeDistanceFallsBackToBase() {
        assertEquals(0.0, FareCalculator.fare(10.0, 9.0, true));
        assertEquals(50.0, FareCalculator.fare(1.0, -1.0, false));
        assertEquals(true, FareCalculator.isFree("FREE"));
        assertEquals(false, FareCalculator.isFree("WITH_FEE"));
        assertEquals(false, FareCalculator.isFree(null));
    }
}
