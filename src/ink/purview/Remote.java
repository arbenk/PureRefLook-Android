package ink.purview;

import java.io.*;
import java.net.*;

import java.security.MessageDigest;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// Read-only rsync daemon client. Each request owns a fresh protocol-30 session.
final class Remote implements Closeable {
    static final class Entry {
        final String name;final long size,time;final boolean directory;
        Entry(String n,long s,long t,boolean d){name=n;size=s;time=t;directory=d;}
    }
    static final class Stamp {
        final long size,time;
        Stamp(long s,long t){size=s;time=t;}
        boolean matches(long s,long t){return size==s&&time==t&&time>=0;}
    }
    static String compare(Stamp remote,long size,long time){
        if(remote==null)return "missing";
        if(remote.time<0||time<0)return "unknown";
        return remote.matches(size,time)?"same":"changed";
    }
    interface Meter {void progress(long bytes);}
    private ConnectionProfile source;
    private volatile Socket active;
    private volatile boolean closed;
    void connect(ConnectionProfile profile){source=profile;}
    public void close(){
        closed=true;
        Socket s=active;if(s!=null)try{s.close();}catch(IOException ignored){}
    }
    static String join(String path,String name){
        if(name.isEmpty()||name.contains("/")||name.equals(".")||name.equals("..")||name.indexOf(0)>=0)
            throw new IllegalArgumentException("无效文件名");
        return path.endsWith("/")?path+name:path+"/"+name;
    }
    static boolean valid(String value){
        return !value.isEmpty()&&!value.matches(".*[\\p{Cntrl}/\\\\*?\\[\\]].*")&&value.indexOf('\n')<0&&value.indexOf('\r')<0&&!value.equals(".")&&!value.equals("..");
    }
    static IOException error(String raw){
        String s=raw.toLowerCase(Locale.ROOT);
        if(s.contains("permission denied")||s.contains("access denied")||s.contains("write only"))
            return new IOException("模块拒绝读取，请检查 rsync 服务账号与目录权限");
        if(s.contains("auth failed"))return new IOException("rsync 认证失败，请检查账号和密码");
        if(s.contains("unknown module"))return new IOException("找不到指定的 rsync 模块");
        return new IOException("rsync 服务返回错误，请检查目录和模块设置");
    }
    static void check(boolean ok)throws IOException{if(!ok)throw new IOException("rsync 数据不完整或协议不兼容");}
    static int le(DataInputStream in)throws IOException{return Integer.reverseBytes(in.readInt());}
    static void put(DataOutputStream out,int n)throws IOException{out.writeInt(Integer.reverseBytes(n));}
    static long number(DataInputStream in,int min)throws IOException{
        int first=in.readUnsignedByte(),extra=0;
        for(int bit=128;(first&bit)!=0;bit>>=1)extra++;
        int n=min-1+extra;check(n<8);
        long value=(long)(first&(127>>extra))<<(8*n);
        for(int i=0;i<n;i++)value|=(long)in.readUnsignedByte()<<(8*i);
        check(value>=0);return value;
    }
    static String line(DataInputStream in)throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        for(int i=0;i<4096;i++){int v=in.readUnsignedByte();if(v==10)return new String(b.toByteArray(),UTF_8).trim();b.write(v);}
        throw new IOException("无效的 rsync 响应");
    }
    static final class Frames extends InputStream {
        final DataInputStream raw;int left;
        Frames(DataInputStream raw){this.raw=raw;}
        void next()throws IOException{
            while(left==0){
                int hdr=le(raw),type=hdr>>>24;left=hdr&0xffffff;
                if(type==7)continue;
                check(left<=65536);byte[] msg=new byte[left];raw.readFully(msg);left=0;
                if(type!=9&&type!=10&&type!=13)throw error(new String(msg,UTF_8));
            }
        }
        public int read()throws IOException{next();left--;return raw.readUnsignedByte();}
        public int read(byte[] b,int pos,int len)throws IOException{
            if(len==0)return 0;
            next();int n=Math.min(len,left);raw.readFully(b,pos,n);left-=n;return n;
        }
    }
    final class Session implements Closeable {
        final Socket socket=new Socket();
        DataInputStream in;DataOutputStream out;final byte[] seed=new byte[4];
        boolean seedFirst,authenticated;
        public void close()throws IOException{socket.close();}
        void send(byte[] b)throws IOException{put(out,0x07000000|b.length);out.write(b);out.flush();}
        void start(String path)throws Exception{
            ConnectionProfile p=source;
            check(valid(p.module)&&!p.module.startsWith("#")&&!p.user.matches("(?s).*[\\s\\p{Cntrl}].*"));
            check(path.startsWith("/")&&!path.contains("//")&&path.indexOf(0)<0);
            for(String part:path.substring(1).split("/"))if(!part.isEmpty())check(!part.equals("..")&&!part.equals("."));
            active=socket;if(closed)throw new InterruptedIOException();
            socket.connect(new InetSocketAddress(p.host,p.port),10000);socket.setSoTimeout(24000);
            DataInputStream raw=new DataInputStream(new BufferedInputStream(socket.getInputStream(),131072));
            out=new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            out.writeBytes("@RSYNCD: 30.0\n");out.flush();
            String greeting=line(raw);
            if(!greeting.matches("@RSYNCD: 3[0-9].*"))throw new IOException("请连接 rsync 模块端口（通常为 873），需要协议 30 或以上");
            out.write((p.module+"\n").getBytes(UTF_8));out.flush();

            for(int i=0;;i++){
                check(i<80);String reply=line(raw);
                if(reply.equals("@RSYNCD: OK"))break;
                if(reply.startsWith("@ERROR"))throw error(reply);
                if(reply.startsWith("@RSYNCD: AUTHREQD ")){
                    if(authenticated||p.user.isEmpty())throw new IOException("此模块要求 rsync 账号和密码");
                    authenticated=true;
                    String challenge=reply.substring("@RSYNCD: AUTHREQD ".length());
                    MessageDigest digest=MessageDigest.getInstance("MD5");
                    digest.update(p.password.getBytes(UTF_8));
                    String response=Base64.getEncoder().withoutPadding().encodeToString(digest.digest(challenge.getBytes(UTF_8)));
                    out.write((p.user+" "+response+"\n").getBytes(UTF_8));out.flush();
                }
            }
            String escaped=path.replace("\\","\\\\").replace("*","\\*").replace("?","\\?").replace("[","\\[");
            out.write(("--server\0--sender\0-de.LsfC\0.\0"+p.module+escaped+"\0\0").getBytes(UTF_8));out.flush();
            int flags=raw.readUnsignedByte();check((flags&129)==0);
            seedFirst=(flags&32)!=0;raw.readFully(seed);
            in=new DataInputStream(new Frames(raw));send(new byte[4]);
        }
        List<Entry> files()throws Exception{
            ArrayList<Entry> result=new ArrayList<>();
            byte[] prev=new byte[0];long time=0;int mode=0,total=0;
            for(int i=0;;i++){
                check(i<100000);
                int flags=in.readUnsignedByte();
                if(flags==0)break;
                if((flags&4)!=0)flags|=in.readUnsignedByte()<<8;
                check((flags&4096)==0);
                int common=(flags&32)!=0?in.readUnsignedByte():0;
                long len=(flags&64)!=0?number(in,1):in.readUnsignedByte();
                check(len<=4096&&common<=prev.length&&(total+=len+common)<16777216);
                byte[] name=Arrays.copyOf(prev,common+(int)len);in.readFully(name,common,(int)len);prev=name;
                long size=number(in,3);
                if((flags&128)==0)time=number(in,4);
                if((flags&2)==0)mode=le(in);
                String n=new String(name,UTF_8);
                if(n.equals(".")||n.equals("..")||n.contains("/")||n.indexOf(0)>=0||n.isEmpty())continue;
                int type=mode&0170000;
                if(type==0040000||type==0100000)result.add(new Entry(n,size,time,type==0040000));
            }
            return result;
        }
        void finish()throws IOException{
            send(new byte[]{0});check(in.readUnsignedByte()==0);
            send(new byte[]{0,0});check(in.readUnsignedByte()==0&&in.readUnsignedByte()==0);
            for(int i=0;i<5;i++)number(in,3);
            send(new byte[]{0});
        }
        int reused;
        void transfer(Entry entry,OutputStream dest,RandomAccessFile basis,Meter meter)throws Exception{
            int block=32768;
            long old=basis==null?0:basis.length();
            check(old<=(long)block*500000);
            int count=(int)((old+block-1)/block),rem=(int)(old%block);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            DataOutputStream req=new DataOutputStream(bytes);
            req.write(new byte[]{1,0,(byte)160});put(req,count);put(req,count==0?0:block);put(req,count==0?0:16);put(req,rem);
            byte[] buf=new byte[block];
            MessageDigest md=MessageDigest.getInstance("MD5");
            for(int i=0;i<count;i++){
                if(closed)throw new InterruptedIOException();
                int n=i==count-1&&rem!=0?rem:block;
                basis.readFully(buf,0,n);int a=0,b=0;
                for(int j=0;j<n;j++){a+=buf[j];b+=a;}
                put(req,(a&65535)|(b<<16));
                if(seedFirst)md.update(seed);
                md.update(buf,0,n);if(!seedFirst)md.update(seed);req.write(md.digest());
                if(bytes.size()>=65536){send(bytes.toByteArray());bytes.reset();}
            }
            req.writeByte(0);send(bytes.toByteArray());
            check(in.readUnsignedByte()==1);
            int attr=Short.toUnsignedInt(Short.reverseBytes(in.readShort()));check((attr&32768)!=0);
            check(le(in)==count);int returnedBlock=le(in),sumLen=le(in);check(le(in)==rem);
            check(count==0||returnedBlock==block&&sumLen==16);
            long done=0,last=0;
            for(;;){
                if(closed)throw new InterruptedIOException();
                int token=le(in);if(token==0)break;
                int n;
                if(token<0){
                    int i=-(token+1);check(i<count&&basis!=null);n=i==count-1&&rem!=0?rem:block;
                    basis.seek((long)i*block);basis.readFully(buf,0,n);reused++;
                }else{n=token;check(n<=block);in.readFully(buf,0,n);}
                check(n<=entry.size-done);md.update(buf,0,n);dest.write(buf,0,n);done+=n;
                if(done-last>=524288||done==entry.size){last=done;meter.progress(done);}
            }
            byte[] expected=new byte[16];in.readFully(expected);
            if(done!=entry.size||!MessageDigest.isEqual(md.digest(),expected))throw new IOException("rsync 文件校验失败，原缓存已保留");
            finish();
        }
    }
    synchronized List<Entry> list(String path)throws Exception{
        try(Session s=new Session()){
            s.start(path.endsWith("/")?path:path+"/");
            List<Entry> result;
            try{result=s.files();s.finish();}
            catch(IOException ex){
                if(!s.authenticated&&ex.getMessage()!=null&&ex.getMessage().contains("模块拒绝读取"))
                    throw new IOException("模块没有请求账号认证，且拒绝读取。请检查服务器的模块认证和目录权限。",ex);
                throw ex;
            }
            result.sort((a,b)->a.directory==b.directory?a.name.compareToIgnoreCase(b.name):a.directory?-1:1);
            return result;
        }
    }
    synchronized Stamp stat(String path)throws Exception{
        int cut=path.lastIndexOf('/');
        for(Entry e:list(cut==0?"/":path.substring(0,cut)))if(!e.directory&&e.name.equals(path.substring(cut+1)))return new Stamp(e.size,e.time);
        return null;
    }
    synchronized int download(String path,File dest,Stamp before,Meter meter,File previous)throws Exception{
        try(Session s=new Session();OutputStream out=new BufferedOutputStream(new FileOutputStream(dest),262144);
            RandomAccessFile basis=previous==null?null:new RandomAccessFile(previous,"r")){
            s.start(path);Entry file=single(s.files(),path);
            if(!before.matches(file.size,file.time))throw new IOException("远程文件已变化，请重新打开");
            s.transfer(file,out,basis,meter);out.flush();
            Stamp after=stat(path);if(after==null||!before.matches(after.size,after.time))throw new IOException("下载期间源文件已变化");
            return s.reused;
        }
    }
    static Entry single(List<Entry> files,String path)throws IOException{
        check(files.size()==1&&!files.get(0).directory&&files.get(0).name.equals(path.substring(path.lastIndexOf('/')+1)));
        return files.get(0);
    }
    synchronized byte[] bytes(String path,int limit)throws IOException{
        try(Session s=new Session()){
            s.start(path);Entry file=single(s.files(),path);
            if(file.size>limit)throw new IOException("远程素材过大");
            ByteArrayOutputStream out=new ByteArrayOutputStream((int)file.size);
            s.transfer(file,out,null,n->{});return out.toByteArray();
        }catch(IOException ex){throw ex;}catch(Exception ex){throw new IOException(ex);}
    }
    InputStream open(String path)throws IOException{return new ByteArrayInputStream(bytes(path,64*1024*1024));}
    String text(String path,int limit)throws IOException{return new String(bytes(path,limit),UTF_8);}
}
