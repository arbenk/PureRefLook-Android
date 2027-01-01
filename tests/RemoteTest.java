package ink.purview;
import java.io.*;
import java.util.*;
import java.nio.file.*;
public class RemoteTest {
 public static void main(String[] args)throws Exception{
    int port=Integer.parseInt(args[0]);
    try(Remote r=new Remote()){
        boolean loopback=args[1].equals("127.0.0.1");r.connect(new ConnectionProfile(args[1],port,loopback?"demo":"",loopback?"test":"",args[2]));
        List<Remote.Entry> entries=r.list("/");
        System.out.println("entries "+entries.size());
        if(!args[1].equals("127.0.0.1"))return;
        if(!Remote.compare(null,1,1).equals("missing")||!Remote.compare(new Remote.Stamp(1,2),1,1).equals("changed"))throw new AssertionError();
        if(!entries.get(0).directory)throw new AssertionError();
        String path="/图 库/中文 [1].pur";
        Remote.Stamp stamp=r.stat(path);
        if(stamp==null||r.stat("/missing.pur")!=null)throw new AssertionError("stat");
        File f=new File("copy"),prev=new File("basis");
        r.download(path,f,stamp,n->{},null);
        byte[] expected=Files.readAllBytes(Paths.get("example"+path));
        if(!Arrays.equals(expected,Files.readAllBytes(f.toPath())))throw new AssertionError("transfer");
        File partial=new File("partial");
        try(Remote interrupted=new Remote()){
            interrupted.connect(new ConnectionProfile(args[1],port,"demo","test",args[2]));
            try{
                interrupted.download(path,partial,stamp,n->interrupted.close(),null);
                throw new AssertionError("did not pause");
            }catch(IOException paused){
                if(partial.length()==0||partial.length()>=stamp.size)throw new AssertionError("partial length");
            }
        }
        int resumed=r.download(path,f,stamp,n->{},partial);
        if(resumed<1||!Arrays.equals(expected,Files.readAllBytes(f.toPath())))throw new AssertionError("resume");
        System.out.println("Resume PASS partial="+partial.length()+" reused blocks="+resumed);
        int blocks=r.download(path,f,stamp,n->{},prev);
        if(blocks<2||!Arrays.equals(expected,Files.readAllBytes(f.toPath())))throw new AssertionError("delta "+blocks);
        if(!r.text("/note.txt",1024).equals("中文"))throw new AssertionError("text");
        if(!Remote.compare(stamp,stamp.size,stamp.time).equals("same"))throw new AssertionError();
        if(blocks<(expected.length/32768)-4)throw new AssertionError("poor reuse");
        expected[17]^=1;Files.write(f.toPath(),expected);
        long[] progress={0,0};
        int shared=r.upload(path,f,n->{
            if(n<progress[0]||n>expected.length)throw new AssertionError("upload progress");
            progress[0]=n;progress[1]++;
        });
        if(progress[0]!=expected.length||progress[1]<2)throw new AssertionError("upload completion");
        if(shared<2||!Arrays.equals(expected,Files.readAllBytes(Paths.get("example"+path))))throw new AssertionError("upload "+shared);
        String checksum=Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(expected));
        if(!checksum.equals(r.hash(path,r.stat(path),prev)))throw new AssertionError("remote hash");
        String created="/created-"+args[2]+".pur";
        r.upload(created,f);
        if(!checksum.equals(r.hash(created,r.stat(created),f)))throw new AssertionError("new file");
        System.out.println("Upload reused "+shared);
        System.out.println("PASS "+args[2]+" bytes="+expected.length+" delta blocks="+blocks);
    }
 }
}
