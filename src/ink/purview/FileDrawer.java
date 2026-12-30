package ink.purview;

import android.graphics.Color;
import android.view.*;
import android.widget.*;

// The file list lives inside this overlay. The library stays underneath.
final class FileDrawer extends FrameLayout {
    final Main host;
    final LinearLayout panel;
    final FrameLayout content;
    final TextView local,remote;
    final View shade;
    int width;
    boolean isRemote;
    FileDrawer(Main m){
        super(m);host=m;
        shade=new View(m);shade.setBackgroundColor(0x800e172e);shade.setOnClickListener(v->close());
        addView(shade,-1,-1);
        panel=m.column();panel.setBackgroundColor(0xfff3f5fc);panel.setClickable(true);
        width=Math.min(m.dp(420),(int)(m.getResources().getDisplayMetrics().widthPixels*.91f));
        addView(panel,new LayoutParams(width,-1,Gravity.LEFT));
        LinearLayout top=new LinearLayout(m);top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(m.dp(18),m.dp(8),m.dp(6),0);
        top.addView(m.text("打开文件",21,0xff192137,true),new LinearLayout.LayoutParams(0,-2,1));
        TextView exit=m.text("×",26,0xff687691,false);exit.setGravity(Gravity.CENTER);
        exit.setContentDescription("关闭");exit.setOnClickListener(v->close());
        top.addView(exit,m.dp(48),m.dp(48));panel.addView(top);
        LinearLayout modes=new LinearLayout(m);int inset=m.dp(12);
        modes.setPadding(inset,m.dp(6),inset,m.dp(8));panel.addView(modes);
        local=tab(modes,"打开本地画布",false);modes.addView(new Space(m),m.dp(6),1);
        remote=tab(modes,"打开远程",true);
        content=new FrameLayout(m);panel.addView(content,new LinearLayout.LayoutParams(-1,0,1));
    }
    TextView tab(LinearLayout modes,String label,boolean server){
        TextView t=host.text(label,15,Color.WHITE,true);t.setGravity(Gravity.CENTER);
        t.setOnClickListener(v->{if(isRemote!=server)host.selectSource(server);});
        modes.addView(t,new LinearLayout.LayoutParams(0,host.dp(46),1));return t;
    }
    void select(boolean server){
        isRemote=server;
        for(TextView t:new TextView[]{local,remote}){
            boolean active=t==(server?remote:local);
            t.setSelected(active);t.setTextColor(active?Color.WHITE:0xff374562);
            t.setBackground(host.bg(active?0xff5664df:0xffe3e8f5,13));
        }
    }
    void show(View view){content.removeAllViews();content.addView(view,-1,-1);}
    protected void onMeasure(int w,int h){
        width=Math.min(host.dp(420),(int)(MeasureSpec.getSize(w)*.91f));
        panel.getLayoutParams().width=width;super.onMeasure(w,h);
    }
    void move(float offset){
        panel.animate().cancel();shade.animate().cancel();
        panel.setTranslationX(Math.max(-width,Math.min(0,offset)));
        shade.setAlpha(1+panel.getTranslationX()/width);
    }
    void reveal(){
        panel.animate().translationX(0).setDuration(180).start();
        shade.animate().alpha(1).setDuration(180).start();
    }
    void close(){
        if(host.drawer!=this)return;
        host.drawer=null;
        host.cancelSource();
        panel.animate().translationX(-width).setDuration(160).start();
        shade.animate().alpha(0).setDuration(160).withEndAction(()->{host.root.removeView(this);host.drawerClosed();}).start();
    }
}
