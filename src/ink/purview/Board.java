package ink.purview;

import android.graphics.*;
import android.view.*;
import android.util.LruCache;
import android.widget.Toast;
import java.util.*;
import java.util.concurrent.*;

final class Board extends View {
    final Main host;
    final Scene scene;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final LruCache<Long,Tile> cache;
    final Set<Long> failed=new HashSet<>();
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final RectF window=new RectF(), local=new RectF();
    final GestureDetector taps;
    final ScaleGestureDetector pinch;
    float zoom,fitScale,cx,cy,lastX,lastY;
    boolean pending,closed,multi;
    int budget;
    static final class Tile {
        Bitmap bitmap;
        int sample;
        Tile(Bitmap b,int s){bitmap=b;sample=s;}
    }
    Board(Main h,Scene s){
        super(h); host=h;scene=s;
        budget=(int)Math.min(Runtime.getRuntime().maxMemory()/3,96L*1024*1024);
        cache=new LruCache<Long,Tile>(budget){
            protected int sizeOf(Long k,Tile v){return v.bitmap.getAllocationByteCount();}
        };
        setBackgroundColor(0xff1c1c1c);
        taps=new GestureDetector(h,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public boolean onSingleTapConfirmed(MotionEvent e){if(!multi)host.toggle();return true;}
            public boolean onDoubleTap(MotionEvent e){focus(e.getX(),e.getY());return true;}
        });
        pinch=new ScaleGestureDetector(h,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            public boolean onScaleBegin(ScaleGestureDetector d){
                lastX=d.getFocusX();lastY=d.getFocusY();return true;
            }
            public boolean onScale(ScaleGestureDetector d){
                float x=d.getFocusX(),y=d.getFocusY();
                float next=Math.max(fitScale*.25f,Math.min(Math.max(100f,fitScale*8),zoom*d.getScaleFactor()));
                cx+=(lastX-getWidth()/2f)/zoom-(x-getWidth()/2f)/next;
                cy+=(lastY-getHeight()/2f)/zoom-(y-getHeight()/2f)/next;
                zoom=next;lastX=x;lastY=y;invalidate();return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
    }
    public boolean onTouchEvent(MotionEvent e){
        if(zoom<=0)return true;
        int act=e.getActionMasked();
        if(act==MotionEvent.ACTION_DOWN)multi=false;
        if(e.getPointerCount()>1)multi=true;
        taps.onTouchEvent(e);pinch.onTouchEvent(e);
        if(act==MotionEvent.ACTION_POINTER_UP){
            int i=e.getActionIndex()==0?1:0;
            lastX=e.getX(i);lastY=e.getY(i);
        }else if(e.getPointerCount()==1){
            if(act==MotionEvent.ACTION_MOVE&&!pinch.isInProgress()){
                cx+=(lastX-e.getX())/zoom;cy+=(lastY-e.getY())/zoom;invalidate();
            }
            lastX=e.getX();lastY=e.getY();
        }
        return true;
    }
    protected void onSizeChanged(int w,int h,int ow,int oh){
        if(w<1||h<1)return;
        boolean reset=zoom==0||Math.abs(zoom-fitScale)<1e-6;
        fitScale=Math.min(w*.94f/scene.bounds.width(),Math.max(h*.6f,h-host.dp(130))/scene.bounds.height());
        if(reset)fit();else invalidate();
    }
    void fit(){cx=scene.bounds.centerX();cy=scene.bounds.centerY();zoom=fitScale;invalidate();}
    void focus(float x,float y){
        if(zoom<=0)return;
        x=cx+(x-getWidth()/2f)/zoom;y=cy+(y-getHeight()/2f)/zoom;
        double nearest=Double.MAX_VALUE;
        Scene.Item best=null;
        for(Scene.Item it:scene.items){
            if(it.note!=null||it.annotation||it.alpha==0)continue;
            double d=Math.hypot(it.box.centerX()-x,it.box.centerY()-y);
            if(d<=nearest){nearest=d;best=it;}
        }
        if(best==null){fit();return;}
        cx=best.box.centerX();cy=best.box.centerY();zoom=getWidth()/best.box.width();invalidate();
    }
    void request(Scene.Item it,int sample){
        pending=true;
        worker.execute(()->{
            Bitmap b=null;
            try{b=scene.decode(it,sample);}catch(Exception|OutOfMemoryError ignored){}
            Bitmap result=b;
            post(()->{
                pending=false;if(closed)return;
                if(result==null){
                    if(failed.isEmpty())Toast.makeText(host,"有图片无法解码",Toast.LENGTH_SHORT).show();
                    failed.add(it.image);
                }else cache.put(it.image,new Tile(result,sample));
                postInvalidateOnAnimation();
            });
        });
    }
    protected void onDraw(Canvas c){
        if(zoom<=0||closed)return;
        float halfW=getWidth()/(2*zoom),halfH=getHeight()/(2*zoom);
        window.set(cx-halfW,cy-halfH,cx+halfW,cy+halfH);
        c.save();c.translate(getWidth()/2f,getHeight()/2f);c.scale(zoom,zoom);c.translate(-cx,-cy);
        Published site=scene.published;
        boolean hasPreview=site!=null&&site.overview!=null;
        if(hasPreview){
            paint.setAlpha(255);
            c.drawBitmap(site.overview,null,site.overviewBounds,paint);
            if(zoom<=fitScale*1.05f){c.restore();return;}
        }
        // Limit the total decoded footprint when many layers overlap.
        double demand=0;
        for(Scene.Item item:scene.items){
            if(item.note==null&&item.alpha>0&&RectF.intersects(window,item.box)){
                double side=Math.max(24,Math.max(item.box.width(),item.box.height())*zoom);
                demand+=Math.min((double)item.w*item.h,side*side)*4;
            }
        }
        float quality=(float)Math.min(1.0,Math.sqrt(budget*.48/Math.max(1,demand)));
        Scene.Item next=null;int nextSample=1;
        double best=Double.MAX_VALUE;
        for(Scene.Item it:scene.items){
            if(it.alpha==0||!RectF.intersects(window,it.box))continue;
            c.save();c.concat(it.transform);
            local.set(0,0,it.w,it.h);
            if(it.note!=null){
                if(it.alpha<255)c.saveLayerAlpha(local,it.alpha);
                paint.setColor(it.bg);c.drawRect(local,paint);c.translate(8,8);it.note.draw(c);
                if(it.alpha<255)c.restore();
            }else{
                int sample=1;
                float target=Math.max(8,Math.max(24,Math.max(it.box.width(),it.box.height())*zoom)*quality);
                while(Math.max(it.w,it.h)/(sample*2)>=target||4L*it.w*it.h/sample/sample>budget/2||Math.max(it.w,it.h)/sample>4096)sample*=2;
                Tile t=cache.get(it.image);
                if(t!=null && t.sample*4<=sample && cache.size()>budget*.63){
                    cache.remove(it.image);t=null;
                }
                if(t!=null){
                    paint.setAlpha(it.alpha);
                    c.drawBitmap(t.bitmap,null,local,paint);
                }else if(!hasPreview){
                    paint.setColor(failed.contains(it.image)?0xff713b42:0xff303236);
                    c.drawRect(local,paint);
                }
                if(!pending&&(t==null||t.sample>sample)&&!failed.contains(it.image)){
                    double distance=Math.hypot(cx-it.box.centerX(),cy-it.box.centerY());
                    if(distance<best){next=it;nextSample=sample;best=distance;}
                }
            }
            c.restore();
        }
        c.restore();
        if(next!=null)request(next,nextSample);
    }
    void dispose(){
        closed=true;cache.evictAll();
        worker.execute(scene::close);worker.shutdown();
    }
}
