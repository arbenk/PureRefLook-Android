package ink.purview;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

final class ConnectionProfile {
    String id(){return "rsync://"+user+"@"+host.toLowerCase(Locale.ROOT)+":"+port+"/"+module;}
    private static final String ALIAS="ink.purview.rsync.v1";
    final String host,user,password,module;
    final int port;
    ConnectionProfile(String host,int port,String user,String password,String module){
        this.host=host;this.port=port;this.user=user;this.password=password;this.module=module;
    }
    private static SecretKey key(boolean create)throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing=(SecretKey)store.getKey(ALIAS,null);
        if(existing!=null)return existing;
        if(!create)throw new IOException("连接密钥不可用");
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return generator.generateKey();
    }
    String save()throws Exception{return encode(key(true));}
    static ConnectionProfile load(String data)throws Exception{return decode(data,key(false));}
    String encode(SecretKey key)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            out.writeUTF(host);out.writeInt(port);out.writeUTF(user);
            out.writeUTF(password);out.writeUTF(module);
        }
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key);
        Base64.Encoder enc=Base64.getEncoder();
        return enc.encodeToString(cipher.getIV())+"."+enc.encodeToString(cipher.doFinal(bytes.toByteArray()));
    }
    static ConnectionProfile decode(String data,SecretKey key)throws Exception{
        int sep=data.indexOf('.');
        Base64.Decoder dec=Base64.getDecoder();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,dec.decode(data.substring(0,sep))));
        byte[] plain=cipher.doFinal(dec.decode(data.substring(sep+1)));
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain))){
            return new ConnectionProfile(in.readUTF(),in.readInt(),in.readUTF(),in.readUTF(),in.readUTF());
        }finally{Arrays.fill(plain,(byte)0);}
    }
}
