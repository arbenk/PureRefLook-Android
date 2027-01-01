package ink.purview;

import android.graphics.*;
import java.io.*;
import java.util.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

// PureRef 1.10 interoperability, based on FyorDev/PureRef-format (MIT, see assets).
final class Legacy {
    static boolean matches(RandomAccessFile f)throws IOException{
        f.seek(0);return f.length()>=224 && f.readInt()==8 && f.readLong()==0x0031002e00310030L;
    }
    private static void string(DataOutput out,String s)throws IOException{
        byte[] b=s.getBytes(StandardCharsets.UTF_16BE);out.writeInt(b.length);out.write(b);
    }
    private static String string(RandomAccessFile f)throws IOException{
        int n=f.readInt();require(n>=0&&n<=16777216&&(n&1)==0);
        byte[] b=new byte[n];f.readFully(b);return new String(b,StandardCharsets.UTF_16BE);
    }
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("旧版画布不完整或含不支持的图层");
    }
    private static void matrix(DataOutput out,Matrix m)throws IOException{
        float[] v=new float[9];m.getValues(v);
        for(int i:new int[]{0,3,6,1,4,7,2,5,8}){require(Float.isFinite(v[i]));out.writeDouble(v[i]);}
    }
    private static Matrix matrix(RandomAccessFile f)throws IOException{
        float[] v=new float[9];
        for(int i:new int[]{0,3,6,1,4,7,2,5,8}){v[i]=(float)f.readDouble();require(Float.isFinite(v[i]));}
        Matrix m=new Matrix();m.setValues(v);return m;
    }
    private static void color(DataOutput out,int c)throws IOException{
        out.writeByte(1);
        for(int shift=24;shift>=0;shift-=8)out.writeShort(((c>>>shift)&255)*257);
        out.writeShort(0);
    }
    private static int color(RandomAccessFile f)throws IOException{
        require(f.readByte()==1);int c=0;
        for(int i=0;i<4;i++)c=(c<<8)|(f.readUnsignedShort()/257);
        f.readShort();return c;
    }
    private static String checksum(RandomAccessFile f,long start)throws IOException{
        MessageDigest md;
        try{md=MessageDigest.getInstance("MD5");}catch(Exception e){throw new IOException(e);}
        f.seek(start);byte[] buf=new byte[131072];int n;
        while((n=f.read(buf))!=-1)md.update(buf,0,n);
        StringBuilder s=new StringBuilder();
        for(byte b:md.digest())s.append(Integer.toHexString(256+(b&255)).substring(1));
        return s.toString();
    }
    static void save(Scene scene,File dest)throws IOException{
        List<Scene.Item> layers=new ArrayList<>(scene.items);
        int count=layers.size(),images=scene.images;
        require(count<=65535&&images+scene.notes==count);
        IdentityHashMap<Scene.Item,Integer> order=new IdentityHashMap<>();
        for(int i=0;i<count;i++){
            Scene.Item it=layers.get(i);order.put(it,i+1);
            if(it.alpha!=255)throw new IOException("旧格式不支持透明图层");
        }
        layers.sort(Comparator.comparingInt(it->it.note==null?0:1));
        long[] start=new long[images],end=new long[images];
        try(RandomAccessFile out=new RandomAccessFile(dest,"rw")){
            out.setLength(0);out.write(new byte[224]);out.seek(0);
            string(out,"1.10");out.writeShort(count);out.writeShort(images);
            out.seek(24);out.writeInt(12);out.seek(40);out.writeInt(64);
            out.seek(108);out.writeInt(count);
            RectF box=scene.bounds;double zoom=box.isEmpty()?1:Math.min(1,Math.min(1400./box.width(),840./box.height()));
            out.writeDouble(box.left-1000);out.writeDouble(box.top-1000);
            out.writeDouble(box.width()+2000);out.writeDouble(box.height()+2000);
            out.writeDouble(zoom);out.seek(176);out.writeDouble(zoom);
            out.seek(208);out.writeDouble(1);out.writeInt((int)(box.centerX()*zoom));out.writeInt((int)(box.centerY()*zoom));
            byte[] buf=new byte[131072];
            Map<Long,Integer> originals=new HashMap<>();
            for(int i=0;i<images;i++){
                Scene.Item it=layers.get(i);start[i]=out.getFilePointer();
                Integer first=originals.get(it.image);
                if(first!=null)out.writeInt(first);
                else try(InputStream in=scene.imageStream(it)){
                    originals.put(it.image,i);int n;
                    while((n=in.read(buf))!=-1)out.write(buf,0,n);
                    require(out.getFilePointer()-start[i]==it.bytes);
                }
                end[i]=out.getFilePointer();
            }
            for(int i=0;i<count;i++){
                Scene.Item it=layers.get(i);boolean image=i<images;
                long at=out.getFilePointer();out.writeLong(0);
                string(out,image?"GraphicsImageItem":"GraphicsTextItem");
                if(image){
                    string(out,"");string(out,it.name);out.writeDouble(1);
                    Matrix centered=new Matrix(it.transform);
                    centered.preTranslate(it.w*.5f,it.h*.5f);matrix(out,centered);
                }else{string(out,it.note.getText().toString());matrix(out,it.world);}
                out.writeInt(i);out.writeDouble(order.get(it));
                if(image){
                    float x=it.w*.5f,y=it.h*.5f;
                    Matrix local=new Matrix();local.setTranslate(-x,-y);matrix(out,local);
                    out.writeInt(5);
                    for(int j=0;j<5;j++){
                        out.writeInt(j==0?0:1);out.writeDouble(j==1||j==2?x:-x);out.writeDouble(j==2||j==3?y:-y);
                    }
                    out.writeDouble(0);out.writeInt(1);out.writeByte(0);out.writeLong(-1);
                }else{color(out,it.fg);color(out,it.bg);}
                out.writeInt(0);
                long next=out.getFilePointer();out.seek(at);out.writeLong(next);out.seek(next);
            }
            string(out,"");long refs=out.getFilePointer();
            for(int i=0;i<images;i++){out.writeInt(i);out.writeLong(start[i]);out.writeLong(end[i]);}
            out.seek(16);out.writeLong(refs);
            String digest=checksum(out,108);out.seek(40);string(out,digest);out.getFD().sync();
        }
        try(RandomAccessFile in=new RandomAccessFile(dest,"r");Scene check=new Scene()){
            load(check,in);
            require(check.images==images&&check.items.size()==count);
            for(int i=0;i<count;i++){
                Scene.Item a=scene.items.get(i),b=check.items.get(i);
                require(a.bytes==b.bytes&&(a.note==null?b.note==null:b.note!=null&&a.note.getText().toString().equals(b.note.getText().toString())));
                if(a.note==null)require(a.w==b.w&&a.h==b.h);
                float[] first=new float[9],second=new float[9];
                (a.note==null?a.transform:a.world).getValues(first);
                (b.note==null?b.transform:b.world).getValues(second);
                for(int k=0;k<9;k++)require(Math.abs(first[k]-second[k])<=Math.max(.02f,Math.ulp(first[k])*4));
            }
        }
    }
    static void load(Scene scene,RandomAccessFile f)throws IOException{
        require(matches(f));int count=f.readUnsignedShort(),images=f.readUnsignedShort();
        long refs=f.readLong();require(count>=images&&refs>=224&&refs+20L*images==f.length());
        // The desktop writer stores its variable-length Qt version string here.
        int versionBytes=f.readInt();
        require(versionBytes>=0&&versionBytes<=256&&(versionBytes&1)==0);
        f.seek(28L+versionBytes);
        String digest=string(f);
        long payload=f.getFilePointer(),header=payload+116;
        require(header<=refs&&digest.length()==32&&digest.equals(checksum(f,payload)));
        long[] starts=new long[images],sizes=new long[images];long records=header;
        f.seek(refs);
        for(int i=0;i<images;i++){
            int id=f.readInt();long a=f.readLong(),b=f.readLong();
            require(id>=0&&id<images&&a>=header&&b>a&&b<=refs);
            starts[id]=a;sizes[id]=b-a;records=Math.max(records,b);
        }
        for(int i=0;i<images;i++)if(sizes[i]==4){
            f.seek(starts[i]);int original=f.readInt();require(original>=0&&original<i&&sizes[original]>4);
            starts[i]=starts[original];sizes[i]=sizes[original];
        }
        f.seek(records);ArrayList<Scene.Item> items=new ArrayList<>();
        for(int i=0;i<count;i++){
            long next=f.readLong();require(next<=refs&&next>f.getFilePointer());
            boolean image=i<images;
            require(string(f).equals(image?"GraphicsImageItem":"GraphicsTextItem"));
            Scene.Item it=new Scene.Item();it.alpha=255;
            if(image){string(f);it.name=string(f);f.readDouble();}
            else it.html=string(f);
            it.world.set(matrix(f));int id=f.readInt();it.id=id;it.z=f.readDouble();
            if(image){
                require(id>=0&&id<images&&sizes[id]>4);
                it.offset=starts[id];it.bytes=sizes[id];it.image=it.offset;
                it.local.set(matrix(f));require(f.readInt()==5);
                f.readInt();double x=f.readDouble(),y=f.readDouble();
                it.w=(int)Math.round(Math.abs(x)*2);it.h=(int)Math.round(Math.abs(y)*2);
                require(it.w>0&&it.w<=100000&&it.h>0&&it.h<=100000);
                f.seek(f.getFilePointer()+80+21);
            }else{
                it.fg=color(f);it.bg=color(f);
            }
            require(f.readInt()==0&&f.getFilePointer()<=next);
            // Desktop exports append rich note text and per-layer display metadata.
            if(!image){
                if(next-f.getFilePointer()>53){
                    String rich=string(f);
                    if(rich.startsWith("<!DOCTYPE HTML"))it.html=rich;
                }
                Scene.readOldNote(it,it.html);
                it.local.setTranslate(-it.w*.5f,-it.h*.5f);
            }
            require(f.getFilePointer()<=next);
            f.seek(next);
            it.transform.setConcat(it.world,it.local);it.box.set(0,0,it.w,it.h);it.transform.mapRect(it.box);
            require(!it.box.isEmpty());scene.bounds.union(it.box);items.add(it);
        }
        string(f);require(f.getFilePointer()==refs);
        items.sort(Comparator.comparingDouble(it->it.z));scene.items.addAll(items);
        scene.images=images;scene.notes=count-images;scene.legacy=true;
    }
}
