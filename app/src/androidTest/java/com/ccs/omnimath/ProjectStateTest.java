package com.ccs.omnimath;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Project files. A device test because the JSON classes of unit tests are empty stubs. */
@RunWith(AndroidJUnit4.class)
public class ProjectStateTest {

    @Test
    public void projectsRoundTripAndDamagedOnesAreRejected() throws Exception {
        ProjectState project = new ProjectState();
        Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
        project.functions.add(new ProjectState.Function("ax^2", false, 0xFF123456));
        project.parameters[0] = 2.5;
        project.viewport = new double[]{-1, 2, -3, 4};
        project.degrees = true;
        project.mode = ProjectState.MODE_TABLE;
        project.customX = "1, 2";
        project.data = new double[]{1, 2.5, -3, 4};
        project.equalAxes = false;
        project.angleTicks = true;
        String json = project.toJson().toString();

        ProjectState read = ProjectState.fromJson(new JSONObject(json));
        assertEquals(json, read.toJson().toString());
        assertEquals("ax^2", read.functions.get(0).expression);
        assertFalse(read.functions.get(0).visible);
        assertArrayEquals(project.viewport, read.viewport, 0);
        assertArrayEquals(project.data, read.data, 0);
        assertFalse(read.equalAxes);
        assertTrue(read.angleTicks);

        List<JSONObject> damaged = new ArrayList<>();
        damaged.add(new JSONObject());
        damaged.add(new JSONObject(json).put("schema", 2));
        damaged.add(new JSONObject(json).put("viewport", new JSONArray("[1,-1,0,1]")));
        damaged.add(new JSONObject(json).put("parameters", new JSONArray("[1]")));
        damaged.add(new JSONObject(json).put("customX", "1, two"));
        // The step matters only without a list of X values.
        damaged.add(new JSONObject(json).put("customX", "").put("tableStep", 0));
        damaged.add(new JSONObject(json).put("surface", new JSONArray("[1,2,3]")));
        damaged.add(new JSONObject(json).put("data", new JSONArray("[1,2,3]")));
        damaged.add(new JSONObject(json).put("data", new JSONArray("[1,\"two\"]")));
        for (JSONObject broken : damaged) {
            assertThrows(broken.toString(), UserException.class,
                    () -> ProjectState.fromJson(broken));
        }
    }

    /** Files of version 1.3 do not know data points, and it does not know their keys. */
    @Test
    public void olderProjectsCanStillBeRead() throws Exception {
        ProjectState project = new ProjectState();
        Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
        JSONObject json = project.toJson();
        assertFalse(json.has("data") || json.has("equalAxes") || json.has("angleTicks"));
        ProjectState read = ProjectState.fromJson(json);
        assertEquals(0, read.data.length);
        assertTrue(read.equalAxes);
        assertFalse(read.angleTicks);
    }

    @Test
    public void storedProjectsAreFoundByName() throws Exception {
        ProjectStore store = new ProjectStore(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        String name = "test " + System.nanoTime();
        assertFalse(store.exists(name));
        store.save(name, new JSONObject());
        try {
            assertTrue(store.exists(name));
            assertTrue(store.names().contains(name));
        } finally {
            store.delete(name);
        }
        assertFalse(store.exists(name));
        assertThrows(UserException.class, () -> store.exists("../x"));
    }
}
