package com.drivehub.kamera.dev;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class ThreadLoadTest {
    private static ThreadLoad.Task stat(String name, long user, long system) {
        return ThreadLoad.parse("71 (" + name + ") S 1 2 0 0 -1 4 5 6 7 8 " + user + " " + system + " 0 0 20 0 9 0 1");
    }

    @Test public void readsUserPlusSystemTimeWhateverTheNameHolds() {
        ThreadLoad.Task task = stat("odd) (name", 120, 30);
        assertEquals("odd) (name", task.name);
        assertEquals(150, task.ticks);
        assertNull(ThreadLoad.parse(null));
        assertNull(ThreadLoad.parse("71 (cut) S 1 2"));
    }

    @Test public void threadsOfOneKindShareAName() {
        assertEquals("capture", ThreadLoad.kind("capture-3"));
        assertEquals("GLThread", ThreadLoad.kind("GLThread 412"));
        assertEquals("Binder", ThreadLoad.kind("Binder:812_4"));
        assertEquals("42", ThreadLoad.kind("42"));
    }

    @Test public void listsTheBusiestFirstSinceThePreviousReading() {
        Map<Integer, ThreadLoad.Task> before = new HashMap<>(), after = new HashMap<>();
        before.put(1, stat("capture-0", 100, 0));
        before.put(2, stat("capture-1", 100, 0));
        before.put(3, stat("GLThread 9", 500, 0));
        before.put(4, stat("idle", 7, 0));
        before.put(5, stat("ended", 900, 0));
        after.put(1, stat("capture-0", 110, 10));
        after.put(2, stat("capture-1", 120, 0));
        after.put(3, stat("GLThread 9", 510, 0));
        after.put(4, stat("idle", 7, 0));
        after.put(6, stat("new", 5, 0));
        assertEquals("capture x2 20.0, GLThread 5.0, new 2.5", ThreadLoad.describe(before, after, 0.5));
        assertEquals("no task", ThreadLoad.describe(after, after, 0.5));
    }
}
