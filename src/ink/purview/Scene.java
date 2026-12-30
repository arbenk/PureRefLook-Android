package ink.purview;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.text.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import java.util.regex.*;

final class Scene implements Closeable {
    static final class Item {
        final Matrix transform=new Matrix();
        final RectF box=new RectF();
        int w,h,alpha,bg;
        long image=-1,bytes;
        String asset;
        boolean annotation;
        StaticLayout note;
    }
    final List<Item> items=new ArrayList<>();
    final RectF bounds=new RectF();
    int images,notes;
    Bitmap cover;
    Published published;
    File path;
    boolean keep;
    SQLiteDatabase db;
    interface Progress { void show(String label); }

    // A PureRef 2.1 file stores the displaced SQLite prefix at the end.
    static Scene read(InputStream in,File dir,Progress status)throws Exception{
        return prepare(in,File.createTempFile("pur-", ".db",dir),status);
    }
    static Scene prepare(InputStream in,File file,Progress status)throws Exception{
        Scene scene=new Scene();
        scene.path=file;
        try {
            try(RandomAccessFile f=new RandomAccessFile(scene.path,"rw")){
                byte[] chunk=new byte[131072];
                int n;long length=f.length(),next=4194304;
                while(in!=null&&(n=in.read(chunk))!=-1){
                    if(Thread.interrupted())throw new InterruptedIOException();
                    f.write(chunk,0,n); length+=n;
                    if(length>=next){status.show("正在读取  "+(length>>20)+" MB");next+=4194304;}
                }
                int size=(int)Math.min(length,4*1024*1024);
                byte[] tail=new byte[size];
                f.seek(length-size); f.readFully(tail);
                byte[] tag="SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
                int pos=-1;
                outer:for(int i=size-100;i>=0;i--){
                    for(int j=0;j<tag.length;j++)if(tail[i+j]!=tag[j])continue outer;
                    int page=(tail[i+16]&255)*256+(tail[i+17]&255);
                    if(page==1)page=65536;
                    if(page>=512&&(page&(page-1))==0&&(length-size+i)%page==0){pos=i;break;}
                }
                if(pos<0)throw new IOException("未识别到 PureRef 2.1 数据库");
                int prefix=size-pos;
                if(length-prefix<prefix)throw new IOException("文件不完整");
                f.seek(0); f.write(tail,pos,prefix); f.setLength(length-prefix);
            }
            status.show("正在读取地图布局");
            scene.loadDatabase();
            return scene;
        }catch(Exception|OutOfMemoryError ex){scene.close();throw ex;}
    }
    static Scene cached(File file)throws Exception{
        Scene scene=new Scene();scene.path=file;scene.keep=true;
        try{scene.loadDatabase();return scene;}
        catch(Exception|OutOfMemoryError ex){scene.close();throw ex;}
    }
    private void loadDatabase()throws IOException{
            db=SQLiteDatabase.openDatabase(path.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS,(bad)->{});
            load();
    }
    public void close(){
        if(db!=null)db.close();
        if(path!=null&&!keep)path.delete();
    }
    static ByteBuffer bytes(Cursor c,int col){
        byte[] raw=c.getBlob(col);
        // Qt stores serialized variants as Latin-1 characters within UTF-8 TEXT.
        return ByteBuffer.wrap(new String(raw,StandardCharsets.UTF_8).getBytes(StandardCharsets.ISO_8859_1));
    }
    static float num(ByteBuffer b,int offset){
        float x=(float)b.getDouble(offset);
        if(!Float.isFinite(x))throw new IllegalArgumentException("布局数据无效");
        return x;
    }
    static Matrix matrix(Cursor c,int col){
        ByteBuffer b=bytes(c,col);
        Matrix m=new Matrix();
        float[] v=new float[9];
        for(int i=0;i<9;i++)v[(i%3)*3+i/3]=num(b,5+i*8);
        m.setValues(v);
        return m;
    }
    Cursor query(String sql){return db.rawQuery(sql,null);}
    void load()throws IOException{
        try(Cursor c=query("select (select count(*) from items_groups)+(select count(*) from items_drawings)")){
            c.moveToFirst(); if(c.getInt(0)!=0)throw new IOException("此版本暂不支持分组或手绘图层");
        }
        try(Cursor c=query("select thumbnail from metadata limit 1")){
            if(c.moveToFirst()&&!c.isNull(0)){
                byte[] data=c.getBlob(0);cover=BitmapFactory.decodeByteArray(data,0,data.length);
            }
        }
        String sql="select cast(t.transform as blob),t.opacity,i.id,i.width,i.height,length(i.data),"+
          "cast(a.image_transform as blob),cast(a.image_bounds as blob),n.text,cast(n.fixed_size as blob),n.background_color "+
          "from items t left join items_images a on t.id=a.id left join images i on a.image=i.id "+
          "left join items_notes n on t.id=n.id order by t.z,t.id";
        try(Cursor c=query(sql)){
            while(c.moveToNext()){
                if(Thread.interrupted())throw new InterruptedIOException();
                Item it=new Item();
                it.alpha=Math.max(0,Math.min(255,Math.round(c.getFloat(1)*255)));
                Matrix world=matrix(c,0);
                if(!c.isNull(2)){
                    it.image=c.getLong(2); it.w=c.getInt(3);it.h=c.getInt(4);it.bytes=c.getLong(5);
                    if(it.bytes<=0)throw new IOException("存在未嵌入的图片，请在电脑端先嵌入原图");
                    if(it.w<1||it.h<1||it.w>100000||it.h>100000)throw new IOException("图片尺寸不支持");
                    ByteBuffer shape=bytes(c,7);
                    if(shape.limit()!=134)throw new IOException("暂不支持非矩形裁剪");
                    for(int j=0;j<5;j++){
                        if(Math.abs(Math.abs(num(shape,30+j*20))-it.w*.5f)>.01f||
                           Math.abs(Math.abs(num(shape,38+j*20))-it.h*.5f)>.01f)
                            throw new IOException("暂不支持裁剪图片");
                    }
                    it.transform.setConcat(world,matrix(c,6));images++;
                }else if(!c.isNull(8)){
                    layoutNote(it,c.getString(8),bytes(c,9),c.getString(10));
                    it.transform.set(world);it.transform.preTranslate(-it.w*.5f,-it.h*.5f);notes++;
                }else throw new IOException("遇到不支持的图层类型");
                it.box.set(0,0,it.w,it.h);it.transform.mapRect(it.box);
                if(!it.box.isEmpty()){bounds.union(it.box);items.add(it);}
            }
        }
        if(items.isEmpty())throw new IOException("画布中没有可见内容");
    }
    static void layoutNote(Item it,String html,ByteBuffer fixed,String bg){
        TextPaint paint=new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xffeeeeee);paint.setTextSize(22);
        Matcher m=Pattern.compile("font-size:\\s*(\\d+)px").matcher(html);
        while(m.find())paint.setTextSize(Math.max(12,Math.min(120,Integer.parseInt(m.group(1)))));
        String body=html.replaceFirst("(?is)^.*?<body[^>]*>","").replaceAll("(?is)<img[^>]*>","");
        CharSequence text=Html.fromHtml(body,Html.FROM_HTML_MODE_COMPACT);
        int max=(int)num(fixed,5);
        int width=Math.max(1,Math.min(8192,max>0?max-16:(int)Math.ceil(Layout.getDesiredWidth(text,paint))+2));
        it.note=StaticLayout.Builder.obtain(text,0,text.length(),paint,width).setIncludePad(false).build();
        it.w=width+16;it.h=Math.max(it.note.getHeight()+16,(int)num(fixed,13));
        it.bg=0xe0101010;
        if(bg!=null&&!bg.isEmpty())try{it.bg=Color.parseColor(bg);}catch(IllegalArgumentException ignored){}
    }
    // Slice large SQLite BLOBs so each cursor window stays small.
    Bitmap decode(Item it,int sample)throws IOException{
        if(published!=null)return published.decode(it,sample);
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inSampleSize=sample;
        try(InputStream stream=new InputStream(){
            long pos;
            byte[] chunk;
            int index;
            public int read()throws IOException{
                if(!ready())return -1;
                pos++;return chunk[index++]&255;
            }
            boolean ready()throws IOException{
                if(pos>=it.bytes)return false;
                if(chunk==null||index>=chunk.length){
                    try(Cursor c=query("select substr(data,"+(pos+1)+",262144) from images where id="+it.image)){
                        if(!c.moveToFirst())throw new IOException();
                        chunk=c.getBlob(0); index=0;
                        if(chunk.length==0)throw new IOException();
                    }
                }
                return true;
            }
            public int read(byte[] b,int off,int len)throws IOException{
                if(len==0)return 0;
                if(!ready())return -1;
                int count=Math.min(len,chunk.length-index);
                System.arraycopy(chunk,index,b,off,count);
                index+=count;pos+=count;return count;
            }
        }){return BitmapFactory.decodeStream(stream,null,opts);}
    }
}
