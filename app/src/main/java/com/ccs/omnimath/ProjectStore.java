package com.ccs.omnimath;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Local project files. No network, permissions, or external storage are needed. */
final class ProjectStore {
    private static final int MAX_BYTES = 1_000_000;
    private final File directory;
    ProjectStore(Context context) {
        directory = new File(context.getFilesDir(), "projects");
        if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("Cannot create project storage");
    }
    List<String> names() {
        List<String> result = new ArrayList<>();
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".json") && !name.equals("_autosave.json"));
        if (files != null) for (File file : files) result.add(file.getName().substring(0, file.getName().length()-5));
        result.sort(String::compareToIgnoreCase);
        return result;
    }
    void save(String name, JSONObject project) throws IOException {
        File target = file(name);
        File temporary = new File(directory, target.getName()+".tmp");
        byte[] bytes = project.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Project is too large");
        try (FileOutputStream stream = new FileOutputStream(temporary)) {
            stream.write(bytes); stream.getFD().sync();
        }
        if (!temporary.renameTo(target)) throw new IOException("Could not save project");
    }
    JSONObject load(String name) throws IOException, JSONException {
        try (InputStream stream = new FileInputStream(file(name))) { return read(stream); }
    }
    void delete(String name) throws IOException {
        if (!file(name).delete()) throw new IOException("Could not delete project");
    }
    private File file(String name) {
        String safe = name.trim();
        if (safe.isEmpty() || safe.length()>80 || safe.contains("/") || safe.contains("\\") || safe.equals(".") || safe.equals(".."))
            throw new IllegalArgumentException("Use a project name of 1–80 characters without slashes");
        return new File(directory, safe+".json");
    }
    static JSONObject read(InputStream input) throws IOException, JSONException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192]; int count;
        while ((count=input.read(buffer))!=-1) {
            if (out.size()+count > MAX_BYTES) throw new IOException("Project is too large");
            out.write(buffer,0,count);
        }
        JSONObject object = new JSONObject(out.toString("UTF-8"));
        if (object.optInt("schema") != 1) throw new JSONException("Unsupported project format");
        JSONArray functions=object.getJSONArray("functions");
        if (functions.length()>12) throw new JSONException("At most 12 functions are supported");
        for (int i=0;i<functions.length();i++) {
            String source=functions.getJSONObject(i).getString("expression");
            if (source.length()>4096) throw new JSONException("Expression is too long");
        }
        return object;
    }
}
