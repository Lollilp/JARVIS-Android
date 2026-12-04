package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
public class TdAuthorizationTest {
    @Test public void credentialsValidation(){
        assertTrue(TdVault.valid(123,"0123456789abcdef0123456789abcdef"));
        assertFalse(TdVault.valid(0,"0123456789abcdef0123456789abcdef"));
        assertFalse(TdVault.valid(123,"secret"));
    }
    @Test public void explicitInputStates(){
        assertTrue(TdAuthorization.validInput(TdAuthorization.State.PHONE,"+380501234567"));
        assertFalse(TdAuthorization.validInput(TdAuthorization.State.PHONE,"123"));
        assertTrue(TdAuthorization.validInput(TdAuthorization.State.CODE,"12345"));
        assertFalse(TdAuthorization.validInput(TdAuthorization.State.READY,"12345"));
        assertTrue(TdAuthorization.validInput(TdAuthorization.State.PASSWORD," password "));
    }
}
