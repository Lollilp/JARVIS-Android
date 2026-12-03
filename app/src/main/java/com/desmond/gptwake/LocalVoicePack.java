package com.desmond.gptwake;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The user's four exact audio files are imported locally; none are committed to Git. */
public final class LocalVoicePack {
    public static final String GREETING="greeting.wav", READY="ready.wav",
            DIAGNOSTIC="diagnostic.wav", DISMISS="dismiss.wav";
    private static final String[] NAMES={GREETING,READY,DIAGNOSTIC,DISMISS};
    private static final int[] SIZES={203120,73720,129560,91992};
    private static final String[] HASHES={
        "0fbeaa503b0eefa7cab227d5ad03d7ca2e0b6ebf74e6daa546d699d62bde50fd",
        "dc93c436b495c5ae51a61b5ad54838af6f3ccb609732c87a4e543a466fd52dac",
        "6af08278958bb75d5c2bccaf1e2e7aa18aead2ac8ea86631fe72d0d52eb2cbb6",
        "2a8f1480967bc33e041a4141b4f1fb8a6ada8316ec1476f41aa09f1c1143ce18"
    };
    private LocalVoicePack() {}
    private static int index(String name) {
        for(int i=0;i<NAMES.length;i++) if(NAMES[i].equals(name)) return i;
        return -1;
    }
    static File file(Context c,String name) {
        if(index(name)<0) throw new IllegalArgumentException("Unknown voice");
        return GREETING.equals(name)?GreetingStore.file(c):new File(c.getFilesDir(),"local-"+name);
    }
    static boolean available(Context c,String name) {
        int i=index(name);
        return i>=0 && file(c,name).length()==SIZES[i];
    }
    public static boolean installed(Context c) {
        for(String n:NAMES) if(!available(c,n)) return false;
        return true;
    }
    static byte[][] readApproved(InputStream input) throws Exception {
        byte[][] result=new byte[NAMES.length][];
        try(ZipInputStream zip=new ZipInputStream(input)) {
            ZipEntry entry;
            byte[] buffer=new byte[8192];
            int count=0;
            while((entry=zip.getNextEntry())!=null) {
                int i=index(entry.getName());
                if(++count>NAMES.length || entry.isDirectory() || i<0 || result[i]!=null)
                    throw new IOException("Unexpected entry");
                ByteArrayOutputStream out=new ByteArrayOutputStream(SIZES[i]);
                int n;
                while((n=zip.read(buffer))!=-1) {
                    if(out.size()+n>SIZES[i]) throw new IOException("Oversize entry");
                    out.write(buffer,0,n);
                }
                byte[] data=out.toByteArray();
                if(data.length!=SIZES[i]) throw new IOException("Wrong length");
                StringBuilder hex=new StringBuilder();
                for(byte b:MessageDigest.getInstance("SHA-256").digest(data))
                    hex.append(String.format(Locale.ROOT,"%02x",b&255));
                if(!HASHES[i].equals(hex.toString())) throw new IOException("Wrong hash");
                result[i]=data;
                zip.closeEntry();
            }
            if(count!=NAMES.length) throw new IOException("Incomplete voice pack");
        }
        return result;
    }
    public static synchronized boolean importApproved(Context c,Uri uri) {
        try(InputStream input=c.getContentResolver().openInputStream(uri)) {
            if(input==null)return false;
            byte[][] data=readApproved(input); // validate everything before changing any file
            for(int i=0;i<NAMES.length;i++) {
                AtomicFile target=new AtomicFile(file(c,NAMES[i]));
                FileOutputStream out=null;
                try {
                    out=target.startWrite();
                    out.write(data[i]);
                    target.finishWrite(out);
                } catch(Exception e) {
                    if(out!=null)target.failWrite(out);
                    return false;
                }
            }
            return installed(c);
        } catch(Exception e) {return false;}
    }
}
