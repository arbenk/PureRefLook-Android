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
    boolean pending,closed,multi,doubleTap;
    Scene.Item selected, dragging;
    Matrix original;
    float span, snapX, snapY;
    boolean changed, moved;
    float startX,startY;
    final Paint outline=new Paint(Paint.ANTI_ALIAS_FLAG);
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
            public boolean onSingleTapConfirmed(MotionEvent e){if(!multi&&!host.editing)host.toggle();return true;}
            public boolean onDoubleTap(MotionEvent e){
                if(host.editing){
                    Scene.Item item=hit(e.getX(),e.getY());
                    if(item==null)return false;
                    removeCallbacks(activate);dragging=null;gesture=null;doubleTap=true;
                    if(selected!=null&&selected!=item)select(null);
                    center(item,getWidth()/item.box.width());
                }else focus(e.getX(),e.getY());
                return true;
            }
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
        if(zoom<=0||host.editBusy)return true;
        int act=e.getActionMasked();
        if(act==MotionEvent.ACTION_DOWN){multi=false;doubleTap=false;}
        if(e.getPointerCount()>1)multi=true;
        taps.onTouchEvent(e);
        if(doubleTap)return true;
        if(host.editing&&editTouch(e))return true;
        pinch.onTouchEvent(e);
        if(act==MotionEvent.ACTION_POINTER_UP){
            int i=e.getActionIndex()==0?1:0;
            lastX=e.getX(i);lastY=e.getY(i);
        }else if(e.getPointerCount()==1){
            if(act==MotionEvent.ACTION_MOVE&&host.editing&&dragging!=null)return true;
            if(act==MotionEvent.ACTION_MOVE&&!pinch.isInProgress()){
                cx+=(lastX-e.getX())/zoom;cy+=(lastY-e.getY())/zoom;invalidate();
            }
            lastX=e.getX();lastY=e.getY();
        }
        return true;
    }
    void select(Scene.Item item){
        if(item!=selected)selectedTile=null;
        selected=item;host.selectionChanged();invalidate();
    }
    private Scene.Item hit(float x,float y){
        Matrix inverse=new Matrix();
        for(int i=scene.items.size()-1;i>=0;i--){
            Scene.Item item=scene.items.get(i);
            if(item.alpha==0||!item.transform.invert(inverse))continue;
            float[] point={cx+(x-getWidth()/2f)/zoom,cy+(y-getHeight()/2f)/zoom};
            inverse.mapPoints(point);
            if(point[0]>=0&&point[0]<=item.w&&point[1]>=0&&point[1]<=item.h)return item;
        }
        return null;
    }
    private enum Gesture { SELECT, MOVE, ROTATE, SCALE, WAIT }
    private Gesture gesture;
    private Tile selectedTile;
    private float rx,ry,centerX,centerY,pivotX,pivotY,initialAngle,axis;
    private Matrix base;
    private final Runnable activate=this::activateLayer;
    private void activateLayer(){
        if(closed||!host.editing||host.editBusy||gesture!=Gesture.SELECT||dragging==null||moved)return;
        select(dragging);gesture=Gesture.MOVE;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }
    private float clamp(float value,float min,float max){return Math.max(min,Math.min(max,value));}
    private void handles(){
        float edge=host.dp(26);
        float[] points={selected.w*.5f,selected.h*.5f,selected.w,0};
        selected.transform.mapPoints(points);
        pivotX=points[0];pivotY=points[1];
        centerX=(pivotX-cx)*zoom+getWidth()/2f;
        centerY=(pivotY-cy)*zoom+getHeight()/2f;
        float dx=(points[2]-pivotX)*zoom,dy=(points[3]-pivotY)*zoom;
        float length=Math.max(.01f,(float)Math.hypot(dx,dy));
        float radius=Math.max(host.dp(52),length+host.dp(14));
        rx=clamp(centerX+dx*radius/length,edge,getWidth()-edge);
        ry=clamp(centerY+dy*radius/length,host.dp(87),getHeight()-host.dp(96));
        if(rx>getWidth()-host.dp(88)&&ry>getHeight()-host.dp(252))rx=getWidth()-host.dp(96);
        if(Math.hypot(rx-centerX,ry-centerY)<host.dp(42))
            rx+=rx<getWidth()*.5f?host.dp(54):-host.dp(54);
    }
    private float angleAt(float x,float y){
        return (float)Math.toDegrees(Math.atan2(y-centerY,x-centerX));
    }
    private void transformAboutCenter(float scale,float degrees){
        Matrix next=new Matrix(base);
        next.postTranslate(-pivotX,-pivotY);
        next.postScale(scale,scale);
        next.postRotate(degrees);
        next.postTranslate(pivotX,pivotY);
        preview(dragging,next);
        changed=true;
    }
    private boolean editTouch(MotionEvent e){
        int action=e.getActionMasked();
        float x=e.getX(),y=e.getY();
        if(action==MotionEvent.ACTION_DOWN){
            removeCallbacks(activate);
            gesture=Gesture.SELECT;
            if(selected!=null){
                handles();
                if(Math.hypot(x-rx,y-ry)<=host.dp(26))gesture=Gesture.ROTATE;
            }
            dragging=gesture==Gesture.ROTATE?selected:hit(x,y);
            if(gesture!=Gesture.ROTATE&&selected!=null){
                Matrix inverse=new Matrix();
                float[] at={cx+(x-getWidth()/2f)/zoom,cy+(y-getHeight()/2f)/zoom};
                if(selected.transform.invert(inverse)){
                    inverse.mapPoints(at);
                    if(at[0]>=0&&at[1]>=0&&at[0]<=selected.w&&at[1]<=selected.h){
                        dragging=selected;gesture=Gesture.MOVE;
                    }
                }
            }
            changed=false;moved=false;snapX=snapY=span=0;
            startX=lastX=x;startY=lastY=y;
            if(dragging==null&&selected==null)return false;
            if(dragging!=null)base=original=new Matrix(dragging.transform);
            if(gesture==Gesture.ROTATE){
                initialAngle=angleAt(x,y);
                float[] v={1,0};original.mapVectors(v);
                axis=(float)Math.toDegrees(Math.atan2(v[1],v[0]));
            }else if(gesture==Gesture.SELECT&&dragging!=null)postDelayed(activate,600);
            return selected!=null;
        }
        if(dragging==null&&selected==null)return false;
        if(gesture==Gesture.SELECT&&selected==null){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||e.getPointerCount()>1||
                    Math.hypot(x-startX,y-startY)>ViewConfiguration.get(getContext()).getScaledTouchSlop()){
                removeCallbacks(activate);dragging=null;
            }
            return false;
        }
        if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_UP){
            removeCallbacks(activate);
            Scene.Item item=dragging;dragging=null;
            if(changed){
                if(action==MotionEvent.ACTION_CANCEL)preview(item,original);
                else host.persistTransform(item,original);
            }else if(action==MotionEvent.ACTION_UP&&!moved&&item==null)select(null);
            gesture=null;invalidate();return true;
        }
        int slop=ViewConfiguration.get(getContext()).getScaledTouchSlop();
        moved|=e.getPointerCount()>1||Math.hypot(x-startX,y-startY)>slop;
        if(moved)removeCallbacks(activate);
        if(action==MotionEvent.ACTION_POINTER_DOWN&&selected!=null&&e.getPointerCount()==2){
            if(dragging!=selected){dragging=selected;original=new Matrix(selected.transform);}
            gesture=Gesture.SCALE;handles();base=new Matrix(selected.transform);
            span=Math.max(1,(float)Math.hypot(e.getX(1)-x,e.getY(1)-y));
            return true;
        }
        if(gesture==Gesture.SELECT){
            if(selected==null||!moved||action!=MotionEvent.ACTION_MOVE||e.getPointerCount()!=1)return true;
            dragging=selected;
            base=original=new Matrix(selected.transform);
            gesture=Gesture.MOVE;
        }
        if(gesture==Gesture.SCALE){
            if(action==MotionEvent.ACTION_POINTER_UP){gesture=Gesture.WAIT;return true;}
            if(e.getPointerCount()!=2||action!=MotionEvent.ACTION_MOVE)return true;
            float distance=(float)Math.hypot(e.getX(1)-x,e.getY(1)-y);
            float side=base.mapRadius(Math.max(dragging.w,dragging.h))*zoom;
            if(side>0)transformAboutCenter(clamp(distance/span,Math.min(1,host.dp(24)/side),Math.max(1,100000/side)),0);
            return true;
        }
        if(gesture==Gesture.WAIT||e.getPointerCount()!=1||action!=MotionEvent.ACTION_MOVE||!moved)return true;
        if(gesture==Gesture.ROTATE){
            if(Math.hypot(x-centerX,y-centerY)<host.dp(12))return true;
            float degrees=axis+angleAt(x,y)-initialAngle,nearest=90*Math.round(degrees/90);
            if(Math.abs(degrees-nearest)<4)degrees=nearest;
            transformAboutCenter(1,degrees-axis);
            rx=x;ry=y;
        }else{
            Matrix next=new Matrix(original);
            next.postTranslate((x-startX)/zoom,(y-startY)/zoom);
            snapX=snapY=0;snap(next);
            preview(dragging,next);changed=true;
        }
        return true;
    }
    private void snap(Matrix matrix){
        RectF box=new RectF(0,0,dragging.w,dragging.h);
        matrix.mapRect(box);
        float limit=host.dp(8)/zoom,bestX=limit,bestY=limit;
        for(Scene.Item other:scene.items){
            if(other==dragging||other.alpha==0)continue;
            RectF b=other.box;
            if(box.right+limit<b.left||b.right+limit<box.left||
               box.bottom+limit<b.top||b.bottom+limit<box.top)continue;
            for(float dx:new float[]{b.left-box.right,b.right-box.left,b.left-box.left,b.right-box.right})
                if(Math.abs(dx)<bestX){snapX=dx;bestX=Math.abs(dx);}
            for(float dy:new float[]{b.top-box.bottom,b.bottom-box.top,b.top-box.top,b.bottom-box.bottom})
                if(Math.abs(dy)<bestY){snapY=dy;bestY=Math.abs(dy);}
        }
        matrix.postTranslate(snapX,snapY);
    }
    private void drawHandle(Canvas c,float x,float y){
        float r=host.dp(19);
        outline.setStyle(Paint.Style.FILL);outline.setColor(0xff5261dd);
        c.drawCircle(x,y,r,outline);
        outline.setStyle(Paint.Style.STROKE);outline.setColor(Color.WHITE);
        outline.setStrokeWidth(host.dp(2));outline.setStrokeCap(Paint.Cap.ROUND);
        c.drawCircle(x,y,r,outline);
        c.save();c.translate(x,y);
        float a=r*.52f,b=r*.22f;
        c.drawArc(-a,-a,a,a,-55,315,false,outline);
        c.drawLine(-b,-a-b,0,-a,outline);c.drawLine(-b,-a+b,0,-a,outline);
        c.restore();
    }
    void preview(Scene.Item item,Matrix matrix){
        item.transform.set(matrix);item.box.set(0,0,item.w,item.h);matrix.mapRect(item.box);invalidate();
    }
    float insertionSize(){
        return Math.min(getWidth(),Math.max(1,getHeight()-host.dp(160)))*.65f/zoom;
    }
    protected void onSizeChanged(int w,int h,int ow,int oh){
        if(w<1||h<1)return;
        boolean reset=zoom==0||Math.abs(zoom-fitScale)<1e-6;
        refreshFitScale();
        if(reset)fit();else invalidate();
    }
    void refreshFitScale(){
        if(scene.bounds.isEmpty()){fitScale=1;return;}
        fitScale=Math.min(getWidth()*.94f/scene.bounds.width(),
            Math.max(getHeight()*.6f,getHeight()-host.dp(130))/scene.bounds.height());
    }
    void fit(){refreshFitScale();cx=scene.bounds.centerX();cy=scene.bounds.centerY();zoom=fitScale;invalidate();}
    boolean manipulating(){return dragging!=null;}
    private void center(Scene.Item item,float level){
        if(!Float.isFinite(level)||level<=0)return;
        cx=item.box.centerX();cy=item.box.centerY();zoom=level;invalidate();
    }
    void zoomView(float factor){
        if(host.editBusy||manipulating()||zoom<=0)return;
        float limit=Math.max(100f,fitScale*8);
        zoom=factor>1?Math.max(zoom,Math.min(limit,zoom*factor)):
                Math.min(zoom,Math.max(fitScale*.25f,zoom*factor));
        invalidate();
    }
    void focusSelection(){
        if(selected==null||manipulating())return;
        center(selected,.5f*Math.min(getWidth()/selected.box.width(),getHeight()/selected.box.height()));
    }
    void focus(float x,float y){
        if(zoom<=0)return;
        Scene.Item target=hit(x,y);
        if(target!=null&&target.note==null&&!target.annotation){center(target,getWidth()/target.box.width());return;}
        x=cx+(x-getWidth()/2f)/zoom;y=cy+(y-getHeight()/2f)/zoom;
        double nearest=Double.MAX_VALUE;
        Scene.Item best=null;
        for(Scene.Item it:scene.items){
            if(it.note!=null||it.annotation||it.alpha==0)continue;
            double d=Math.hypot(it.box.centerX()-x,it.box.centerY()-y);
            if(d<=nearest){nearest=d;best=it;}
        }
        if(best==null){fit();return;}
        center(best,getWidth()/best.box.width());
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
        int count=scene.items.size();
        for(int index=0;index<count+(selected==null?0:1);index++){
            Scene.Item it=index==count?selected:scene.items.get(index);
            if(index<count&&it==selected)continue;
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
                if(it==selected){
                    if(t!=null&&(selectedTile==null||selectedTile.sample>t.sample))selectedTile=t;
                    t=selectedTile;
                }
                if(it!=selected && t!=null && t.sample*4<=sample && cache.size()>budget*.63){
                    cache.remove(it.image);t=null;
                }
                if(t!=null){
                    paint.setAlpha(it.alpha);
                    c.drawBitmap(t.bitmap,null,local,paint);
                }else if(!hasPreview){
                    paint.setColor(failed.contains(it.image)?0xff713b42:0xff303236);
                    c.drawRect(local,paint);
                }
                if(!host.editBusy&&!pending&&(t==null||t.sample>sample)&&!failed.contains(it.image)){
                    double distance=it==selected?-1:Math.hypot(cx-it.box.centerX(),cy-it.box.centerY());
                    if(distance<best){next=it;nextSample=sample;best=distance;}
                }
            }
            c.restore();
        }
        if(selected!=null&&host.editing){
            float[] corners={0,0,selected.w,0,selected.w,selected.h,0,selected.h};
            selected.transform.mapPoints(corners);
            Path frame=new Path();frame.moveTo(corners[0],corners[1]);
            for(int i=2;i<8;i+=2)frame.lineTo(corners[i],corners[i+1]);
            frame.close();
            outline.setColor(0xffaebaff);outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeWidth(host.dp(2)/zoom);c.drawPath(frame,outline);
        }
        c.restore();
        if(selected!=null&&host.editing){
            if(dragging==null||gesture!=Gesture.ROTATE)handles();
            drawHandle(c,rx,ry);
        }
        if(next!=null)request(next,nextSample);
    }
    void dispose(){
        removeCallbacks(activate);selectedTile=null;closed=true;cache.evictAll();
        worker.execute(scene::close);worker.shutdown();
    }
}
