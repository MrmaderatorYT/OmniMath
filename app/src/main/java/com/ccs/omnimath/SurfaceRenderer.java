package com.ccs.omnimath;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.opengl.*;
import java.nio.*;
import java.util.*;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** ES 2.0 mesh rendering with real per-fragment depth testing. All positions are native samples. */
final class SurfaceRenderer implements GLSurfaceView.Renderer {
    static final class Mesh {
        final FloatBuffer triangles, lines;
        final int triangleCount, lineCount, color;
        Mesh(float[] xyz,int n,int color) {
            this.color=color;
            float[] triangles=new float[(n-1)*(n-1)*6*6];
            float[] lines=new float[(n-1)*(n-1)*8*6];
            int ti=0,li=0;
            for(int r=0;r<n-1;r++) for(int c=0;c<n-1;c++) {
                int a=(r*n+c)*3,b=a+3,d=((r+1)*n+c)*3,e=d+3;
                if(!finite(xyz,a)||!finite(xyz,b)||!finite(xyz,d)||!finite(xyz,e)) continue;
                float ux=xyz[b]-xyz[a],uy=xyz[b+1]-xyz[a+1],uz=xyz[b+2]-xyz[a+2];
                float vx=xyz[d]-xyz[a],vy=xyz[d+1]-xyz[a+1],vz=xyz[d+2]-xyz[a+2];
                float nx=uy*vz-uz*vy,ny=uz*vx-ux*vz,nz=ux*vy-uy*vx;
                float length=(float)Math.sqrt(nx*nx+ny*ny+nz*nz);
                if(!Float.isFinite(length)||length==0) continue;
                nx/=length;ny/=length;nz/=length;
                int[] ids={a,b,e,a,e,d};
                for(int id:ids) ti=vertex(triangles,ti,xyz,id,nx,ny,nz);
                int[] edges={a,b,b,e,e,d,d,a};
                for(int id:edges) li=vertex(lines,li,xyz,id,0,0,1);
            }
            triangleCount=ti/6;lineCount=li/6;triangles=Arrays.copyOf(triangles,ti);lines=Arrays.copyOf(lines,li);
            this.triangles=buffer(triangles);this.lines=buffer(lines);
        }
        Mesh(float[] lines,int color) {
            this.color=color;this.lines=buffer(lines);lineCount=lines.length/6;
            triangles=buffer(new float[0]);triangleCount=0;
        }
        private static int vertex(float[] out,int i,float[] source,int id,float nx,float ny,float nz) {
            out[i++]=source[id];out[i++]=source[id+1];out[i++]=source[id+2];
            out[i++]=nx;out[i++]=ny;out[i++]=nz;return i;
        }
        private static boolean finite(float[] p,int i) { return Float.isFinite(p[i])&&Float.isFinite(p[i+1])&&Float.isFinite(p[i+2]); }
    }

    volatile List<Mesh> meshes=Collections.emptyList();
    volatile double[] scene={-6,6,-6,6,-6,6,-0.65,0.58,1};
    private final int background;
    private int program,position,normal,mvpLocation,colorLocation,litLocation,zLocation;
    private int width=1,height=1;
    private final float[] mvp=new float[16];
    private double[] referenceScene;
    private Mesh gridMesh;
    private List<Mesh> axisMeshes;
    boolean showGrid=true,showAxes=true;
    SurfaceRenderer(int background) { this.background=background; }

    @Override public void onSurfaceCreated(GL10 unused,EGLConfig config) {
        int vertex=shader(GLES20.GL_VERTEX_SHADER,
                "uniform mat4 uMvp; attribute vec3 aPosition; attribute vec3 aNormal; varying float vLight; varying float vZ;"+
                "void main(){gl_Position=uMvp*vec4(aPosition,1.0);vZ=aPosition.z;vLight=0.35+0.65*abs(dot(normalize(aNormal),normalize(vec3(0.4,-0.6,1.0))));}");
        int fragment=shader(GLES20.GL_FRAGMENT_SHADER,
                "precision mediump float;uniform vec4 uColor;uniform float uLit;uniform vec2 uZ;varying float vLight;varying float vZ;"+
                "void main(){if(vZ<uZ.x||vZ>uZ.y)discard;gl_FragColor=vec4(uColor.rgb*mix(1.0,vLight,uLit),uColor.a);}");
        program=GLES20.glCreateProgram();GLES20.glAttachShader(program,vertex);GLES20.glAttachShader(program,fragment);GLES20.glLinkProgram(program);
        int[] success=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,success,0);
        if(success[0]==0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
        GLES20.glDeleteShader(vertex);GLES20.glDeleteShader(fragment);
        position=GLES20.glGetAttribLocation(program,"aPosition");normal=GLES20.glGetAttribLocation(program,"aNormal");
        mvpLocation=GLES20.glGetUniformLocation(program,"uMvp");colorLocation=GLES20.glGetUniformLocation(program,"uColor");
        litLocation=GLES20.glGetUniformLocation(program,"uLit");zLocation=GLES20.glGetUniformLocation(program,"uZ");
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);GLES20.glDepthFunc(GLES20.GL_LEQUAL);
        GLES20.glClearColor(Color.red(background)/255f,Color.green(background)/255f,Color.blue(background)/255f,1);
    }
    private static int shader(int type,String source) {
        int id=GLES20.glCreateShader(type);GLES20.glShaderSource(id,source);GLES20.glCompileShader(id);
        int[] success=new int[1];GLES20.glGetShaderiv(id,GLES20.GL_COMPILE_STATUS,success,0);
        if(success[0]==0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(id));return id;
    }
    @Override public void onSurfaceChanged(GL10 unused,int width,int height) {
        this.width=Math.max(1,width);this.height=Math.max(1,height);GLES20.glViewport(0,0,width,height);
    }
    static void matrix(double[] s,int width,int height,float[] result) {
        float[] v=new float[16],p=new float[16],m=new float[16],t=new float[16];
        float aspect=width/(float)Math.max(1,height);
        float extent=8f/(float)s[8];
        Matrix.orthoM(p,0,-extent*Math.max(1,aspect),extent*Math.max(1,aspect),-extent/Math.min(1,aspect),extent/Math.min(1,aspect),1,100);
        double yaw=s[6],pitch=s[7];
        Matrix.setLookAtM(v,0,(float)(24*Math.cos(pitch)*Math.sin(yaw)),(float)(-24*Math.cos(pitch)*Math.cos(yaw)),(float)(24*Math.sin(pitch)),
                0,0,0,0,0,1);
        double span=Math.max(s[1]-s[0],Math.max(s[3]-s[2],s[5]-s[4]));
        Matrix.setIdentityM(m,0);float scale=(float)(12/span);Matrix.scaleM(m,0,scale,scale,scale);
        Matrix.translateM(m,0,(float)(-(s[0]+s[1])/2),(float)(-(s[2]+s[3])/2),(float)(-(s[4]+s[5])/2));
        Matrix.multiplyMM(t,0,v,0,m,0);Matrix.multiplyMM(result,0,p,0,t,0);
    }
    @Override public void onDrawFrame(GL10 unused) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT|GLES20.GL_DEPTH_BUFFER_BIT);
        double[] s=scene;matrix(s,width,height,mvp);
        GLES20.glUseProgram(program);GLES20.glUniformMatrix4fv(mvpLocation,1,false,mvp,0);
        GLES20.glUniform2f(zLocation,(float)s[4],(float)s[5]);
        GLES20.glEnableVertexAttribArray(position);GLES20.glEnableVertexAttribArray(normal);
        boolean boundsChanged=referenceScene == null;
        if(!boundsChanged) for(int i=0;i<6;i++) if(referenceScene[i]!=s[i]) {boundsChanged=true;break;}
        if(boundsChanged) {
            gridMesh=referenceGrid(s);axisMeshes=axes(s);referenceScene=s.clone();
        }
        if(showGrid) draw(gridMesh,false,false);
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL);GLES20.glPolygonOffset(1,1);
        for(Mesh mesh:meshes) draw(mesh,true,true);
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL);
        for(Mesh mesh:meshes) draw(mesh,false,false);
        if(showAxes) for(Mesh axis:axisMeshes) draw(axis,false,false);
        GLES20.glDisableVertexAttribArray(position);GLES20.glDisableVertexAttribArray(normal);
    }
    private void draw(Mesh mesh,boolean triangles,boolean lit) {
        FloatBuffer buffer=(triangles?mesh.triangles:mesh.lines).duplicate();
        int count=triangles?mesh.triangleCount:mesh.lineCount;if(count==0)return;
        buffer.position(0);GLES20.glVertexAttribPointer(position,3,GLES20.GL_FLOAT,false,24,buffer);
        buffer.position(3);GLES20.glVertexAttribPointer(normal,3,GLES20.GL_FLOAT,false,24,buffer);
        GLES20.glUniform4f(colorLocation,Color.red(mesh.color)/255f,Color.green(mesh.color)/255f,Color.blue(mesh.color)/255f,1);
        GLES20.glUniform1f(litLocation,lit?1:0);GLES20.glDrawArrays(triangles?GLES20.GL_TRIANGLES:GLES20.GL_LINES,0,count);
    }
    private static Mesh referenceGrid(double[] s) {
        float z=(float)Math.max(s[4],Math.min(s[5],0));List<Float> data=new ArrayList<>();
        for(int i=0;i<=10;i++) {
            float x=(float)(s[0]+(s[1]-s[0])*i/10),y=(float)(s[2]+(s[3]-s[2])*i/10);
            line(data,x,(float)s[2],z,x,(float)s[3],z);
            line(data,(float)s[0],y,z,(float)s[1],y,z);
        }
        return new Mesh(toArray(data),0xFF9A9DA5);
    }
    static List<Mesh> axes(double[] s) {
        float x=(float)Math.max(s[0],Math.min(s[1],0)),y=(float)Math.max(s[2],Math.min(s[3],0)),z=(float)Math.max(s[4],Math.min(s[5],0));
        List<Mesh> axes=new ArrayList<>();
        List<Float> data=new ArrayList<>();line(data,(float)s[0],y,z,(float)s[1],y,z);axes.add(new Mesh(toArray(data),0xFFD75151));
        data.clear();line(data,x,(float)s[2],z,x,(float)s[3],z);axes.add(new Mesh(toArray(data),0xFF3F9F62));
        data.clear();line(data,x,y,(float)s[4],x,y,(float)s[5]);axes.add(new Mesh(toArray(data),0xFF5277DD));return axes;
    }
    private static void line(List<Float> data,float x,float y,float z,float a,float b,float c) {
        for(float value:new float[]{x,y,z,0,0,1,a,b,c,0,0,1})data.add(value);
    }
    private static float[] toArray(List<Float> data){float[] result=new float[data.size()];for(int i=0;i<result.length;i++)result[i]=data.get(i);return result;}
    private static FloatBuffer buffer(float[] values){FloatBuffer b=ByteBuffer.allocateDirect(values.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();b.put(values).position(0);return b;}

    /** Own offscreen context so PNGs use the same depth-tested renderer as the screen. */
    Bitmap export(int size,double[] exportScene,boolean grid,boolean axes) {
        EGLDisplay previousDisplay=EGL14.eglGetCurrentDisplay();
        EGLContext previousContext=EGL14.eglGetCurrentContext();
        EGLSurface previousDraw=EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
        EGLSurface previousRead=EGL14.eglGetCurrentSurface(EGL14.EGL_READ);
        EGLDisplay display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if(!EGL14.eglInitialize(display,new int[2],0,new int[2],0))throw new IllegalStateException("EGL initialization failed");
        android.opengl.EGLConfig[] configs=new android.opengl.EGLConfig[1];int[] count=new int[1];
        EGL14.eglChooseConfig(display,new int[]{EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_DEPTH_SIZE,24,EGL14.EGL_NONE},0,configs,0,1,count,0);
        if(count[0]==0)throw new IllegalStateException("No offscreen GL configuration");
        EGLContext context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
        EGLSurface surface=EGL14.eglCreatePbufferSurface(display,configs[0],new int[]{EGL14.EGL_WIDTH,size,EGL14.EGL_HEIGHT,size,EGL14.EGL_NONE},0);
        try {
            if(!EGL14.eglMakeCurrent(display,surface,surface,context))throw new IllegalStateException("Offscreen rendering unavailable");
            SurfaceRenderer copy=new SurfaceRenderer(background);copy.meshes=meshes;copy.scene=exportScene;copy.showGrid=grid;copy.showAxes=axes;
            copy.onSurfaceCreated(null,null);copy.onSurfaceChanged(null,size,size);copy.onDrawFrame(null);
            ByteBuffer pixels=ByteBuffer.allocateDirect(size*size*4).order(ByteOrder.nativeOrder());
            GLES20.glReadPixels(0,0,size,size,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixels);
            int[] argb=new int[size*size];
            for(int y=0;y<size;y++)for(int x=0;x<size;x++){int index=((size-1-y)*size+x)*4;
                argb[y*size+x]=Color.argb(pixels.get(index+3)&255,pixels.get(index)&255,pixels.get(index+1)&255,pixels.get(index+2)&255);}
            GLES20.glDeleteProgram(copy.program);
            // Canvas adds axis labels after the GL readback, so the result must be mutable.
            Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
            bitmap.setPixels(argb,0,size,0,0,size,size);
            return bitmap;
        } finally {
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display,surface);EGL14.eglDestroyContext(display,context);
            if(previousContext!=EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(previousDisplay,previousDraw,previousRead,previousContext);
            }
            // The default display is shared with GLSurfaceView. eglTerminate would invalidate
            // the live renderer's context/surface as well, so only destroy our own export objects.
        }
    }
}
