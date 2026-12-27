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
    @Test public void calculatorEvaluatesWithGraphEngine() {
        try(androidx.test.core.app.ActivityScenario<MainActivity> scenario =
                    androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                com.google.android.material.textfield.TextInputEditText input=activity.findViewById(R.id.calculator_input);
                com.google.android.material.textfield.TextInputLayout layout=activity.findViewById(R.id.calculator_input_layout);
                // Functions the old calculator parser lacked, implicit multiplication, an open parenthesis.
                assertEquals("10083",calculate(input,"2(3+4)!+log2(8"));assertNull(layout.getError());
                assertEquals("0.3",calculate(input,"0.1+0.2+0*atan2(1,1)"));assertNull(layout.getError());
                // A failed calculation keeps the expression and explains why.
                assertEquals("2x+1",calculate(input,"2x+1"));
                assertEquals(activity.getString(R.string.calculator_variable_error,"x"),String.valueOf(layout.getError()));
                assertEquals("1/0",calculate(input,"1/0"));
                assertEquals(activity.getString(R.string.calculator_undefined_error),String.valueOf(layout.getError()));
                assertEquals("y>2",calculate(input,"y>2"));
                assertEquals(activity.getString(R.string.calculator_expression_error),String.valueOf(layout.getError()));
                assertEquals("nosuch(2)",calculate(input,"nosuch(2)"));assertNotNull(layout.getError());
                assertEquals("5",calculate(input,"2+3"));assertNull(layout.getError());
            });
        }
    }
    private static String calculate(android.widget.EditText input,String expression) {
        input.setText(expression);input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        return String.valueOf(input.getText());
    }

    private static MathTypesetter.Caret caretOf(MathTypesetter typesetter,int offset) {
        MathTypesetter.Caret caret=new MathTypesetter.Caret();typesetter.caret(offset,caret);return caret;
    }
    @Test public void formulaCaretFollowsTheTypesetLayout() {
        MathTypesetter typesetter=new MathTypesetter(48f);
        typesetter.setSource("12",0);float lineHeight=typesetter.getAscent()+typesetter.getDescent();
        // An exponent raises the caret; closing its hidden parenthesis returns to the baseline.
        typesetter.setSource("x^(2+1)",0);
        assertTrue(caretOf(typesetter,6).bottom<caretOf(typesetter,1).bottom-4f);
        assertEquals(caretOf(typesetter,1).bottom,caretOf(typesetter,7).bottom,0.01f);
        assertEquals(typesetter.getWidth(),caretOf(typesetter,7).x,0.01f);
        // A fraction stacks: numerator above the denominator, and the field grows.
        typesetter.setSource("(x+1)/(x-1)",0);
        assertTrue(typesetter.getAscent()+typesetter.getDescent()>lineHeight*1.6f);
        assertTrue(caretOf(typesetter,4).bottom<=caretOf(typesetter,7).top);
        assertTrue(caretOf(typesetter,11).x>caretOf(typesetter,10).x);
        // Touching the edge of a denominator types inside its undrawn parentheses.
        MathTypesetter.Caret inside=caretOf(typesetter,7);
        assertEquals(7,typesetter.offsetAt(inside.x,(inside.top+inside.bottom)/2f));
        inside=caretOf(typesetter,4);
        assertEquals(4,typesetter.offsetAt(inside.x,(inside.top+inside.bottom)/2f));
        // An unfinished exponent offers a slot, and the caret is inside it.
        typesetter.setSource("x^",0);
        assertTrue(caretOf(typesetter,2).x>caretOf(typesetter,1).x);
        assertTrue(caretOf(typesetter,2).bottom<caretOf(typesetter,1).bottom);
        // Touching where a caret is drawn selects that caret again, for every reachable offset.
        for(String source:new String[]{"y=x^2","(x+1)/(x-1)","sqrt(x^2+1)/2","abs(x)^(1/2)","sin(pi x)+2theta","1/","root(x,3)","y=x^2 {-2<x<=3}","((1/2)/3)^x!",
                "f'(x)+f(x+1)","y={x<0: -x, x>=0: x^2}","{x<0: 1/x, 2}","sum(n,1,10,n^2)/2","prod(k,1,n,k)","sum(n,1,","f''(","nCr(5,2)"}) {
            typesetter.setSource(source,1<<('f'-'a'));
            for(int offset=0;offset<=source.length();offset++) {
                MathTypesetter.Caret expected=caretOf(typesetter,offset);
                assertTrue(source,Float.isFinite(expected.x)&&expected.x>=-0.01f&&expected.x<=typesetter.getWidth()+0.01f);
                MathTypesetter.Caret found=caretOf(typesetter,typesetter.offsetAt(expected.x,(expected.top+expected.bottom)/2f));
                assertEquals(source+" @"+offset,expected.x,found.x,0.01f);
                assertEquals(source+" @"+offset,expected.top,found.top,0.01f);
            }
        }
    }
    @Test public void formulaFieldKeepsPlainTextAndGrowsForFractions() {
        try(androidx.test.core.app.ActivityScenario<MainActivity> scenario =
                    androidx.test.core.app.ActivityScenario.launch(MainActivity.class)) {
            int[] plainHeight=new int[1];
            scenario.onActivity(activity -> {
                MathEditText input=activity.findViewById(R.id.calculator_input);
                input.setText("12");
                input.measure(android.view.View.MeasureSpec.makeMeasureSpec(600,android.view.View.MeasureSpec.EXACTLY),0);
                plainHeight[0]=input.getMeasuredHeight();
                input.setText("(1+2)/(3+4)");
                input.measure(android.view.View.MeasureSpec.makeMeasureSpec(600,android.view.View.MeasureSpec.EXACTLY),0);
                assertTrue(input.getMeasuredHeight()>plainHeight[0]);
                assertEquals("(1+2)/(3+4)",String.valueOf(input.getText()));
                assertEquals("0.428571428571",calculate(input,"(1+2)/(3+4)"));
            });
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
            // The app reads X as x.
            assertTrue(result.getText(),result.getText().replaceAll("\\s+","")
                    .toLowerCase(java.util.Locale.ROOT).contains("x+2"));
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
