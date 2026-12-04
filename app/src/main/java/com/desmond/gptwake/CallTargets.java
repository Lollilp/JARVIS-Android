package com.desmond.gptwake;
import android.content.*;
import android.net.Uri;
import android.database.Cursor;
import android.os.Looper;
import android.provider.ContactsContract;

/** Local opt-in and one explicitly selected number. */
public final class CallTargets {
    private CallTargets(){}
    public static String normalize(String raw){
        if(raw==null||raw.length()>64)return "";
        String n=raw.trim().replaceAll("[ ()\\-]","");
        return n.matches("\\+?[0-9]{7,15}")?n:"";
    }
    public static boolean valid(String n){return n!=null&&!n.isEmpty()&&n.equals(normalize(n));}
    public static boolean enabled(Context c){return c.getSharedPreferences("calls_v1",Context.MODE_PRIVATE).getBoolean("enabled",false);}
    public static boolean setEnabled(Context c,boolean on){
        if(Looper.myLooper()!=Looper.getMainLooper()||!CommandStore.editable())return false;
        return c.getSharedPreferences("calls_v1",Context.MODE_PRIVATE).edit().putBoolean("enabled",on).commit();
    }
    public static Intent picker(){return new Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE);}
    public static String selected(Context c,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||!ContactsContract.AUTHORITY.equals(uri.getAuthority()))return "";
        try(Cursor q=c.getContentResolver().query(uri,new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},null,null,null)){
            if(q==null||!q.moveToFirst())return "";
            String number=normalize(q.getString(0));
            return q.moveToNext()?"":number;
        }catch(RuntimeException e){return "";}
    }
    static Intent dialIntent(String number){
        if(!valid(number))throw new IllegalArgumentException("Invalid number");
        return new Intent(Intent.ACTION_DIAL,Uri.fromParts("tel",number,null));
    }
}
