package com.ccs.omnimath;

import android.net.Uri;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** Saving, opening, deleting, importing, exporting and sharing projects. */
final class ProjectController {

    interface Host extends Workspace {
        @NonNull
        ProjectState captureProject();

        /** Replaces the workspace because the user asked to. {@code name} is null for a file. */
        void openProject(@NonNull ProjectState project, @Nullable String name);
    }

    private final AppCompatActivity activity;
    private final Host host;
    private final Executor worker;
    private final ExportController exporter;
    private final ProjectStore store;
    private final ActivityResultLauncher<String[]> importLauncher;

    ProjectController(
            @NonNull AppCompatActivity activity, @NonNull Host host, @NonNull Executor worker,
            @NonNull ExportController exporter) {
        this.activity = activity;
        this.host = host;
        this.worker = worker;
        this.exporter = exporter;
        store = new ProjectStore(activity);
        importLauncher = activity.registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::importFrom);
    }

    void autosave() {
        try {
            store.save(ProjectStore.AUTOSAVE, host.captureProject().toJson());
        } catch (IOException | RuntimeException error) {
            android.util.Log.e("OmniMath", "Autosave failed", error);
        }
    }

    /** The workspace as it was when the app was last left, or null on the first launch. */
    @Nullable
    ProjectState loadAutosave() {
        try {
            return ProjectState.fromJson(store.load(ProjectStore.AUTOSAVE));
        } catch (FileNotFoundException firstLaunch) {
            return null;
        } catch (IOException | RuntimeException error) {
            android.util.Log.e("OmniMath", "Autosave is unreadable", error);
            return null;
        }
    }

    void showList() {
        List<String> names = store.names();
        List<String> choices = new ArrayList<>();
        choices.add(activity.getString(R.string.project_save));
        choices.addAll(names);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.projects)
                .setItems(choices.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0) showSaveForm();
                    else showProject(names.get(which - 1));
                })
                .show();
    }

    private void showSaveForm() {
        LinearLayout form = Forms.create(activity);
        TextInputEditText name = Forms.field(
                form, activity.getString(R.string.project_name), "", false);
        Forms.show(activity, R.string.project_save, form, R.string.project_save_action, name,
                dialog -> {
                    String projectName = Forms.text(name).trim();
                    if (projectName.startsWith("_")) {
                        throw new UserException(R.string.error_project_name_reserved);
                    }
                    if (!store.exists(projectName)) {
                        save(projectName);
                        return true;
                    }
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(activity.getString(
                                    R.string.project_replace_title, projectName))
                            .setMessage(R.string.project_replace_message)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.project_replace, (question, which) -> {
                                try {
                                    save(projectName);
                                    dialog.dismiss();
                                } catch (IOException | RuntimeException error) {
                                    host.showError(error);
                                }
                            })
                            .show();
                    return false;
                });
    }

    private void save(String name) throws IOException {
        store.save(name, host.captureProject().toJson());
        host.showMessage(R.string.project_saved);
    }

    private void showProject(String name) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(name)
                .setPositiveButton(R.string.project_open, (dialog, which) -> {
                    try {
                        host.openProject(ProjectState.fromJson(store.load(name)), name);
                    } catch (IOException | RuntimeException error) {
                        host.showError(error);
                    }
                })
                .setNeutralButton(R.string.project_delete, (dialog, which) -> confirmDelete(name))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDelete(String name) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.project_delete_title, name))
                .setMessage(R.string.project_delete_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.project_delete, (dialog, which) -> {
                    try {
                        store.delete(name);
                        host.showMessage(R.string.project_deleted);
                    } catch (IOException | RuntimeException error) {
                        host.showError(error);
                    }
                })
                .show();
    }

    void chooseImport() {
        importLauncher.launch(new String[]{"application/json", "text/plain"});
    }

    /** Opens a project file. Null is what the file picker returns if the user goes back. */
    void importFrom(@Nullable Uri uri) {
        if (uri == null) return;
        worker.execute(() -> {
            try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Cannot read project");
                ProjectState project = ProjectState.fromJson(ProjectStore.read(input));
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) host.openProject(project, null);
                });
            } catch (IOException | RuntimeException error) {
                activity.runOnUiThread(() -> host.showError(error));
            }
        });
    }

    void export() {
        exporter.exportText(ExportController.PROJECT, host.captureProject().toJson().toString());
    }

    void share() {
        exporter.shareText(ExportController.PROJECT, host.captureProject().toJson().toString());
    }
}
