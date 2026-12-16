package com.clonebox.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Native, north-up WGS84 map. The fixed blue pin is the exact selected center. */
public final class PlaceMapView extends View {
    public static final int MIN_ZOOM=2, MAX_ZOOM=19;
    private static final int BLUE=0xff4263eb, INK=0xff263653;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final RectF target=new RectF(), attributionBounds=new RectF(), retryBounds=new RectF();
    private final Path pin=new Path();
    private final GestureDetector gestures;
    private final ScaleGestureDetector scales;
    private final float density;
    private double centerX=MapProjection.longitudeToX(121.4737), centerY=MapProjection.latitudeToY(31.2304), level=12;
    private TileStore tiles;
    private ValueAnimator animation;
    private Runnable changeListener;
    private Consumer<String> statusListener;
    private String status="";
    private boolean touchedControl, pinching;
    private int visibleLoaded;

    public PlaceMapView(Context context) {
        super(context);
        density=getResources().getDisplayMetrics().density;
        setFocusable(true); setClickable(true); setMinimumHeight(dp(240));
        setBackgroundColor(0xffedf1f4);
        updateDescription();
        scales=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                cancelAnimation(); pinching=true; return true;
            }
            @Override public boolean onScale(ScaleGestureDetector detector) {
                double delta=Math.log(detector.getScaleFactor())/Math.log(2);
                zoomAt(level+delta,detector.getFocusX(),detector.getFocusY(),true);
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector detector) { pinching=false; }
        });
        gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { cancelAnimation(); return true; }
            @Override public boolean onScroll(MotionEvent first,MotionEvent current,float dx,float dy) {
                if(scales.isInProgress() || pinching || current.getPointerCount()!=1) return true;
                double pixels=worldPixels();
                centerX=MapProjection.wrapX(centerX+dx/pixels); centerY=MapProjection.clampY(centerY+dy/pixels);
                changed(); return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                if(touchedControl) return true;
                performClick();
                double pixels=worldPixels();
                animateCenter(MapProjection.wrapX(centerX+(event.getX()-getWidth()/2.0)/pixels),
                        MapProjection.clampY(centerY+(event.getY()-getHeight()/2.0)/pixels));
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if(!touchedControl) animateZoom(Math.min(MAX_ZOOM,Math.floor(level)+1),event.getX(),event.getY());
                return true;
            }
        });
    }

    /** Programmatic positioning is silent, so coordinate edits never cause recursive UI callbacks. */
    public void moveTo(double latitude,double longitude,int zoom) {
        cancelAnimation();
        centerX=MapProjection.longitudeToX(longitude); centerY=MapProjection.latitudeToY(latitude);
        level=Math.max(MIN_ZOOM,Math.min(MAX_ZOOM,zoom)); updateDescription(); invalidate();
    }
    public double latitude() { return MapProjection.yToLatitude(centerY); }
    public double longitude() { return MapProjection.xToLongitude(centerX); }
    public int zoom() { return (int)Math.round(level); }
    /** Intended for the surrounding screen's user-operated plus/minus buttons. */
    public void zoomBy(int delta) { animateZoom(Math.max(MIN_ZOOM,Math.min(MAX_ZOOM,zoom()+delta)),getWidth()/2f,getHeight()/2f); }
    public void setOnChangeListener(Runnable callback) { changeListener=callback; }
    public void setStatusListener(Consumer<String> listener) {
        statusListener=listener;
        if(listener!=null) listener.accept(status);
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if(tiles==null) tiles=new TileStore(getContext(),this::tilesChanged);
        invalidate();
    }
    @Override protected void onDetachedFromWindow() {
        cancelAnimation();
        if(tiles!=null) { tiles.close(); tiles=null; }
        super.onDetachedFromWindow();
    }
    private int dp(float value) { return Math.round(value*density); }
    private double worldPixels() { return MapProjection.worldPixels(level,dp(256)); }
    private void tilesChanged() {
        String next=tiles==null ? "" : tiles.status();
        if(!next.equals(status)) { status=next; if(statusListener!=null) statusListener.accept(status); }
        postInvalidateOnAnimation();
    }
    private void changed() {
        updateDescription(); postInvalidateOnAnimation();
        if(changeListener!=null) changeListener.run();
    }
    private void updateDescription() {
        setContentDescription(String.format(Locale.CHINA,"位置地图，纬度 %.5f，经度 %.5f，缩放 %d。拖动选点，双击放大，双指缩放。",latitude(),longitude(),zoom()));
    }
    private void cancelAnimation() { if(animation!=null) { animation.cancel(); animation=null; } }
    private void zoomAt(double next,float focusX,float focusY,boolean notify) {
        next=Math.max(MIN_ZOOM,Math.min(MAX_ZOOM,next));
        if(Math.abs(next-level)<1e-8) return;
        double oldWorld=worldPixels(), offsetX=focusX-getWidth()/2.0, offsetY=focusY-getHeight()/2.0;
        double anchorX=centerX+offsetX/oldWorld, anchorY=centerY+offsetY/oldWorld;
        level=next;
        centerX=MapProjection.wrapX(anchorX-offsetX/worldPixels()); centerY=MapProjection.clampY(anchorY-offsetY/worldPixels());
        if(notify) changed(); else invalidate();
    }
    private void animateZoom(double next,float focusX,float focusY) {
        cancelAnimation();
        if(Math.abs(next-level)<1e-8) return;
        animation=ValueAnimator.ofFloat((float)level,(float)next); animation.setDuration(220);
        animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(value -> zoomAt((float)value.getAnimatedValue(),focusX,focusY,true)); animation.start();
    }
    private void animateCenter(double x,double y) {
        cancelAnimation();
        double originX=centerX, originY=centerY, dx=MapProjection.shortestXDelta(centerX,x), dy=y-centerY;
        animation=ValueAnimator.ofFloat(0,1); animation.setDuration(240); animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(value -> {
            float fraction=(float)value.getAnimatedValue();
            centerX=MapProjection.wrapX(originX+dx*fraction); centerY=MapProjection.clampY(originY+dy*fraction); changed();
        }); animation.start();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(getWidth()<=0 || getHeight()<=0) return;
        int tileZoom=Math.max(MIN_ZOOM,Math.min(MAX_ZOOM,(int)Math.floor(level)));
        int dimension=1<<tileZoom;
        double tileSize=dp(256)*Math.pow(2,level-tileZoom), world=tileSize*dimension;
        double left=centerX*world-getWidth()/2.0, top=centerY*world-getHeight()/2.0;
        int minX=(int)Math.floor(left/tileSize), maxX=(int)Math.floor((left+getWidth()-1)/tileSize);
        int minY=Math.max(0,(int)Math.floor(top/tileSize)), maxY=Math.min(dimension-1,(int)Math.floor((top+getHeight()-1)/tileSize));
        List<TileStore.Key> visible=new ArrayList<>(); visibleLoaded=0;
        for(int row=minY;row<=maxY;row++) for(int column=minX;column<=maxX;column++) {
            int wrapped=((column%dimension)+dimension)%dimension;
            TileStore.Key key=new TileStore.Key(tileZoom,wrapped,row); visible.add(key);
            float x=(float)(column*tileSize-left), y=(float)(row*tileSize-top);
            target.set(x,y,(float)(x+tileSize+.5),(float)(y+tileSize+.5));
            Bitmap bitmap=tiles==null ? null : tiles.peek(key);
            if(bitmap!=null) { paint.setColor(Color.WHITE); canvas.drawBitmap(bitmap,null,target,paint); visibleLoaded++; }
            else if(drawCachedAncestor(canvas,target,key)) visibleLoaded++;
            else drawPlaceholder(canvas,target,column,row);
        }
        // Request only currently visible tiles, starting nearest the selection pin.
        visible.sort(Comparator.comparingDouble(key -> {
            double dx=MapProjection.shortestXDelta(centerX,(key.x+.5)/dimension), dy=(key.y+.5)/dimension-centerY;
            return dx*dx+dy*dy;
        }));
        if(tiles!=null) tiles.setVisible(visible);
        drawPin(canvas);
        drawScale(canvas);
        drawAttribution(canvas);
        drawStatus(canvas);
    }
    private void drawPlaceholder(Canvas canvas,RectF rect,int x,int y) {
        paint.setStyle(Paint.Style.FILL); paint.setColor(((x+y)&1)==0 ? 0xffedf1f4 : 0xffe8eef2); canvas.drawRect(rect,paint);
        paint.setColor(0xffdae3e9); paint.setStrokeWidth(dp(.65f));
        canvas.drawLine(rect.left,rect.top,rect.right,rect.top,paint); canvas.drawLine(rect.left,rect.top,rect.left,rect.bottom,paint);
        float cx=rect.centerX(),cy=rect.centerY();
        paint.setColor(0xffd6e0e8); canvas.drawCircle(cx,cy,dp(2),paint);
    }
    private boolean drawCachedAncestor(Canvas canvas,RectF destination,TileStore.Key key) {
        if(tiles==null) return false;
        for(int difference=1;difference<=3 && key.z-difference>=MIN_ZOOM;difference++) {
            int factor=1<<difference;
            Bitmap parent=tiles.peek(new TileStore.Key(key.z-difference,key.x/factor,key.y/factor));
            if(parent==null) continue;
            int x=key.x%factor,y=key.y%factor;
            Rect source=new Rect(x*parent.getWidth()/factor,y*parent.getHeight()/factor,
                    (x+1)*parent.getWidth()/factor,(y+1)*parent.getHeight()/factor);
            paint.setColor(Color.WHITE); canvas.drawBitmap(parent,source,destination,paint); return true;
        }
        return false;
    }
    private void drawPin(Canvas canvas) {
        float x=getWidth()/2f,y=getHeight()/2f;
        paint.setStyle(Paint.Style.FILL); paint.setColor(0x174263eb); canvas.drawCircle(x,y,dp(29),paint);
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(1)); paint.setColor(0x384263eb); canvas.drawCircle(x,y,dp(29),paint);
        paint.setColor(0xff5d78ee); canvas.drawLine(x-dp(36),y,x-dp(32),y,paint); canvas.drawLine(x+dp(32),y,x+dp(36),y,paint);
        canvas.drawLine(x,y+dp(32),x,y+dp(36),paint);
        paint.setStyle(Paint.Style.FILL); paint.setColor(0x26344972); canvas.drawOval(x-dp(8),y-dp(2),x+dp(8),y+dp(3),paint);
        pin.reset(); pin.moveTo(x,y);
        pin.cubicTo(x-dp(4),y-dp(8),x-dp(14),y-dp(16),x-dp(14),y-dp(26));
        pin.cubicTo(x-dp(14),y-dp(44),x+dp(14),y-dp(44),x+dp(14),y-dp(26));
        pin.cubicTo(x+dp(14),y-dp(16),x+dp(4),y-dp(8),x,y); pin.close();
        paint.setColor(Color.WHITE); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(4)); canvas.drawPath(pin,paint);
        paint.setColor(BLUE); paint.setStyle(Paint.Style.FILL); canvas.drawPath(pin,paint);
        paint.setColor(Color.WHITE); canvas.drawCircle(x,y-dp(27),dp(5),paint);
    }
    private void drawScale(Canvas canvas) {
        double metersPerPixel=Math.cos(Math.toRadians(latitude()))*40075016.68557849/worldPixels();
        double raw=metersPerPixel*dp(86), magnitude=Math.pow(10,Math.floor(Math.log10(raw)));
        double value=raw/magnitude, step=value>=5 ? 5 : value>=2 ? 2 : 1, meters=step*magnitude;
        float width=(float)(meters/metersPerPixel), x=getWidth()-dp(16)-width, y=getHeight()-dp(17);
        String label=meters>=1000 ? formatScale(meters/1000)+" km" : formatScale(meters)+" m";
        paint.setTextSize(dp(10)); paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        float labelWidth=paint.measureText(label), boxLeft=Math.min(x- dp(5),getWidth()-dp(16)-labelWidth-dp(5));
        paint.setColor(0xeaffffff); canvas.drawRoundRect(boxLeft,y-dp(24),getWidth()-dp(10),y+dp(7),dp(5),dp(5),paint);
        paint.setColor(INK); canvas.drawText(label,getWidth()-dp(16)-labelWidth,y-dp(9),paint);
        paint.setStrokeWidth(dp(1.5f)); canvas.drawLine(x,y,getWidth()-dp(16),y,paint);
        canvas.drawLine(x,y-dp(4),x,y,paint); canvas.drawLine(getWidth()-dp(16),y-dp(4),getWidth()-dp(16),y,paint);
    }
    private static String formatScale(double value) { return value>=1 ? String.format(Locale.ROOT,"%.0f",value) : String.format(Locale.ROOT,"%.1f",value); }
    private void drawAttribution(Canvas canvas) {
        String text=tiles==null ? "© OpenStreetMap contributors" : tiles.attribution();
        paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL)); paint.setTextSize(dp(10));
        float maxWidth=Math.max(dp(80),getWidth()-dp(125));
        // Keep the full attribution visible, wrapping long provider credits instead of truncating.
        List<String> lines=new ArrayList<>(); String remaining=text;
        while(!remaining.isEmpty()) {
            int count=paint.breakText(remaining,true,maxWidth,null);
            if(count<=0) count=1;
            if(count<remaining.length()) { int space=remaining.lastIndexOf(' ',count); if(space>0) count=space; }
            lines.add(remaining.substring(0,count).trim()); remaining=remaining.substring(count).trim();
        }
        float width=0; for(String line:lines) width=Math.max(width,paint.measureText(line));
        float height=dp(8)+lines.size()*dp(13);
        attributionBounds.set(dp(10),getHeight()-dp(10)-height,dp(24)+width,getHeight()-dp(10));
        paint.setColor(0xedffffff); canvas.drawRoundRect(attributionBounds,dp(5),dp(5),paint);
        paint.setColor(0xff415774);
        float baseline=attributionBounds.top+dp(13);
        for(String line:lines) { canvas.drawText(line,attributionBounds.left+dp(7),baseline,paint); baseline+=dp(13); }
    }
    private void drawStatus(Canvas canvas) {
        retryBounds.setEmpty();
        if(!status.isEmpty()) {
            String label="地图未完全加载 · 点击重试";
            if(visibleLoaded>0) label="部分区域暂不可用 · 重试";
            paint.setTextSize(dp(12)); paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            float width=Math.min(getWidth()-dp(24),paint.measureText(label)+dp(26));
            retryBounds.set(dp(12),dp(12),dp(12)+width,dp(48));
            paint.setColor(0xfafff8e7); canvas.drawRoundRect(retryBounds,dp(18),dp(18),paint);
            paint.setColor(0xff886226); canvas.drawText(label,retryBounds.left+dp(13),retryBounds.top+dp(23),paint);
        } else if(visibleLoaded==0) {
            String label="正在加载地图…";
            paint.setTextSize(dp(12)); paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            target.set(dp(12),dp(12),dp(38)+paint.measureText(label),dp(46));
            paint.setColor(0xf5ffffff); canvas.drawRoundRect(target,dp(17),dp(17),paint);
            paint.setColor(0xff627389); canvas.drawText(label,dp(25),dp(34),paint);
        }
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if(!isEnabled()) return false;
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN) {
            touchedControl=attributionBounds.contains(event.getX(),event.getY()) || retryBounds.contains(event.getX(),event.getY());
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
        }
        if(touchedControl) {
            if(event.getActionMasked()==MotionEvent.ACTION_CANCEL) {
                if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
                touchedControl=false; return true;
            }
            if(event.getActionMasked()==MotionEvent.ACTION_UP) {
                performClick();
                if(attributionBounds.contains(event.getX(),event.getY())) {
                    try {
                        Intent intent=new Intent(Intent.ACTION_VIEW,Uri.parse(tiles==null ? "https://www.openstreetmap.org/copyright" : tiles.copyrightUrl()));
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); getContext().startActivity(intent);
                    } catch(Exception unavailable) { announceForAccessibility("无法打开浏览器，请访问 openstreetmap.org/copyright"); }
                } else if(retryBounds.contains(event.getX(),event.getY()) && tiles!=null) { tiles.retry(); invalidate(); }
                if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }
        scales.onTouchEvent(event); gestures.onTouchEvent(event);
        if(event.getActionMasked()==MotionEvent.ACTION_UP || event.getActionMasked()==MotionEvent.ACTION_CANCEL) {
            pinching=false;
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,"放大地图"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,"缩小地图"));
    }
    @Override public boolean performAccessibilityAction(int action,Bundle args) {
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) { zoomBy(1); return true; }
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) { zoomBy(-1); return true; }
        return super.performAccessibilityAction(action,args);
    }
}
