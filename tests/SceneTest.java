package ink.purview;

import org.junit.Test;
import org.robolectric.Robolectric;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.io.*;
import java.util.*;
import android.graphics.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SceneTest {
 @Test public void invalidFile() throws Exception {
    File dir=RuntimeEnvironment.getApplication().getCacheDir();
    try{
        Scene.read(new ByteArrayInputStream(new byte[1024]),dir,msg->{});
        fail("Invalid input was accepted");
    }catch(IOException expected){assertNotNull(expected.getMessage());}
 }
 @Test public void readBoard() throws Exception {
    File dir=RuntimeEnvironment.getApplication().getCacheDir();
    try(InputStream in=new FileInputStream(System.getProperty("sample"));
        Scene s=Scene.read(in,dir,System.out::println)){
        assertEquals(411,s.items.size());
        assertEquals(316,s.images);
        assertEquals(95,s.notes);
        HashSet<Long> ids=new HashSet<>();
        int index=0;
        try(PrintWriter out=new PrintWriter("build/positions.txt")){
            for(Scene.Item i:s.items){
                if(i.note==null){
                    out.println(index+" "+i.box.left+" "+i.box.top+" "+i.box.width()+" "+i.box.height());
                    if(ids.add(i.image)){
                        Bitmap b=s.decode(i,1);
                        assertNotNull(b);
                        assertEquals(i.w,b.getWidth());
                        assertEquals(i.h,b.getHeight());
                        b.recycle();
                    }
                }
                index++;
            }
        }
        assertEquals(314,ids.size());
        Main host=Robolectric.buildActivity(Main.class).create().start().resume().get();
        host.showBoard(s);
        android.view.ViewGroup frame=(android.view.ViewGroup)((android.view.ViewGroup)host.findViewById(android.R.id.content)).getChildAt(0);
        Board view=(Board)frame.getChildAt(0);
        view.layout(0,0,1080,1920);
        assertTrue(view.zoom>0);
        float scale=view.zoom;
        Scene.Item nearest=null;
        double dist=Double.MAX_VALUE;
        for(Scene.Item i:s.items)if(i.note==null){
            double d=Math.hypot(view.cx-i.box.centerX(),view.cy-i.box.centerY());
            if(d<=dist){dist=d;nearest=i;}
        }
        view.focus(540,960);
        assertEquals(1080f,nearest.box.width()*view.zoom,.01f);
        assertEquals(nearest.box.centerX(),view.cx,.01f);
        view.fit();assertEquals(scale,view.zoom,.0001f);
        host.toggle();
        assertEquals(android.view.View.GONE,frame.getChildAt(1).getVisibility());
        host.toggle();
        assertEquals(android.view.View.VISIBLE,frame.getChildAt(1).getVisibility());
        view.layout(0,0,1920,1080);view.focus(960,540);
        assertEquals(1920f,nearest.box.width()*view.zoom,.01f);
        frame.getChildAt(1).performClick();
        view.worker.awaitTermination(2,java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(frame.getChildAt(0) instanceof Board);
        System.out.println("Decoded "+ids.size()+" images; "+s.bounds);
    }
 }
}
