package com.ccs.omnimath;

import android.content.Context;

import androidx.annotation.NonNull;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Local project files. No network, permissions, or external storage are needed. */
final class ProjectStore {

    static final String AUTOSAVE = "_autosave";
    private static final String EXTENSION = ".json";
    private static final int MAX_BYTES = 1_000_000;
    private static final int MAX_NAME_CHARS = 80;

    private final File directory;

    ProjectStore(@NonNull Context context) {
        directory = new File(context.getFilesDir(), "projects");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Cannot create project storage");
        }
    }

    @NonNull
    List<String> names() {
        List<String> result = new ArrayList<>();
        File[] files = directory.listFiles((dir, name) ->
                name.endsWith(EXTENSION) && !name.equals(AUTOSAVE + EXTENSION));
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                result.add(name.substring(0, name.length() - EXTENSION.length()));
            }
        }
        result.sort(String::compareToIgnoreCase);
        return result;
    }

    boolean exists(@NonNull String name) {
        return file(name).exists();
    }

    void save(@NonNull String name, @NonNull JSONObject project) throws IOException {
        File target = file(name);
        File temporary = new File(directory, target.getName() + ".tmp");
        byte[] bytes = project.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new UserException(R.string.error_project_large);
        try (FileOutputStream stream = new FileOutputStream(temporary)) {
            stream.write(bytes);
            stream.getFD().sync();
        }
        if (!temporary.renameTo(target)) throw new IOException("Could not save project");
    }

    @NonNull
    JSONObject load(@NonNull String name) throws IOException {
        try (InputStream stream = new FileInputStream(file(name))) {
            return read(stream);
        }
    }

    void delete(@NonNull String name) throws IOException {
        if (!file(name).delete()) throw new IOException("Could not delete project");
    }

    private File file(String name) {
        String safe = name.trim();
        if (safe.isEmpty() || safe.length() > MAX_NAME_CHARS || safe.contains("/")
                || safe.contains("\\") || safe.equals(".") || safe.equals("..")) {
            throw new UserException(R.string.error_project_name, MAX_NAME_CHARS);
        }
        return new File(directory, safe + EXTENSION);
    }

    /** Reads JSON of a limited size. {@link ProjectState#fromJson} checks what it says. */
    @NonNull
    static JSONObject read(@NonNull InputStream input) throws IOException {
        try {
            return new JSONObject(new String(readBytes(input), StandardCharsets.UTF_8));
        } catch (JSONException error) {
            throw new UserException(R.string.error_project_format);
        }
    }

    /** @throws UserException if there is more than a file of this app can hold */
    @NonNull
    static byte[] readBytes(@NonNull InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (out.size() + count > MAX_BYTES) {
                throw new UserException(R.string.error_file_large);
            }
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }
}
