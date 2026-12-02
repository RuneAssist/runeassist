package com.runeassist.flip;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HeldCostTrackerBankTest {

    @Test
    public void keepsOnlyHeldItemsAndReadsThemBack() {
        Map<Integer, Long> bank = new HashMap<>();
        bank.put(12625, 2000L);
        bank.put(4151, 1L);
        bank.put(995, 5_000_000L);
        String saved = HeldCostTracker.encodeBank(Arrays.asList(12625, 4151, 561), bank);
        Map<Integer, Long> back = HeldCostTracker.decodeBank(saved);
        assertEquals(2, back.size());
        assertEquals(2000L, back.get(12625));
        assertEquals(1L, back.get(4151));
    }

    @Test
    public void anEmptyBankLookIsKnownButNothingSavedIsNot() {
        assertTrue(HeldCostTracker.decodeBank(HeldCostTracker.encodeBank(Collections.singletonList(4151), new HashMap<>())).isEmpty());
        assertNull(HeldCostTracker.decodeBank(null));
        assertNull(HeldCostTracker.decodeBank("garbage"));
    }
}
