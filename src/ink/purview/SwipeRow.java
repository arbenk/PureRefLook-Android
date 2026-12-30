package ink.purview;

import android.view.*;
import android.widget.*;
import android.graphics.Color;

final class SwipeRow extends FrameLayout {
    private final View card;
    private final TextView minus;
    private final int width,slop;
    private float x,y,origin;
    private boolean dragging;
    SwipeRow(Main m,View card,Runnable remove){
        super(m);
        this.card=card;width=m.dp(68);slop=ViewConfiguration.get(m).getScaledTouchSlop();
        minus=m.text("−",30,Color.WHITE,true);
        minus.setGravity(Gravity.CENTER);minus.setContentDescription("移除此项");
        minus.setBackground(m.bg(0xffd73d4c,16));minus.setOnClickListener(v->remove.run());
        minus.setVisibility(INVISIBLE);
        addView(minus,new LayoutParams(width,-1,Gravity.RIGHT));
        addView(card,new LayoutParams(-1,-2));
        card.setOnLongClickListener(v->{slide(true);return true;});
    }
    void slide(boolean show){
        minus.setVisibility(VISIBLE);
        card.animate().translationX(show?-width:0).setDuration(150).withEndAction(()->{
            if(!show)minus.setVisibility(INVISIBLE);
        }).start();
    }
    public boolean onInterceptTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                card.animate().cancel();x=e.getX();y=e.getY();origin=card.getTranslationX();dragging=false;
                break;
            case MotionEvent.ACTION_MOVE:
                float dx=Math.abs(e.getX()-x);
                if(dx>slop&&dx>Math.abs(e.getY()-y)){
                    dragging=true;getParent().requestDisallowInterceptTouchEvent(true);return true;
                }
                break;
            case MotionEvent.ACTION_UP:
                if(origin<0&&x<getWidth()+origin){slide(false);return true;}
        }
        return false;
    }
    public boolean onTouchEvent(MotionEvent e){
        if(!dragging)return true;
        float offset=Math.max(-width,Math.min(0,origin+e.getX()-x));
        minus.setVisibility(VISIBLE);card.setTranslationX(offset);
        if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){
            slide(offset<-width*.4f);dragging=false;
        }
        return true;
    }
}
