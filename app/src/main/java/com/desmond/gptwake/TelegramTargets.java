package com.desmond.gptwake;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import java.util.Locale;

/** Local opt-in, restricted public username or international phone, never an arbitrary URI. */
public final class TelegramTargets {
    static final String[] PACKAGES={"org.telegram.messenger","org.telegram.messenger.web"};
    static final int MAX_DRAFT=1024;
    private TelegramTargets(){}
    public static String normalize(String raw){
        if(raw==null||raw.length()>64)return "";
        String s=raw.trim();
        if(s.startsWith("+")){
            String number=CallTargets.normalize(s);
            return number.startsWith("+")?number:"";
        }
        if(s.startsWith("@"))s=s.substring(1);
        return s.matches("[A-Za-z][A-Za-z0-9_]{4,31}")?"@"+s.toLowerCase(Locale.ROOT):"";
    }
    public static boolean valid(String s){return s!=null&&!s.isEmpty()&&s.equals(normalize(s));}
    public static boolean enabled(Context c){return BuildConfig.TELEGRAM_ENABLED&&c.getSharedPreferences("telegram_v1",Context.MODE_PRIVATE).getBoolean("enabled",false);}
    public static boolean setEnabled(Context c,boolean on){
        if(!BuildConfig.TELEGRAM_ENABLED||Looper.myLooper()!=Looper.getMainLooper()||!CommandStore.editable())return false;
        return c.getSharedPreferences("telegram_v1",Context.MODE_PRIVATE).edit().putBoolean("enabled",on).commit();
    }
    static Intent chatIntent(String target,String draft,String pkg){
        if(!valid(target)||draft==null||draft.length()>MAX_DRAFT||
            !(PACKAGES[0].equals(pkg)||PACKAGES[1].equals(pkg)))throw new IllegalArgumentException("Invalid Telegram request");
        Uri.Builder u=new Uri.Builder().scheme("tg").authority("resolve");
        if(target.startsWith("@"))u.appendQueryParameter("domain",target.substring(1));
        else u.appendQueryParameter("phone",target.substring(1));
        if(!draft.isEmpty())u.appendQueryParameter("text",draft.startsWith("@")?" "+draft:draft);
        return new Intent(Intent.ACTION_VIEW,u.build()).setPackage(pkg);
    }
}
