package ink.purview;

import android.graphics.*;
import android.view.View;

final class DownloadRing extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int percent=-1;
    DownloadRing(Main host){
        super(host);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
    }
    private boolean paused;
    void update(long done,long total,boolean paused){
        int value=(int)Math.min(100,100d*done/Math.max(1,total));
        if(value==percent&&this.paused==paused)return;
        this.paused=paused;
        percent=value;
        setContentDescription("下载进度 "+percent+"%"+(paused?"，点击继续":"，点击暂停"));
        invalidate();
    }
    @Override protected void onDraw(Canvas canvas){
        float s=getWidth(),c=s/2,p=s*.065f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(p);
        paint.setColor(0xffe3e7f5);
        canvas.drawCircle(c,c,c-p,paint);
        paint.setColor(0xff5664df);
        canvas.drawArc(p,p,s-p,s-p,-90,percent*3.6f,false,paint);
        if(!paused){
            float angle=(android.os.SystemClock.uptimeMillis()%1200)*.3f;
            canvas.drawArc(p,p,s-p,s-p,angle,28,false,paint);
            postInvalidateOnAnimation();
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(s*.245f);
        canvas.drawText(paused?"▶":percent+"%",c,c-(paint.ascent()+paint.descent())/2,paint);
    }
}
