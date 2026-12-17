package com.clonebox.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.ref.SoftReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Requests one picture of the current viewport after the user stops moving.
 * Does not scrape tile hosts, prefetch, stitch images, or write map images to disk. */
final class AmapViewport implements AutoCloseable {
    static final int MAX_ZOOM=17;
    // Only reuse an identical recent view, in memory. No map image or key on disk.
    private static final AtomicLong epoch=new AtomicLong();
    private static volatile SoftReference<Preview> last=new SoftReference<>(null);
    private static final class Preview {
        final Frame frame;
        final Bitmap image;
        final long generation, time=SystemClock.elapsedRealtime();
        Preview(Frame frame, Bitmap image, long generation) {
            this.frame=frame; this.image=image; this.generation=generation;
        }
    }
    static void clearPreview() {
        epoch.incrementAndGet();
        last.clear();
    }
    private final long generation=epoch.get();
    private static final class Frame {
        final double x,y;
        final int zoom,w,h;
        Frame(double x,double y,int zoom,int w,int h) {
            this.x=x; this.y=y; this.zoom=zoom; this.w=w; this.h=h;
        }
        boolean same(Frame b) {
            return b!=null && Math.abs(x-b.x)<1e-10 && Math.abs(y-b.y)<1e-10
                    && zoom==b.zoom && w==b.w && h==b.h;
        }
    }
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AmapService api;
    private final Runnable changed;
    private final RectF destination=new RectF();
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private Frame wanted, shown;
    private Future<?> request;
    private Bitmap bitmap;
    private String error="";
    private boolean closed;
    AmapViewport(String key,Runnable changed) {
        this.api=new AmapService(key);
        this.changed=changed;
    }
    boolean draw(Canvas canvas,int width,int height,double x,double y,double level,double pixelScale) {
        if(closed || !api.configured()) return false;
        int zoom=Math.max(1,Math.min(MAX_ZOOM,(int)Math.round(level)));
        double scale=pixelScale*Math.pow(2,level-zoom);
        int w=Math.min(1024,Math.max(1,(int)Math.ceil(width/scale)));
        int h=Math.min(1024,Math.max(1,(int)Math.ceil(height/scale)));
        if(wanted==null || wanted.x!=x || wanted.y!=y || wanted.zoom!=zoom || wanted.w!=w || wanted.h!=h) {
            wanted=new Frame(x,y,zoom,w,h);
            error="";
            ui.removeCallbacks(load);
            if(request!=null) { request.cancel(true); request=null; }
            Preview preview=last.get();
            if(preview!=null && generation==preview.generation && generation==epoch.get()
                    && SystemClock.elapsedRealtime()-preview.time<180_000
                    && wanted.same(preview.frame) && !preview.image.isRecycled()) {
                shown=preview.frame; bitmap=preview.image;
            }
            if(!wanted.same(shown)) ui.postDelayed(load,bitmap==null?180:500);
        }
        if(bitmap==null || shown==null) return false;
        double world=MapProjection.worldPixels(level,256*pixelScale);
        double size=pixelScale*Math.pow(2,level-shown.zoom);
        double dx=MapProjection.shortestXDelta(x,shown.x)*world, dy=(shown.y-y)*world;
        float left=(float)((width-shown.w*size)/2+dx), top=(float)((height-shown.h*size)/2+dy);
        destination.set(left,top,(float)(left+shown.w*size),(float)(top+shown.h*size));
        if(!destination.intersects(0,0,width,height)) return false;
        canvas.drawBitmap(bitmap,null,destination,paint);
        return true;
    }
    String status() { return api.configured() ? error : AmapService.NOT_CONFIGURED; }
    private final Runnable load=this::submit;
    private void submit() {
        if(closed || wanted==null) return;
        Frame frame=wanted;
        request=worker.submit(()->{
            try {
                Coordinates center=new Coordinates(MapProjection.yToLatitude(frame.y),MapProjection.xToLongitude(frame.x));
                Bitmap image=api.image(center,frame.zoom,frame.w,frame.h);
                ui.post(()->{
                    if(closed || frame!=wanted) return;
                    shown=frame; bitmap=image; request=null; error="";
                    if(generation==epoch.get()) last=new SoftReference<>(new Preview(frame,image,generation));
                    changed.run();
                });
            } catch(AmapService.Unavailable e) {
                ui.post(()->{
                    if(closed || frame!=wanted) return;
                    error=e.getMessage(); request=null;
                    changed.run();
                });
            }
        });
    }
    void retry() { if(!closed && !error.isEmpty()) { error=""; submit(); changed.run(); } }
    @Override public void close() {
        closed=true;
        ui.removeCallbacksAndMessages(null);
        worker.shutdownNow(); api.close(); bitmap=null;
    }
}
