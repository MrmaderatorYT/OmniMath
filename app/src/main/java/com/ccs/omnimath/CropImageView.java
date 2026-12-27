package com.ccs.omnimath;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;

/** Fit-center photo with four draggable crop corners; crop coordinates stay in image space. */
final class CropImageView extends View {
    private Bitmap image;
    private final RectF crop=new RectF(),display=new RectF();
    private final RectF box=new RectF();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int corner=-1;
    CropImageView(Context context){super(context);setContentDescription(context.getString(R.string.crop_content_description));}
    void setImage(Bitmap bitmap){image=bitmap;crop.set(0,0,bitmap.getWidth(),bitmap.getHeight());invalidate();}
    Bitmap cropBitmap() {
        int left=Math.max(0,(int)crop.left),top=Math.max(0,(int)crop.top);
        int width=Math.max(1,Math.min(image.getWidth()-left,(int)crop.width()));
        int height=Math.max(1,Math.min(image.getHeight()-top,(int)crop.height()));
        return Bitmap.createBitmap(image,left,top,width,height).copy(Bitmap.Config.ARGB_8888,false);
    }
    @Override protected void onDraw(Canvas canvas) {
        if(image==null)return;
        float scale=Math.min(getWidth()/(float)image.getWidth(),getHeight()/(float)image.getHeight());
        float w=image.getWidth()*scale,h=image.getHeight()*scale;
        display.set((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
        canvas.drawBitmap(image,null,display,paint);
        box.set(display.left+crop.left*scale,display.top+crop.top*scale,display.left+crop.right*scale,display.top+crop.bottom*scale);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(3);paint.setColor(Color.CYAN);canvas.drawRect(box,paint);
        paint.setStyle(Paint.Style.FILL);
        float radius=10*getResources().getDisplayMetrics().density;
        canvas.drawCircle(box.left,box.top,radius,paint);
        canvas.drawCircle(box.right,box.top,radius,paint);
        canvas.drawCircle(box.right,box.bottom,radius,paint);
        canvas.drawCircle(box.left,box.bottom,radius,paint);
        paint.setColor(Color.WHITE);
    }
    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if(image==null||display.width()==0)return false;
        float scale=display.width()/image.getWidth();
        float x=Math.max(0,Math.min(image.getWidth(),(event.getX()-display.left)/scale));
        float y=Math.max(0,Math.min(image.getHeight(),(event.getY()-display.top)/scale));
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN) {
            double best=Double.MAX_VALUE;
            float[][] points={{crop.left,crop.top},{crop.right,crop.top},{crop.right,crop.bottom},{crop.left,crop.bottom}};
            for(int i=0;i<4;i++){double distance=Math.hypot(x-points[i][0],y-points[i][1]);if(distance<best){best=distance;corner=i;}}
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        } else if(event.getActionMasked()==MotionEvent.ACTION_MOVE) {
            if(corner==0||corner==3)crop.left=Math.min(x,crop.right-1);else crop.right=Math.max(x,crop.left+1);
            if(corner==0||corner==1)crop.top=Math.min(y,crop.bottom-1);else crop.bottom=Math.max(y,crop.top+1);
            invalidate();
        } else if(event.getActionMasked()==MotionEvent.ACTION_UP||event.getActionMasked()==MotionEvent.ACTION_CANCEL) {
            corner=-1;if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);performClick();
        }
        return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
