package ink.purview;

import android.view.*;
import android.widget.*;
import android.content.res.ColorStateList;

final class PullRefresh extends FrameLayout {
    private final Main host;
    private final ScrollView list;
    private final ProgressBar ring;
    private final int slop,threshold;
    private boolean candidate,pulling,refreshing;
    private float x,y;

    PullRefresh(Main m,ScrollView scroll){
        super(m);
        host=m;list=scroll;slop=ViewConfiguration.get(m).getScaledTouchSlop();
        threshold=m.dp(76);
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(list,-1,-1);
        ring=new ProgressBar(m);
        ring.setIndeterminateTintList(ColorStateList.valueOf(0xff5664df));
        ring.setContentDescription("正在刷新本地文件");
        ring.setVisibility(INVISIBLE);
        LayoutParams lp=new LayoutParams(m.dp(32),m.dp(32),Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        lp.topMargin=m.dp(12);addView(ring,lp);
    }
    public boolean onInterceptTouchEvent(MotionEvent e){
        if(refreshing)return false;
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
            candidate=host.canPull()&&!list.canScrollVertically(-1);x=e.getX();y=e.getY();
            pulling=false;
        }else if(candidate&&e.getActionMasked()==MotionEvent.ACTION_MOVE){
            float dx=Math.abs(e.getX()-x),dy=e.getY()-y;
            if(e.getPointerCount()!=1||dy< -slop||dx>slop&&dx>=Math.abs(dy)||list.canScrollVertically(-1))
                candidate=false;
            else if(dy>slop&&dy>dx*1.35f){startPull(dy);return true;}
        }
        return false;
    }
    private void startPull(float dy){
        pulling=true;
        list.animate().cancel();ring.animate().cancel();
        ring.setVisibility(VISIBLE);move(dy);
    }
    private void move(float dy){
        float fraction=Math.max(0,dy/threshold);
        list.setTranslationY(host.dp(56)*Math.min(1.35f,fraction));
        ring.setAlpha(Math.min(1,fraction));
        ring.setTranslationY(-host.dp(36)*(1-Math.min(1,fraction)));
    }
    public boolean onTouchEvent(MotionEvent e){
        if(refreshing)return true;
        int action=e.getActionMasked();
        float dy=e.getY()-y;
        if(action==MotionEvent.ACTION_MOVE&&candidate&&!pulling&&dy>slop&&dy>Math.abs(e.getX()-x)*1.35f)
            startPull(dy);
        if(!pulling)return true;
        if(action==MotionEvent.ACTION_MOVE)move(dy);
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){
            pulling=candidate=false;
            refreshing=action==MotionEvent.ACTION_UP&&dy>=threshold;
            list.animate().translationY(refreshing?host.dp(56):0).setDuration(150).start();
            if(refreshing){
                ring.setAlpha(1);ring.setTranslationY(0);
                host.sync(null);
            }else ring.animate().alpha(0).setDuration(150).withEndAction(()->ring.setVisibility(INVISIBLE)).start();
        }
        return true;
    }
}
