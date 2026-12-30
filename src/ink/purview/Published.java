package ink.purview;

import android.graphics.*;
import org.json.*;
import java.io.*;
import java.util.*;

// Read the desktop export as data only. Never execute HTML from the server.
final class Published {
    final Remote remote;
    final String root;
    final RectF overviewBounds=new RectF();
    Bitmap overview;
    Published(Remote r,String p){remote=r;root=p;}
    static Matrix matrix(JSONArray a)throws JSONException{
        Matrix m=new Matrix();float[] v=new float[9];
        for(int i=0;i<9;i++)v[(i%3)*3+i/3]=(float)a.getDouble(i);
        m.setValues(v);return m;
    }
    Scene read()throws Exception{
        Scene scene=new Scene();
        scene.published=this;
        JSONObject layout=new JSONObject(remote.text(Remote.join(root,"layout.json"),16*1024*1024));
        JSONArray items=layout.getJSONArray("items");
        for(int i=0;i<items.length();i++){
            JSONObject obj=items.getJSONObject(i);
            Scene.Item it=new Scene.Item();
            String file=obj.getString("file");
            if(file.matches("images/[0-9]+[.](png|jpg|webp|bmp)")){
                JSONArray size=obj.getJSONArray("pixels");
                it.w=size.getInt(0);it.h=size.getInt(1);
                it.transform.setConcat(matrix(obj.getJSONArray("transform")),matrix(obj.getJSONArray("image_transform")));
                it.asset=file;
                scene.images++;
            }else if(file.matches("notes/[0-9]+[.]txt")){
                JSONArray size=obj.getJSONArray("estimated_size");
                it.w=size.getInt(0);it.h=size.getInt(1);
                it.transform.set(matrix(obj.getJSONArray("transform")));
                it.transform.preTranslate(-it.w/2f,-it.h/2f);
                it.asset=file.replace(".txt",".png");
                it.annotation=true;
                scene.notes++;
            }else throw new IOException("地图包含不支持的素材路径");
            if(it.w<1||it.h<1||it.w>100000||it.h>100000)throw new IOException("无效的素材尺寸");
            it.alpha=Math.max(0,Math.min(255,(int)Math.round(obj.optDouble("opacity",1)*255)));
            it.image=i;
            it.box.set(0,0,it.w,it.h);it.transform.mapRect(it.box);
            if(!it.box.isEmpty()){scene.bounds.union(it.box);scene.items.add(it);}
        }
        if(scene.items.isEmpty())throw new IOException("地图为空");
        JSONArray area=layout.optJSONArray("scene_rect");
        if(area!=null&&area.length()==4){
            float x=(float)area.getDouble(0),y=(float)area.getDouble(1);
            overviewBounds.set(x,y,x+(float)area.getDouble(2),y+(float)area.getDouble(3));
            if(!overviewBounds.isEmpty()){
                try(InputStream in=remote.open(Remote.join(root,"preview.png"))){
                    overview=BitmapFactory.decodeStream(in);
                }catch(IOException ignored){}
            }
        }
        return scene;
    }
    Bitmap decode(Scene.Item it,int sample)throws IOException{
        String path=(root.endsWith("/")?root:root+"/")+it.asset;
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=sample;
        synchronized(remote){
            int side=Math.max(it.w,it.h);
            if(!it.annotation&&side>256&&side/sample<=256){
                String name=it.asset.substring(7,it.asset.lastIndexOf('.'));
                try(InputStream thumb=remote.open(Remote.join(root,"small")+"/"+name+".png")){
                    BitmapFactory.Options low=new BitmapFactory.Options();
                    low.inSampleSize=Math.max(1,Integer.highestOneBit(256/Math.max(1,side/sample)));
                    Bitmap small=BitmapFactory.decodeStream(thumb,null,low);
                    if(small!=null)return small;
                }catch(IOException ignored){}
            }
            try(InputStream in=remote.open(path)){
                return BitmapFactory.decodeStream(in,null,opts);
            }
        }
    }
}
