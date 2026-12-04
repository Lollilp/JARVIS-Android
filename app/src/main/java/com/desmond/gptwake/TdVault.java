package com.desmond.gptwake;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.*;
import java.security.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** Credentials and a random database key are wrapped by an Android Keystore AES-GCM key. */
final class TdVault {
    private static final String ALIAS="jarvis_tdlib_v1";
    private static final byte[] AAD="JARVIS-TDLIB-VAULT-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private TdVault(){}
    static final class Credentials {
        final int id; final String hash; final byte[] databaseKey;
        Credentials(int id,String hash,byte[] key){this.id=id;this.hash=hash;databaseKey=key;}
        void clear(){Arrays.fill(databaseKey,(byte)0);}
    }
    static boolean valid(int id,String hash){return id>0&&hash!=null&&hash.matches("[0-9a-fA-F]{32}");}
    private static AtomicFile file(Context c){return new AtomicFile(new File(c.getNoBackupFilesDir(),"td-vault-v1.bin"));}
    static File db(Context c){return new File(c.getNoBackupFilesDir(),"td-session-v1");}
    static boolean exists(Context c){return file(c).getBaseFile().exists();}
    private static SecretKey key(boolean create)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);
        if(!create)throw new GeneralSecurityException();
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUnlockedDeviceRequired(true).build());
        return gen.generateKey();
    }
    static Credentials create(Context c,int id,String hash)throws Exception{
        if(!valid(id,hash)||exists(c)||db(c).exists())throw new IllegalStateException();
        byte[] random=new byte[32];new SecureRandom().nextBytes(random);
        byte[] plain=null;FileOutputStream out=null;AtomicFile dest=file(c);
        try{
            plain=new JSONObject().put("id",id).put("hash",hash).put("db",Base64.encodeToString(random,Base64.NO_WRAP))
                .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(true));cipher.updateAAD(AAD);
            byte[] iv=cipher.getIV();if(iv.length!=12)throw new GeneralSecurityException();
            byte[] encrypted=cipher.doFinal(plain);
            out=dest.startWrite();out.write(iv);out.write(encrypted);dest.finishWrite(out);out=null;
            return new Credentials(id,hash,random);
        }catch(Exception ex){Arrays.fill(random,(byte)0);if(out!=null)dest.failWrite(out);throw ex;}
        finally{if(plain!=null)Arrays.fill(plain,(byte)0);}
    }
    static Credentials load(Context c)throws Exception{
        byte[] bytes=file(c).readFully();if(bytes.length<29||bytes.length>2048)throw new GeneralSecurityException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,Arrays.copyOf(bytes,12)));cipher.updateAAD(AAD);
        byte[] plain=cipher.doFinal(bytes,12,bytes.length-12);
        try{
            JSONObject json=new JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8));
            int id=json.getInt("id");String hash=json.getString("hash");byte[] db=Base64.decode(json.getString("db"),Base64.NO_WRAP);
            if(!valid(id,hash)||db.length!=32){Arrays.fill(db,(byte)0);throw new GeneralSecurityException();}
            return new Credentials(id,hash,db);
        }finally{Arrays.fill(plain,(byte)0);}
    }
    // Only called after the TDLib client is closed, or before any native client was opened.
    static void erase(Context c)throws Exception{
        remove(db(c));file(c).delete();
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(ALIAS);
    }
    private static void remove(File f)throws IOException{
        if(!f.exists())return;
        if(f.isDirectory()){File[] children=f.listFiles();if(children==null)throw new IOException();for(File x:children)remove(x);}
        if(!f.delete())throw new IOException();
    }
}
