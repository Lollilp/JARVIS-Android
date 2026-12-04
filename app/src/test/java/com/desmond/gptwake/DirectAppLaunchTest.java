package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
public class DirectAppLaunchTest {
    @Test public void requiresAllConditions(){
        assertTrue(DirectAppLaunch.allowed(true,true,true,true,true,false));
        assertFalse(DirectAppLaunch.allowed(false,true,true,true,true,false));
        assertFalse(DirectAppLaunch.allowed(true,false,true,true,true,false));
        assertFalse(DirectAppLaunch.allowed(true,true,false,true,true,false));
        assertFalse(DirectAppLaunch.allowed(true,true,true,false,true,false));
        assertFalse(DirectAppLaunch.allowed(true,true,true,true,false,false));
        assertFalse(DirectAppLaunch.allowed(true,true,true,true,true,true));
    }
}
