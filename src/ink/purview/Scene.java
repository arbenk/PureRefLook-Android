package ink.purview;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.text.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

final class Scene implements Closeable {
    static final class Item {
        long id=-1;
        final Matrix transform=new Matrix();
        final Matrix world=new Matrix();
        final Matrix local=new Matrix();
        final RectF box=new RectF();
        int w,h,alpha,bg=0xe0101010;
        long image=-1,bytes,offset;
        double z;int fg=Color.WHITE;String name="";
        String asset;
        String html;
        float fixedWidth,fixedHeight;
        boolean annotation;
        StaticLayout note;
    }
    final List<Item> items=new java.util.concurrent.CopyOnWriteArrayList<>();
    final RectF bounds=new RectF();
    int images,notes;
    Bitmap cover;
    Published published;
    File path;
    boolean legacy;
    private final PurPackage container=new PurPackage();
    // One entry per completed edit. Keep references, not copies of embedded images.
    private interface Edit {Item apply(boolean forward);}
    private final Deque<Edit> past=new ArrayDeque<>(),future=new ArrayDeque<>();
    SQLiteDatabase db;
    interface Progress { void show(String label); }

    // A PureRef 2.1 file may store the SQLite database after a displaced prefix.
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
                if(Legacy.matches(f)){Legacy.load(scene,f);return scene;}
                scene.container.unpack(f);
            }
            status.show("正在读取地图布局");
            scene.loadDatabase();
            return scene;
        }catch(Exception|OutOfMemoryError ex){scene.close();throw ex;}
    }
    static Scene cached(File file,File dir)throws Exception{
        try(InputStream input=new FileInputStream(file)){return read(input,dir,label->{});}
    }
    private void loadDatabase()throws IOException{
            openReadOnly();
            load();
    }
    public synchronized void close(){
        if(db!=null){db.close();db=null;}
        if(path!=null)path.delete();
    }
    private static String variant(byte[] raw){
        // PureRef stores Qt serialized byte strings as UTF-8 text containing
        // Latin-1 characters. Reversing that conversion preserves every byte.
        return new String(raw,StandardCharsets.ISO_8859_1);
    }
    private static byte[] matrixBytes(float scale,float tx,float ty){
        byte[] raw=new byte[77];raw[3]=0x50;
        double[] values={scale,0,0,0,scale,0,tx,ty,1};
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        b.position(5);for(double value:values)b.putDouble(value);
        return raw;
    }
    private static byte[] matrixBytes(Matrix matrix){
        byte[] raw=new byte[77];raw[3]=0x50;
        float[] values=new float[9];matrix.getValues(values);
        double[] serialized={values[0],values[3],values[6],values[1],values[4],values[7],values[2],values[5],values[8]};
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        b.position(5);for(double value:serialized)b.putDouble(value);
        return raw;
    }
    private static byte[] fixedSizeBytes(float width,float height){
        byte[] raw=new byte[21];raw[3]=0x16;
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        b.position(5);b.putDouble(width);b.putDouble(height);
        return raw;
    }
    private byte[] imageBoundsBytes(int width,int height){
        byte[] raw=null;
        try(Cursor c=query("select cast(image_bounds as blob) from items_images where image_bounds is not null limit 1")){
            if(c.moveToFirst()&&!c.isNull(0)){
                byte[] stored=c.getBlob(0);
                raw=new String(stored,StandardCharsets.UTF_8).getBytes(StandardCharsets.ISO_8859_1);
                if(raw.length!=134)raw=null;
            }
        }
        if(raw==null){
            raw=new byte[134];
            byte[] header={0,0,4,0,0,0,0,0,13,81,80,97,105,110,116,101,114,80,97,116,104,0,0,0,0,5,0,0,0,0};
            System.arraycopy(header,0,raw,0,header.length);
            for(int j=0;j<5;j++)ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN).putInt(46+j*20,j==4?0:1);
        }
        double halfW=width*.5,halfH=height*.5;
        double[] xs={-halfW,halfW,halfW,-halfW,-halfW};
        double[] ys={-halfH,-halfH,halfH,halfH,-halfH};
        ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        for(int j=0;j<5;j++){b.position(30+j*20);b.putDouble(xs[j]);b.putDouble(ys[j]);}
        return raw;
    }
    private static String md5(byte[] data)throws Exception{
        byte[] digest=MessageDigest.getInstance("MD5").digest(data);
        StringBuilder result=new StringBuilder(32);
        for(byte value:digest)result.append(String.format(Locale.ROOT,"%02x",value&255));
        return result.toString();
    }
    private static String imageFormat(BitmapFactory.Options options,String name){
        String mime=options.outMimeType;
        if(mime!=null){
            if(mime.equalsIgnoreCase("image/jpeg"))return "JPG";
            if(mime.equalsIgnoreCase("image/png"))return "PNG";
            if(mime.equalsIgnoreCase("image/webp"))return "WEBP";
            if(mime.equalsIgnoreCase("image/gif"))return "GIF";
            if(mime.equalsIgnoreCase("image/bmp"))return "BMP";
        }
        int dot=name==null?-1:name.lastIndexOf('.');
        return dot>0?name.substring(dot+1).toUpperCase(Locale.ROOT):"PNG";
    }
    private void writable()throws IOException{
        if(db!=null&&!db.isReadOnly())return;
        if(db!=null){db.close();db=null;}
        try{db=SQLiteDatabase.openDatabase(path.getAbsolutePath(),null,SQLiteDatabase.OPEN_READWRITE|SQLiteDatabase.NO_LOCALIZED_COLLATORS,(bad)->{});}
        catch(RuntimeException ex){openReadOnly();throw new IOException("无法进入编辑模式",ex);}
    }
    private static ContentValues itemValues(long parent,String name,String transform,double z){
        ContentValues values=new ContentValues();
        values.put("parent",parent);values.put("name",name);values.put("transform",transform);
        values.put("z",z);values.put("opacity",1.0);values.put("locked",0);values.put("comment",0);
        return values;
    }
    synchronized Item addImage(byte[] data,String name,float centerX,float centerY,float maxSide)throws Exception{
        if(data==null||data.length==0)throw new IOException("图片为空");
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,options);
        int width=options.outWidth,height=options.outHeight;
        if(width<1||height<1||width>100000||height>100000)throw new IOException("图片尺寸不支持");
        float scale=Math.min(1f,maxSide/Math.max(width,height));
        String safeName=name==null||name.isEmpty()?"手机图片":name;
        long itemId,imageId,offset=0;
        if(legacy){
            try(RandomAccessFile tmp=new RandomAccessFile(path,"rw")){
                offset=tmp.length();tmp.seek(offset);tmp.write(data);
            }
            itemId=items.size();imageId=offset;
        }else{
            writable();
            double z=1;
            db.beginTransaction();
            try{
                try(Cursor c=query("select coalesce(max(z),0) from items")){c.moveToFirst();z=c.getDouble(0)+1;}
                ContentValues item=itemValues(-1,safeName,variant(matrixBytes(1,centerX,centerY)),z);
                itemId=db.insertOrThrow("items",null,item);
                ContentValues image=new ContentValues();
                image.put("source_type",1);image.put("origin",safeName);image.put("source",safeName);
                image.put("format",imageFormat(options,safeName));image.put("checksum",md5(data));
                image.put("data",data);image.put("width",width);image.put("height",height);
                imageId=db.insertOrThrow("images",null,image);
                ContentValues layer=new ContentValues();layer.put("id",itemId);layer.put("image",imageId);
                layer.put("playback_speed",1.0);layer.put("playback_state",0);layer.put("playback_frame",0);layer.put("flags",1);
                layer.put("image_transform",variant(matrixBytes(scale,-width*scale*.5f,-height*scale*.5f)));
                layer.put("image_bounds",variant(imageBoundsBytes(width,height)));
                db.insertOrThrow("items_images",null,layer);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        Matrix world=new Matrix();world.setTranslate(centerX,centerY);
        Matrix local=new Matrix();local.setValues(new float[]{scale,0,-width*scale*.5f,0,scale,-height*scale*.5f,0,0,1});
        Item it=new Item();it.id=itemId;it.name=safeName;it.offset=offset;it.image=imageId;it.w=width;it.h=height;it.bytes=data.length;it.alpha=255;
        it.world.set(world);it.local.set(local);it.transform.setConcat(world,local);
        it.box.set(0,0,width,height);it.transform.mapRect(it.box);
        insert(it);
        return it;
    }
    Item addNote(String text,float centerX,float centerY,float maxWidth)throws Exception{
        return addNote(text,centerX,centerY,maxWidth,1);
    }
    synchronized Item addNote(String text,float centerX,float centerY,float maxWidth,float scale)throws Exception{
        String html=noteHtml(text);
        float width=0;
        Item preview=new Item();preview.bg=0xd9101010;
        plainNote(preview,text,Math.max(20,maxWidth-16));
        long itemId=items.size();
        if(!legacy){
            writable();
            double z=1;
            db.beginTransaction();
            try{
                try(Cursor c=query("select coalesce(max(z),0) from items")){c.moveToFirst();z=c.getDouble(0)+1;}
                ContentValues item=itemValues(-1,"文字",variant(matrixBytes(1,centerX,centerY)),z);
                itemId=db.insertOrThrow("items",null,item);
                ContentValues note=new ContentValues();note.put("id",itemId);note.put("text_color","#ffffffff");
                note.put("fixed_size",variant(fixedSizeBytes(width,0)));note.put("background_color","#d9101010");
                note.put("text",html);note.put("style",0);db.insertOrThrow("items_notes",null,note);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        Matrix world=new Matrix();world.setTranslate(centerX,centerY);
        world.preScale(scale,scale);
        preview.id=itemId;preview.html=html;preview.world.set(world);preview.local.setTranslate(-preview.w*.5f,-preview.h*.5f);
        preview.transform.setConcat(preview.world,preview.local);
        preview.box.set(0,0,preview.w,preview.h);preview.transform.mapRect(preview.box);
        preview.alpha=255;insert(preview);
        return preview;
    }
    boolean editable(){return path!=null;}
    private void commit(Edit edit){
        edit.apply(true);past.push(edit);future.clear();recalculateBounds();
    }
    private Item membership(Item item,int index,boolean present){
        if(present)items.add(index,item);else items.remove(index);
        int delta=present?1:-1;
        if(item.note==null)images+=delta;else notes+=delta;
        return present?item:null;
    }
    private void insert(Item item){
        int index=items.size();
        commit(forward->membership(item,index,forward));
    }
    void delete(Item item){
        int index=items.indexOf(item);
        if(index>=0)commit(forward->membership(item,index,!forward));
    }
    Item step(boolean forward){
        Deque<Edit> from=forward?future:past,to=forward?past:future;
        if(from.isEmpty())return null;
        Edit edit=from.pop();
        Item restored=edit.apply(forward);
        to.push(edit);recalculateBounds();
        return restored;
    }
    void markSaved(){past.clear();future.clear();}
    boolean dirty(){return !past.isEmpty();}
    boolean canRedo(){return !future.isEmpty();}
    synchronized void writePur(File output)throws IOException{
        Legacy.save(this,output);
    }
    private void openReadOnly(){
        if(db==null)db=SQLiteDatabase.openDatabase(path.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS,(bad)->{});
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
        String sql="select t.id,cast(t.transform as blob),t.opacity,i.id,i.width,i.height,length(i.data),"+
          "cast(a.image_transform as blob),cast(a.image_bounds as blob),n.text,cast(n.fixed_size as blob),n.background_color,t.name,n.text_color "+
          "from items t left join items_images a on t.id=a.id left join images i on a.image=i.id "+
          "left join items_notes n on t.id=n.id order by t.z,t.id";
        try(Cursor c=query(sql)){
            while(c.moveToNext()){
                if(Thread.interrupted())throw new InterruptedIOException();
                Item it=new Item();
                it.id=c.getLong(0);it.name=c.isNull(12)?"":c.getString(12);
                if(!c.isNull(13))try{it.fg=Color.parseColor(c.getString(13));}catch(IllegalArgumentException ignored){}
                it.alpha=Math.max(0,Math.min(255,Math.round(c.getFloat(2)*255)));
                Matrix world=matrix(c,1);it.world.set(world);
                if(!c.isNull(3)){
                    it.image=c.getLong(3); it.w=c.getInt(4);it.h=c.getInt(5);it.bytes=c.getLong(6);
                    if(it.bytes<=0)throw new IOException("存在未嵌入的图片，请在电脑端先嵌入原图");
                    if(it.w<1||it.h<1||it.w>100000||it.h>100000)throw new IOException("图片尺寸不支持");
                    ByteBuffer shape=bytes(c,8);
                    if(shape.limit()!=134)throw new IOException("暂不支持非矩形裁剪");
                    for(int j=0;j<5;j++){
                        if(Math.abs(Math.abs(num(shape,30+j*20))-it.w*.5f)>.01f||
                           Math.abs(Math.abs(num(shape,38+j*20))-it.h*.5f)>.01f)
                            throw new IOException("暂不支持裁剪图片");
                    }
                    it.local.set(matrix(c,7));
                    it.transform.setConcat(world,it.local);images++;
                }else if(!c.isNull(9)){
                    ByteBuffer fixed=bytes(c,10);
                    it.fixedWidth=num(fixed,5);it.fixedHeight=num(fixed,13);
                    it.html=c.getString(9);
                    layoutNote(it,it.html,fixed,c.getString(11));
                    it.local.setTranslate(-it.w*.5f,-it.h*.5f);
                    it.transform.setConcat(it.world,it.local);notes++;
                }else throw new IOException("遇到不支持的图层类型");
                it.box.set(0,0,it.w,it.h);it.transform.mapRect(it.box);
                if(!it.box.isEmpty()){bounds.union(it.box);items.add(it);}
            }
        }
        if(items.isEmpty())throw new IOException("画布中没有可见内容");
    }
    // A 1.10 note is plain text rendered by PureRef at 12 px. Convert Qt rich
    // text once on import, using the layer scale for the original font size.
    static void layoutNote(Item it,String html,ByteBuffer fixed,String bg){
        int size=22;
        Matcher font=Pattern.compile("font-size:\\s*(\\d+)px").matcher(html);
        while(font.find())size=Math.max(6,Math.min(512,Integer.parseInt(font.group(1))));
        Matcher color=Pattern.compile("(?i)(?:^|[;\\s\"])color:\\s*(#[0-9a-f]{6})\\b").matcher(html);
        if(color.find())it.fg=Color.parseColor(color.group(1));
        if(bg!=null&&!bg.isEmpty())try{it.bg=Color.parseColor(bg);}catch(IllegalArgumentException ignored){}
        String body=html.replaceFirst("(?is)^.*?<body[^>]*>","")
            .replaceAll("(?is)<(style|script)\\b[^>]*>.*?</\\1>","")
            .replaceAll("(?is)<img\\b[^>]*>","")
            .replaceAll("(?is)</p>\\s*<p\\b[^>]*>","<br>")
            .replaceAll("(?is)</td>\\s*<td\\b[^>]*>","<br>");
        String text=Html.fromHtml(body,Html.FROM_HTML_MODE_COMPACT).toString().replaceFirst("\\n+$","");
        float factor=size/12f;
        it.world.preScale(factor,factor);
        float width=num(fixed,5);
        plainNote(it,text,width>16?(width-16)/factor:0);
    }
    static void plainNote(Item it,String text,float limit){
        TextPaint paint=new TextPaint(Paint.ANTI_ALIAS_FLAG|Paint.SUBPIXEL_TEXT_FLAG);
        paint.setColor(it.fg);paint.setTextSize(12);
        int natural=(int)Math.ceil(Layout.getDesiredWidth(text,paint))+1;
        int width=Math.max(1,Math.min(8192,limit>0?Math.min(natural,(int)limit):natural));
        StaticLayout layout=StaticLayout.Builder.obtain(text,0,text.length(),paint,width)
            .setIncludePad(false).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build();
        if(limit>0&&layout.getLineCount()>1){
            StringBuilder lines=new StringBuilder(text);
            for(int i=layout.getLineCount()-1;i>0;i--){
                int start=layout.getLineStart(i);
                if(start>0&&text.charAt(start-1)!='\n')lines.insert(start,'\n');
            }
            plainNote(it,lines.toString(),0);return;
        }
        it.note=layout;it.w=width+16;it.h=layout.getHeight()+16;
    }
    static void readOldNote(Item it,String value){
        if(value.startsWith("<!DOCTYPE HTML")||value.startsWith("<html><body><p>")){
            layoutNote(it,value,ByteBuffer.allocate(21),null);
        }else plainNote(it,value,0);
    }
    private void recalculateBounds(){
        bounds.setEmpty();
        for(Item item:items)if(item.alpha>0&&!item.box.isEmpty())bounds.union(item.box);
    }
    synchronized void updateTransform(Item item,Matrix combined)throws IOException{
        if(item==null||item.id<0)throw new IOException("图层无法保存");
        Matrix inverse=new Matrix();
        if(!item.local.invert(inverse))throw new IOException("图层变换无效");
        Matrix world=new Matrix();world.setConcat(combined,inverse);
        Matrix previous=new Matrix(item.world);
        commit(forward->{
            item.world.set(forward?world:previous);
            restoreGeometry(item);
            return item;
        });
    }
    private static String noteHtml(String text){
        String body=text==null?"":text;
        return "<html><body><p>"+TextUtils.htmlEncode(body).replace("\n","<br>")+"</p></body></html>";
    }
    void updateNote(Item item,String text)throws IOException{updateNote(item,text,220);}
    synchronized void updateNote(Item item,String text,float maxWidth)throws IOException{
        if(item==null||item.id<0||item.note==null)throw new IOException("文字图层无法保存");
        String html=noteHtml(text);
        Item preview=new Item();preview.fg=item.fg;
        plainNote(preview,text,Math.max(20,maxWidth-16));
        String oldHtml=item.html;StaticLayout oldNote=item.note;
        int w=item.w,h=item.h;
        Matrix oldLocal=new Matrix(item.local);
        preview.local.setTranslate(-preview.w*.5f,-preview.h*.5f);
        commit(forward->{
            item.html=forward?html:oldHtml;item.note=forward?preview.note:oldNote;
            item.w=forward?preview.w:w;item.h=forward?preview.h:h;
            item.local.set(forward?preview.local:oldLocal);
            restoreGeometry(item);
            return item;
        });
    }
    private static void restoreGeometry(Item item){
        item.transform.setConcat(item.world,item.local);
        item.box.set(0,0,item.w,item.h);item.transform.mapRect(item.box);
    }
    // Slice large SQLite BLOBs so each cursor window stays small.
    // Render a small overview when the file has no embedded thumbnail.
    Bitmap saveCover(File dest,boolean refresh){
        try{
            if(refresh||cover==null){
                if(bounds.isEmpty()){dest.delete();return null;}
                Bitmap bitmap=Bitmap.createBitmap(336,272,Bitmap.Config.ARGB_8888);
                Canvas canvas=new Canvas(bitmap);
                canvas.drawColor(0xff1c1c1c);
                Matrix fit=new Matrix();
                fit.setRectToRect(bounds,new RectF(6,6,330,266),Matrix.ScaleToFit.CENTER);
                canvas.concat(fit);
                Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
                for(Item it:items){
                    if(it.alpha<=0||it.box.isEmpty())continue;
                    canvas.save();
                    try{
                        canvas.concat(it.transform);
                        RectF rect=new RectF(0,0,it.w,it.h);
                        if(it.note!=null){
                            paint.setColor(it.bg);canvas.drawRect(rect,paint);
                            canvas.translate(8,8);it.note.draw(canvas);
                        }else{
                            float scale=fit.mapRadius(it.transform.mapRadius(1));
                            int sample=1;
                            while(sample<65536&&sample*scale<.5f)sample*=2;
                            Bitmap image=decode(it,sample);
                            if(image!=null){
                                paint.setAlpha(it.alpha);
                                canvas.drawBitmap(image,null,rect,paint);
                                image.recycle();
                            }
                        }
                    }catch(IOException|RuntimeException ignored){
                        // A missing layer should not hide the rest of the board.
                    }finally{canvas.restore();}
                }
                cover=bitmap;
            }
            try(FileOutputStream out=new FileOutputStream(dest)){
                cover.compress(Bitmap.CompressFormat.PNG,100,out);
            }
            return cover;
        }catch(IOException|RuntimeException|OutOfMemoryError ignored){return null;}
    }
    synchronized Bitmap decode(Item it,int sample)throws IOException{
        if(published!=null)return published.decode(it,sample);
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inSampleSize=sample;
        try(InputStream stream=imageStream(it)){return BitmapFactory.decodeStream(stream,null,opts);}
    }
    InputStream imageStream(Item it)throws IOException{
        if(legacy)return new InputStream(){
            final RandomAccessFile file=new RandomAccessFile(path,"r");
            long left=it.bytes;
            {file.seek(it.offset);}
            public int read()throws IOException{
                if(left<=0)return -1;left--;return file.read();
            }
            public int read(byte[] b,int off,int len)throws IOException{
                if(len==0)return 0;if(left<=0)return -1;
                int n=file.read(b,off,(int)Math.min(len,left));if(n<0)throw new EOFException();left-=n;return n;
            }
            public void close()throws IOException{file.close();}
        };
        return new InputStream(){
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
        };
    }
}
