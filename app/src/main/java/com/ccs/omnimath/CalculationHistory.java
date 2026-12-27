package com.ccs.omnimath;

import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The last results of the calculator, kept between launches. */
final class CalculationHistory {

    static final int LIMIT = 50;
    private static final String KEY = "history";

    private final SharedPreferences preferences;
    /** The newest one comes first. */
    private final List<Calculation> entries = new ArrayList<>();

    CalculationHistory(@NonNull SharedPreferences preferences) {
        this.preferences = preferences;
        try {
            JSONArray saved = new JSONArray(preferences.getString(KEY, "[]"));
            for (int i = 0; i < saved.length() && i < LIMIT; ++i) {
                JSONObject entry = saved.getJSONObject(i);
                entries.add(new Calculation(entry.getString("expression"),
                        entry.has("exact") ? entry.getString("exact") : null,
                        entry.getDouble("value")));
            }
        } catch (JSONException damaged) {
            entries.clear();
        }
    }

    @NonNull
    List<Calculation> entries() {
        return Collections.unmodifiableList(entries);
    }

    /** The last calculation, or null if there is none. */
    @Nullable
    Calculation latest() {
        return entries.isEmpty() ? null : entries.get(0);
    }

    void add(@NonNull Calculation calculation) {
        entries.add(0, calculation);
        if (entries.size() > LIMIT) entries.remove(entries.size() - 1);
        save();
    }

    void clear() {
        entries.clear();
        save();
    }

    private void save() {
        try {
            JSONArray array = new JSONArray();
            for (Calculation entry : entries) {
                array.put(new JSONObject()
                        .put("expression", entry.expression)
                        .put("exact", entry.exact)
                        .put("value", entry.value));
            }
            preferences.edit().putString(KEY, array.toString()).apply();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
