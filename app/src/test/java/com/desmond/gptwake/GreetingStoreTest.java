package com.desmond.gptwake;

import org.junit.Test;
import static org.junit.Assert.assertFalse;

public class GreetingStoreTest {
    @Test public void rejectsEmptyAndWrongContent() throws Exception {
        assertFalse(GreetingStore.matchesApproved(new byte[0]));
        assertFalse(GreetingStore.matchesApproved(new byte[203120]));
        assertFalse(GreetingStore.matchesApproved(new byte[203121]));
    }
}
