package io.coldmew.hush;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

// adbd's rule for when adb over TCP asks for a key, from what getprop prints for
// ro.boot.verifiedbootstate, ro.debuggable and ro.adb.secure.
public class HelperControlTest {
    @Test public void lockedUserBuildAlwaysAsks() {
        assertTrue(HelperControl.asksForKey("green\n0\n\n"));
        assertTrue(HelperControl.asksForKey("green\n\n0\n"));
    }

    @Test public void unlockedOrDebuggableAsksOnlyIfSecure() {
        assertTrue(HelperControl.asksForKey("orange\n0\n1\n"));
        assertTrue(HelperControl.asksForKey("green\n1\ntrue\r\n"));
        assertFalse(HelperControl.asksForKey("orange\n0\n\n"));
        assertFalse(HelperControl.asksForKey("orange\n0\n0\n"));
        assertFalse(HelperControl.asksForKey("green\n1\n0\n"));
    }

    @Test public void unreadableCountsAsNoKey() {
        assertFalse(HelperControl.asksForKey(""));
        assertFalse(HelperControl.asksForKey("green\n"));
    }
}
