package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class BankClientEnabledTest {
    @Test
    public void disabledBankNeverQueries() {
        BankClient bank = new BankClient("token", null, false);
        assertEquals("", bank.query("任何题干", 1));
    }
}
