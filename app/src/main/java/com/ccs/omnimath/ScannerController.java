package com.ccs.omnimath;

import android.graphics.*;
import androidx.exifinterface.media.ExifInterface;
import android.net.Uri;
import android.widget.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.*;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.*;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Full-resolution camera/gallery → crop → bundled on-device OCR → editable validated equations. */
final class ScannerController implements AutoCloseable {
    interface Listener { void onEquations(List<String> sources); }
    private final AppCompatActivity activity;
    private final Workspace workspace;
    private final Listener listener;
    private final TextRecognizer recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<Uri> camera;
    private final ActivityResultLauncher<String> gallery;
    private boolean closed;
    ScannerController(AppCompatActivity activity,Workspace workspace,Listener listener) {
        this.activity=activity;this.workspace=workspace;this.listener=listener;
        camera=activity.registerForActivityResult(new ActivityResultContracts.TakePicture(),success-> {
            String source=activity.getPreferences(0).getString("scanner_camera_uri",null);
            activity.getPreferences(0).edit().remove("scanner_camera_uri").apply();
            if(success&&source!=null)load(Uri.parse(source));
        });
        gallery=activity.registerForActivityResult(new ActivityResultContracts.GetContent(),uri->{if(uri!=null)load(uri);});
    }
    void open() {
        new MaterialAlertDialogBuilder(activity).setTitle(R.string.scanner_title)
                .setItems(new String[]{activity.getString(R.string.scanner_camera),activity.getString(R.string.scanner_gallery)},(d,index)-> {
                    if(index==1){gallery.launch("image/*");return;}
                    try {
                        File directory=new File(activity.getCacheDir(),"scanner");if(!directory.exists()&&!directory.mkdirs())throw new IOException("Cannot create camera storage");
                        File image=new File(directory,"capture.jpg");
                        Uri uri=FileProvider.getUriForFile(activity,activity.getPackageName()+".files",image);
                        activity.getPreferences(0).edit().putString("scanner_camera_uri",uri.toString()).apply();
                        camera.launch(uri);
                    } catch(Exception error){showError(error);}
                }).show();
    }
    private void load(Uri uri) {
        worker.execute(()-> {
            try {
                BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
                try(InputStream input=activity.getContentResolver().openInputStream(uri)){BitmapFactory.decodeStream(input,null,options);}
                if(options.outWidth<=0||options.outHeight<=0)throw new UserException(R.string.scanner_error_image);
                options.inSampleSize=1;
                while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>2400)options.inSampleSize*=2;
                options.inJustDecodeBounds=false;options.inPreferredConfig=Bitmap.Config.ARGB_8888;
                Bitmap decoded;
                try(InputStream input=activity.getContentResolver().openInputStream(uri)){decoded=BitmapFactory.decodeStream(input,null,options);}
                if(decoded==null)throw new UserException(R.string.scanner_error_image);
                Matrix rotation=new Matrix();
                try(InputStream input=activity.getContentResolver().openInputStream(uri)) {
                    int orientation=new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
                    switch(orientation) {
                        case 2:rotation.setScale(-1,1);break;
                        case 3:rotation.setRotate(180);break;
                        case 4:rotation.setScale(1,-1);break;
                        case 5:rotation.setRotate(90);rotation.postScale(-1,1);break;
                        case 6:rotation.setRotate(90);break;
                        case 7:rotation.setRotate(-90);rotation.postScale(-1,1);break;
                        case 8:rotation.setRotate(-90);break;
                    }
                } catch(IOException ignored){}
                Bitmap oriented=rotation.isIdentity()?decoded:Bitmap.createBitmap(decoded,0,0,decoded.getWidth(),decoded.getHeight(),rotation,true);
                if(oriented!=decoded)decoded.recycle();
                activity.runOnUiThread(()-> {if(closed)oriented.recycle();else showCrop(oriented);});
            } catch(Exception error){activity.runOnUiThread(()->showError(error));}
        });
    }
    private void showCrop(Bitmap initial) {
        Bitmap[] image={initial};
        boolean[] active={true};
        LinearLayout content=new LinearLayout(activity);content.setOrientation(LinearLayout.VERTICAL);
        TextView hint=new TextView(activity);hint.setText(R.string.scanner_hint);hint.setPadding(24,12,24,12);content.addView(hint);
        CropImageView crop=new CropImageView(activity);crop.setImage(initial);content.addView(crop,new LinearLayout.LayoutParams(-1,(int)(320*activity.getResources().getDisplayMetrics().density)));
        MaterialButton rotate=new MaterialButton(activity);rotate.setText(R.string.scanner_rotate);content.addView(rotate);
        rotate.setOnClickListener(v-> {
            Matrix matrix=new Matrix();matrix.setRotate(90);
            Bitmap next=Bitmap.createBitmap(image[0],0,0,image[0].getWidth(),image[0].getHeight(),matrix,true);
            crop.setImage(next);image[0].recycle();image[0]=next;
        });
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.scanner_title)
                .setView(content).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.scanner_crop,null).create();
        dialog.setOnDismissListener(d->{active[0]=false;crop.setVisibility(android.view.View.GONE);image[0].recycle();});
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v-> {
            Bitmap selected=crop.cropBitmap();dialog.getButton(-1).setEnabled(false);rotate.setEnabled(false);
            recognizer.process(InputImage.fromBitmap(selected,0))
                    .addOnSuccessListener(text->{if(!closed&&active[0]){dialog.dismiss();showReview(normalize(text.getText()));}})
                    .addOnFailureListener(error->{if(!closed&&active[0]){dialog.getButton(-1).setEnabled(true);rotate.setEnabled(true);showError(new UserException(R.string.scanner_error_recognition));}})
                    .addOnCompleteListener(task->selected.recycle());
        }));dialog.show();
    }
    static String normalize(String text) {
        return text.replace('−','-').replace('–','-').replace('×','*').replace('÷','/')
                .replace("²","^2").replace("³","^3").replace("π","pi").replace("θ","theta")
                .replace("≤","<=").replace("≥",">=").replace("√","sqrt ");
    }
    private void showReview(String source) {
        TextInputLayout layout=new TextInputLayout(activity);layout.setHint(activity.getString(R.string.scanner_review));
        TextInputEditText input=new TextInputEditText(activity);input.setMinLines(3);input.setMaxLines(8);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        layout.addView(input);input.setText(source);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(activity).setTitle(R.string.scanner_review)
                .setView(layout).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.apply,null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v-> {
            List<String> expressions=new ArrayList<>();
            String text=input.getText()==null?"":input.getText().toString();
            for(String line:text.split("[\\r\\n;]+"))if(!line.trim().isEmpty())expressions.add(line.trim());
            // An equation may use what the functions on screen or the other lines define.
            ProjectDefinitions definitions=workspace.definitions().with(expressions);
            try {
                if(expressions.isEmpty())throw new UserException(R.string.scanner_error_empty);
                for(String expression:expressions)definitions.expression(expression).compile().close();
                listener.onEquations(expressions);dialog.dismiss();
            } catch(RuntimeException error){layout.setError(ErrorText.describe(activity,error));}
        }));dialog.show();
    }
    private void showError(Exception error) {
        if(!closed&&!activity.isFinishing())new MaterialAlertDialogBuilder(activity).setTitle(R.string.scanner_title)
                .setMessage(ErrorText.describe(activity,error)).setPositiveButton(android.R.string.ok,null).show();
    }
    @Override public void close(){closed=true;recognizer.close();worker.shutdownNow();}
}
