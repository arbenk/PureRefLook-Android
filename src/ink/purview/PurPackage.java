package ink.purview;

import java.io.*;
import java.nio.charset.StandardCharsets;

// Preserve the original container while editing an independent SQLite working file.
final class PurPackage {
    private byte[] prefix;
    private long split;

    void unpack(RandomAccessFile f)throws IOException{
        long length=f.length();
        if(length<18)throw new IOException("文件太小，无法识别 PureRef 数据库");
        int size=(int)Math.min(length,4*1024*1024);
        byte[] tail=new byte[size];
        f.seek(length-size); f.readFully(tail);
        byte[] tag="SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
        int pos=-1;
        long header=-1;
        byte[] first=new byte[18];
        f.seek(0);f.readFully(first);
        boolean starts=true;
        for(int j=0;j<tag.length;j++)if(first[j]!=tag[j]){starts=false;break;}
        if(starts){
            int page=(first[16]&255)*256+(first[17]&255);
            if(page==1)page=65536;
            if(page>=512&&(page&(page-1))==0)header=0;
        }
        if(header<0)outer:for(int i=Math.max(0,size-18);i>=0;i--){
            for(int j=0;j<tag.length;j++)if(tail[i+j]!=tag[j])continue outer;
            int page=(tail[i+16]&255)*256+(tail[i+17]&255);
            if(page==1)page=65536;
            if(page>=512&&(page&(page-1))==0&&(length-size+i)%page==0){pos=i;break;}
        }
        if(header<0&&pos>=0)header=length-size+pos;
        if(header<0)throw new IOException("未识别到 PureRef 2.1 数据库");
        long suffix=length-header;
        prefix=new byte[(int)Math.min(header,suffix)];
        f.seek(0);f.readFully(prefix);
        split=header>=suffix?suffix:0;
        if(header>0){
            f.seek(0);f.write(tail,pos,(int)suffix);
            f.setLength(Math.max(header,suffix));
        }
    }
    void write(File database,OutputStream output)throws IOException{
        try(RandomAccessFile source=new RandomAccessFile(database,"r")){
            long length=source.length();
            if(split>length)throw new IOException("数据库在保存时被截断");
            output.write(prefix);
            source.seek(split);copyRange(source,output,length-split);
            source.seek(0);copyRange(source,output,split);
            output.flush();
        }
    }
    private static void copyRange(RandomAccessFile source,OutputStream out,long length)throws IOException{
        byte[] buffer=new byte[131072];
        while(length>0){
            int want=(int)Math.min(buffer.length,length),n=source.read(buffer,0,want);
            if(n<0)throw new EOFException("PureRef 文件在保存时被截断");
            out.write(buffer,0,n);length-=n;
        }
    }
}
