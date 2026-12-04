package com.desmond.gptwake;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import androidx.core.app.NotificationCompat;

/** Generic notification; sender names and counts shown only in this protected local screen. */
public final class TdInboxReviewActivity extends Activity {
    private static final int ID=7355;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView text;private TdInbox.Snapshot last;
    static void cancel(Context c){NotificationManager nm=c.getSystemService(NotificationManager.class);if(nm!=null)nm.cancel(ID);}
    static void offer(Context c){
        if(!TdHandsFree.inboxMode()||!TdHandsFree.allowed(c))return;
        try{
            NotificationManager nm=c.getSystemService(NotificationManager.class);if(nm==null||!nm.areNotificationsEnabled())return;
            if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
            NotificationChannel ch=new NotificationChannel("td_inbox_review",c.getString(R.string.inbox_title),NotificationManager.IMPORTANCE_LOW);
            ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);ch.setShowBadge(false);nm.createNotificationChannel(ch);
            PendingIntent pi=PendingIntent.getActivity(c,ID,new Intent(c,TdInboxReviewActivity.class),PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
            nm.notify(ID,new NotificationCompat.Builder(c,"td_inbox_review").setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(c.getString(R.string.inbox_title)).setContentText(c.getString(R.string.inbox_open))
                .setContentIntent(pi).setLocalOnly(true).setSilent(true).setAutoCancel(true).setTimeoutAfter(60000)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET).build());
        }catch(RuntimeException ignored){}
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(!TdHandsFree.inboxMode()||!TdHandsFree.allowed(TdInboxReviewActivity.this)){text.setText("");finish();return;}
        TdInbox.Snapshot s=TdAuthorization.INSTANCE.inbox();
        if(last!=s){last=s;StringBuilder b=new StringBuilder();
            if(!s.active||!s.connected)b.append(getString(R.string.inbox_sync)).append("\\n\\n");
            b.append(getString(s.complete?R.string.inbox_counts:R.string.inbox_partial_counts,s.total,s.rows.size())).append("\n\n");
            for(TdInbox.Row row:s.rows)b.append(row.name).append(" — ").append(row.count).append('\n');
            text.setText(b.toString());}
        ui.postDelayed(this,1000);
    }};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView sc=new ScrollView(this);text=new TextView(this);text.setTextSize(18);text.setPadding(24,24,24,24);text.setSaveEnabled(false);sc.addView(text);setContentView(sc);
    }
    @Override public void onResume(){super.onResume();ui.post(tick);}
    @Override public void onPause(){ui.removeCallbacks(tick);text.setText("");last=null;super.onPause();finish();}
}
