package com.ccs.omnimath;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.*;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.*;
import android.widget.FrameLayout;
import androidx.annotation.*;
import com.google.android.material.color.MaterialColors;
import java.util.*;
import java.util.concurrent.*;

/** Native sampled meshes displayed by an ES 2.0 depth-tested renderer. */
public final class SurfaceGraphView extends FrameLayout {
    public static final class SurfaceDef {
        final Expression expression;final int color;final double[] parameters;
        SurfaceDef(@NonNull Expression expression,@ColorInt int color,@NonNull double[] parameters) {
            this.expression=expression;this.color=color;this.parameters=parameters.clone();
        }
    }
    private final GLSurfaceView glView;
    private final SurfaceRenderer renderer;
    private final View labels;
    private final TextPaint labelPaint=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ScaleGestureDetector scaleDetector;
    private volatile long revision;
    private double[] scene={-6,6,-6,6,-6,6,-0.65,0.58,1};
    private float lastX,lastY;
    private String error;
    public SurfaceGraphView(Context context){this(context,null);}
    public SurfaceGraphView(Context context,AttributeSet attrs) {
        super(context,attrs);
        int background=MaterialColors.getColor(this,com.google.android.material.R.attr.colorSurface,Color.WHITE);
        renderer=new SurfaceRenderer(background);
        glView=new GLSurfaceView(context);glView.setEGLContextClientVersion(2);
        glView.setEGLConfigChooser(8,8,8,8,24,0);glView.setPreserveEGLContextOnPause(true);
        glView.setRenderer(renderer);glView.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        addView(glView,new LayoutParams(-1,-1));
        labelPaint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,14,getResources().getDisplayMetrics()));
        labels=new View(context) {
            @Override protected void onDraw(Canvas canvas) { drawLabels(canvas,getWidth(),getHeight(),scene,true); }
        };addView(labels,new LayoutParams(-1,-1));
        scaleDetector=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector) {
                scene[8]=Math.max(0.3,Math.min(8,scene[8]*detector.getScaleFactor()));refreshCamera();return true;
            }
        });
        setContentDescription(context.getString(R.string.surface_content_description));
    }
    public void setSurfaces(@NonNull List<SurfaceDef> definitions,boolean degrees) {
        List<SurfaceDef> snapshot=new ArrayList<>(definitions);
        long serial=++revision;double[] bounds=scene.clone();
        worker.execute(()-> {
            if(serial!=revision)return;
            List<SurfaceRenderer.Mesh> next=new ArrayList<>();String firstError=null;
            int n=Math.max(28,Math.min(64,1+(int)Math.sqrt(10000.0/Math.max(1,snapshot.size()))));
            for(SurfaceDef def:snapshot) {
                if(serial!=revision)return;
                try(MathEngine.CompiledExpression expression=def.expression.compile()) {
                    if(expression.getKind()!=MathEngine.KIND_SURFACE)continue;
                    float[] vertices=expression.generateSurface(bounds[0],bounds[1],bounds[2],bounds[3],n,def.parameters,degrees);
                    next.add(new SurfaceRenderer.Mesh(vertices,n,def.color));
                } catch(RuntimeException e){if(firstError==null)firstError=ErrorText.describe(getContext(),e);}
            }
            String completedError=firstError;
            main.post(()-> {
                if(serial!=revision)return;
                renderer.meshes=Collections.unmodifiableList(next);error=completedError;refreshCamera();
            });
        });
    }
    public void resetCamera(){setCameraPreset(0);scene[8]=1;refreshCamera();}
    public void setCameraPreset(int preset) {
        scene[6]=preset==3?Math.PI/2:0;
        scene[7]=preset==1?Math.PI/2-0.001:0;
        if(preset==0){scene[6]=-0.65;scene[7]=0.58;}
        refreshCamera();
    }
    public double[] getSceneState(){return scene.clone();}
    static void validateSceneState(double[] values) {
        if(values.length!=9)throw new UserException(R.string.error_project_format);
        for(double value:values)if(!Double.isFinite(value))throw new UserException(R.string.error_number_required);
        for(int i=0;i<6;i+=2)if(values[i]>=values[i+1]||Math.abs(values[i])>1e6||Math.abs(values[i+1])>1e6||values[i+1]-values[i]<1e-5)
            throw new UserException(R.string.error_surface_range);
        if(values[8]<0.3||values[8]>8)throw new UserException(R.string.error_project_format);
    }
    public void setSceneState(double[] values){validateSceneState(values);scene=values.clone();refreshCamera();}
    private void refreshCamera(){renderer.scene=scene.clone();glView.requestRender();labels.invalidate();}
    public void onPause(){glView.onPause();}
    public void onResume(){glView.onResume();}
    @Override public boolean onInterceptTouchEvent(MotionEvent event){return true;}
    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN) {
            lastX=event.getX();lastY=event.getY();
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        } else if(event.getActionMasked()==MotionEvent.ACTION_MOVE) {
            if(!scaleDetector.isInProgress()&&event.getPointerCount()==1) {
                scene[6]+=(event.getX()-lastX)*0.009;
                scene[7]=Math.max(-1.55,Math.min(1.55,scene[7]+(event.getY()-lastY)*0.009));refreshCamera();
            }
            lastX=event.getX();lastY=event.getY();
        } else if(event.getActionMasked()==MotionEvent.ACTION_POINTER_UP) {
            // The finger that stays on the screen goes on from where it is. The view must not jump.
            int remaining=event.getActionIndex()==0?1:0;
            lastX=event.getX(remaining);lastY=event.getY(remaining);
        } else if(event.getActionMasked()==MotionEvent.ACTION_UP||event.getActionMasked()==MotionEvent.ACTION_CANCEL) {
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);performClick();
        }
        return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
    public Bitmap createExportBitmap(int size,float zoom) {return createExportBitmap(size,zoom,true,true,true);}
    public Bitmap createExportBitmap(int size,float zoom,boolean grid,boolean axes,boolean showLabels) {
        if(size<256||size>4096)throw new IllegalArgumentException("Invalid export size");
        double[] camera=scene.clone();camera[8]=Math.max(0.3,Math.min(8,camera[8]*zoom));
        Bitmap bitmap=renderer.export(size,camera,grid,axes);
        if(axes&&showLabels)drawLabels(new Canvas(bitmap),size,size,camera,false);
        return bitmap;
    }
    private void drawLabels(Canvas canvas,int width,int height,double[] camera,boolean message) {
        float[] matrix=new float[16];SurfaceRenderer.matrix(camera,width,height,matrix);
        double x=Math.max(camera[0],Math.min(camera[1],0)),y=Math.max(camera[2],Math.min(camera[3],0)),z=Math.max(camera[4],Math.min(camera[5],0));
        double[][] positions={{camera[1],y,z},{x,camera[3],z},{x,y,camera[5]}};
        String[] names={"X","Y","Z"};int[] colors={0xFFD75151,0xFF3F9F62,0xFF5277DD};
        for(int i=0;i<3;i++) {
            float[] point={(float)positions[i][0],(float)positions[i][1],(float)positions[i][2],1},out=new float[4];
            Matrix.multiplyMV(out,0,matrix,0,point,0);labelPaint.setColor(colors[i]);
            canvas.drawText(names[i],(out[0]/out[3]+1)*width/2+4,(1-out[1]/out[3])*height/2-4,labelPaint);
        }
        if(message&&renderer.meshes.isEmpty()) {
            labelPaint.setColor(0xFF777777);
            String text=error==null?"z = f(x,y)":error;
            // Below the mode switch. The sliders cover the lower edge.
            int margin=Forms.dp(getContext(),24),top=Forms.dp(getContext(),64);
            canvas.save();canvas.translate(margin,top);
            StaticLayout.Builder.obtain(text,0,text.length(),labelPaint,Math.max(1,width-2*margin))
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).build().draw(canvas);
            canvas.restore();
        }
    }
    @Override protected void onDetachedFromWindow(){++revision;worker.shutdownNow();super.onDetachedFromWindow();}
}
