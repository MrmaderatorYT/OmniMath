package com.ccs.omnimath;

import android.content.Context;
import android.graphics.*;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.*;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class FeatureIntegrationTest {
    @Test public void workspaceLaunchAndRecreation() {
        try(androidx.test.core.app.ActivityScenario<MainActivity> scenario =
                    androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                assertNotNull(activity.findViewById(R.id.graph_view));
                assertTrue(activity.findViewById(R.id.surface_graph_view) instanceof SurfaceGraphView);
                ((com.google.android.material.button.MaterialButtonToggleGroup)activity.findViewById(R.id.view_mode_toggle)).check(R.id.mode_3d);
                SurfaceGraphView view=activity.findViewById(R.id.surface_graph_view);
                Bitmap export=view.createExportBitmap(256,1);
                assertEquals(256,export.getWidth());export.recycle();view.resetCamera();
            });
            scenario.recreate();
            scenario.onActivity(activity -> assertNotNull(activity.findViewById(R.id.view_mode_toggle)));
        }
    }
    @Test public void nativeDomainAndCalculus() {
        try(MathEngine.CompiledExpression square=MathEngine.compile("y=x^2 {-2<x<=3}")) {
            assertTrue(Double.isNaN(square.evaluate(-2,0,0,null,false,0)));
            assertEquals(9,square.evaluate(3,0,0,null,false,0),1e-8);
            assertEquals(4,square.derivative(2,null,false),1e-6);
            assertEquals(2.0/3,square.integral(-1,1,null,false),1e-6);
        }
    }
    @Test public void depthBufferPreservesNearerSurfaceRegardlessOfOrder() {
        double[] scene={-6,6,-6,6,-6,6,0,Math.PI/2-0.001,1};
        SurfaceRenderer renderer=new SurfaceRenderer(Color.WHITE);
        renderer.meshes=Arrays.asList(new SurfaceRenderer.Mesh(plane(2),2,Color.RED),
                new SurfaceRenderer.Mesh(plane(-2),2,Color.BLUE));
        Bitmap image=renderer.export(256,scene,false,false);
        int center=image.getPixel(128,128);
        assertTrue("Closer red plane must hide blue plane",Color.red(center)>Color.blue(center)+50);
        image.recycle();
    }
    private static float[] plane(float z) {return new float[]{-4,-4,z,4,-4,z,-4,4,z,4,4,z};}

    @Test public void bundledOcrRecognizesPrintedEquation() throws Exception {
        Bitmap image=Bitmap.createBitmap(1200,300,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(image);canvas.drawColor(Color.WHITE);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.BLACK);paint.setTextSize(100);
        canvas.drawText("y = x + 2",80,180,paint);
        TextRecognizer recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            Text result=Tasks.await(recognizer.process(InputImage.fromBitmap(image,0)),30,TimeUnit.SECONDS);
            assertTrue(result.getText(),result.getText().replaceAll("\\s+","").contains("x+2"));
        } finally {recognizer.close();image.recycle();}
    }
    @Test public void projectRoundTripRetainsFunctionAndVisibility() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        ProjectStore store=new ProjectStore(context);String name="_integration_"+System.nanoTime();
        JSONObject original=new JSONObject().put("schema",1).put("functions",new JSONArray().put(
                new JSONObject().put("expression","y=x^2 {-2<x<3}").put("visible",false)));
        try {
            store.save(name,original);
            JSONObject loaded=store.load(name);
            assertEquals("y=x^2 {-2<x<3}",loaded.getJSONArray("functions").getJSONObject(0).getString("expression"));
            assertFalse(loaded.getJSONArray("functions").getJSONObject(0).getBoolean("visible"));
        } finally {store.delete(name);}
    }
}
