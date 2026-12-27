package com.ccs.omnimath;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.core.content.IntentCompat;

/**
 * Receives project files from other apps and hands them to {@link MainActivity}.
 *
 * <p>There must be only one workspace, since every one would save itself over the others. Making
 * the main activity a {@code singleTask} would ensure that too, but then a tap on the app's icon
 * would close the camera or the file picker that is open on top of it.</p>
 */
public final class OpenProjectActivity extends Activity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        Uri uri = Intent.ACTION_SEND.equals(intent.getAction())
                ? IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class)
                : intent.getData();
        if (uri != null) {
            Intent open = new Intent(this, MainActivity.class)
                    .setAction(MainActivity.ACTION_OPEN_PROJECT)
                    .setData(uri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try {
                startActivity(new Intent(open).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            } catch (SecurityException error) {
                // The other app has sent the file without the permission to read it, so there is
                // none to pass on. The main activity will say that the file cannot be opened.
                startActivity(open);
            }
        }
        finish();
    }
}
