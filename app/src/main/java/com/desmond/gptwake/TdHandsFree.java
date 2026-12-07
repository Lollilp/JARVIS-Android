package com.desmond.gptwake;

import android.app.*;
import android.content.*;
import android.os.*;
import androidx.core.app.NotificationCompat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Session-only opt-in. Voice recognition is not speaker authentication. No voice-only sends. */
public final class TdHandsFree {
    static final String CHECK="джарвис проверь сообщения", REPLY="джарвис ответь в телеграм",
        REVIEW="джарвис прочитай черновик", CONFIRM="джарвис подтверждаю отправку",
        CANCEL="джарвис отмени сообщение", DISCONNECT="джарвис отключи телеграм";
    static final String[] PHRASES={CHECK,REPLY,REVIEW,CONFIRM,CANCEL,DISCONNECT,
        "джарвис сообщения","джарвис новые сообщения","джарвис проверь сообщение",
        "джарвис ответь","джарвис ответ",
        "джарвис сообщение","джарвис входящие","джарвис почта","джарвис проверь входящие"};
    private static final int NOTIFICATION=7344;
    private static volatile boolean armed,smartInbox;
    private static volatile Object alertScope = new Object();
    static Object alertScope() { return armed ? alertScope : null; }
    static boolean inboxMode(){return armed&&smartInbox;}
    public static boolean inboxAvailable(Context c){return inboxMode()&&allowed(c);}
    private static volatile String lastStatus="IDLE";
    static record VoiceStatus(String value) {}
    private static final AtomicReference<VoiceStatus> lastVoice = new AtomicReference<>(new VoiceStatus("NONE"));
    private static volatile String lastAsr="NONE",vocabulary="NOT_LOADED";
    private static final java.util.concurrent.atomic.AtomicInteger segments=new java.util.concurrent.atomic.AtomicInteger();
    static void vocabularyStatus(int check,int reply,int total){vocabulary="CHECK:"+check+",REPLY:"+reply+",TOTAL:"+total;L.i("HF_VOCAB "+vocabulary);}
    static void asrStatus(String value){lastAsr=value;L.i("HF_ASR "+value);}
    static void segment(){segments.incrementAndGet();}
    private static volatile int received;
    static void status(String value){if(!value.equals(lastStatus)){lastStatus=value;L.i("HF_STATUS "+value);}}
    static VoiceStatus voiceStatus(String value) {
        VoiceStatus status = new VoiceStatus(value);
        lastVoice.set(status);
        L.i("HF_VOICE "+value);
        return status;
    }
    static VoiceStatus updateVoiceStatus(VoiceStatus previous, String value) {
        if (previous == null) return null;
        VoiceStatus status = new VoiceStatus(value);
        if (!lastVoice.compareAndSet(previous, status)) return null;
        L.i("HF_VOICE "+value);
        return status;
    }
    static String voiceDiagnostic() { return lastVoice.get().value(); }
    static synchronized void received(){received++;L.i("HF_INCOMING count="+received);}
    public static String diagnostics(){WakeController ctl=WakeService.controller();return "TDLib="+TdAuthorization.INSTANCE.state().name()+" | HF="+lastStatus+" | MIC="+(ctl==null?"OFF":ctl.state().name())+" | MODE="+(inboxMode()?"INBOX":armed?"SELECTED":"OFF")+" | INBOX="+TdAuthorization.INSTANCE.inboxDiagnostic()+" | RX="+received+" | ASR="+lastAsr+" | SEG="+segments.get()+" | VOCAB="+vocabulary+" | VOICE="+voiceDiagnostic();}
    private static boolean attached;
    private static long handoffUntil,epoch,expires;
    private static long selectedChat;
    private static String capture,token,draft="";
    private static TdMessages.Snapshot bound;
    private static PendingIntent pending;
    private TdHandsFree(){}
    static String canonical(String s){
        if(s==null)return null;
        switch(s){
            case "джарвис сообщения":case "джарвис новые сообщения":case "джарвис проверь сообщение":
            case "джарвис сообщение":case "джарвис входящие":case "джарвис почта":case "джарвис проверь входящие":return CHECK;
            case "джарвис ответь":case "джарвис ответ":return REPLY;
            default:for(String p:PHRASES)if(p.equals(s))return s;return null;
        }
    }
    static boolean command(String s){return canonical(s)!=null;}
    static boolean alias(String s){return command(s)&&!s.equals(canonical(s));}
    static String match(String free,String restricted){return command(free)&&free.equals(restricted)?canonical(free):null;}
    // Only read-only Inbox checks may use near agreement. Require exact wake token,
    // an entire short message-like phrase and an exact restricted CHECK result.
    // Never use this route for sending, dictation, cancellation, or other commands.
    static boolean inboxReadCandidate(String free){
        if(free==null||!free.startsWith("джарвис "))return false;
        if(CHECK.equals(canonical(free)))return true;
        if(command(free)||RussianWakeGate.allowed(free))return false;
        String tail=free.substring("джарвис ".length());
        if(tail.length()>32||!tail.matches("[а-яё]+( [а-яё]+){0,2}"))return false;
        if(tail.matches("(^|.* )(не|нет|без|отмена|отмени|не надо)( .*|$)"))return false;
        // Allow a split word or a small ASR substitution, but not missing wake or extra speech.
        String compact=tail.replace(" ","");
        for(String target:new String[]{"сообщения","сообщение","проверьсообщения","проверьсообщение","новыесообщения","входящие","проверьвходящие"}){
            int max=target.length()>=10?2:1;
            if(Math.abs(compact.length()-target.length())<=max&&editDistance(compact,target)<=max)return true;
        }
        return false;
    }
    private static int editDistance(String a,String b){
        int[] row=new int[b.length()+1];for(int j=0;j<row.length;j++)row[j]=j;
        for(int i=1;i<=a.length();i++){
            int previous=row[0];row[0]=i;
            for(int j=1;j<row.length;j++){
                int old=row[j];row[j]=Math.min(Math.min(row[j]+1,row[j-1]+1),previous+(a.charAt(i-1)==b.charAt(j-1)?0:1));previous=old;
            }
        }
        return row[b.length()];
    }
    static String inboxReadMatch(String free,String restricted){
        return inboxReadCandidate(free)&&CHECK.equals(canonical(restricted))?CHECK:null;
    }
    static java.util.Set<String> supported(java.util.function.Predicate<String> known){
        java.util.Set<String> result=new java.util.LinkedHashSet<>();
        for(String phrase:PHRASES){boolean ok=true;for(String word:phrase.split(" "))if(!known.test(word)){ok=false;break;}if(ok)result.add(phrase);}
        return java.util.Collections.unmodifiableSet(result);
    }
    static boolean armed(){return armed;}
    static boolean unlocked(Context c){
        PowerManager pm=c.getSystemService(PowerManager.class);
        return pm!=null&&pm.isInteractive()&&TdAuthorization.unlocked(c);
    }
    static boolean ready(TdMessages.Snapshot s){
        return s!=null&&s.chat!=0&&(s.phase==TdMessages.Phase.READY||s.phase==TdMessages.Phase.SENT||s.phase==TdMessages.Phase.FAILED);
    }
    static synchronized boolean arm(Context c,TdMessages.Snapshot s){
        if(!BuildConfig.TELEGRAM_ENABLED||!unlocked(c)||!CommandStore.editable()||TdVoiceDraft.running()||!ready(s)||!same(s,TdAuthorization.INSTANCE.messages())||TdAuthorization.INSTANCE.state()!=TdAuthorization.State.READY)return false;
        end(c);received=0;segments.set(0);lastAsr="NONE";lastVoice.set(new VoiceStatus("NONE"));selectedChat=s.chat;armed=true;attached=false;handoffUntil=SystemClock.elapsedRealtime()+60000;status("STARTING");return true;
    }
    static synchronized boolean armInbox(Context c){
        if(!BuildConfig.TELEGRAM_ENABLED||!unlocked(c)||!CommandStore.editable()||TdVoiceDraft.running()||TdAuthorization.INSTANCE.state()!=TdAuthorization.State.READY)return false;
        end(c);received=0;segments.set(0);lastAsr="NONE";lastVoice.set(new VoiceStatus("NONE"));selectedChat=0;smartInbox=true;armed=true;attached=false;handoffUntil=SystemClock.elapsedRealtime()+60000;status("STARTING");return true;
    }
    static synchronized boolean keep(Context c){
        if(!BuildConfig.TELEGRAM_ENABLED||!armed)return false;
        if(!unlocked(c)){end(c);status("LOCKED");return false;}
        if(WakeService.isForegroundNow()){attached=true;WakeController ctl=WakeService.controller();if(ctl!=null&&ctl.state()==WakeController.State.KWS_LISTENING)status("ACTIVE");return true;}
        if(!attached&&SystemClock.elapsedRealtime()<handoffUntil)return true;
        end(c);status("SERVICE_STOPPED_OR_TIMEOUT");return false;
    }
    static boolean allowed(Context c){
        return allowed(c, null);
    }
    static boolean allowed(Context c, VoiceDiagnostics.Session diagnostics) {
        WakeController ctl=WakeService.controller();
        VoiceDiagnostics.Event outcome;
        if (!BuildConfig.TELEGRAM_ENABLED || !armed) outcome = VoiceDiagnostics.Event.INBOX_DISABLED;
        else if (!unlocked(c)) outcome = VoiceDiagnostics.Event.INBOX_LOCKED;
        else if (!WakeService.isForegroundNow() || ctl == null) outcome = VoiceDiagnostics.Event.INBOX_SERVICE;
        else if (!ctl.callsAllowed()) outcome = VoiceDiagnostics.Event.INBOX_CONTROLLER;
        else if (TdAuthorization.INSTANCE.state() != TdAuthorization.State.READY) outcome = VoiceDiagnostics.Event.INBOX_TDLIB;
        else outcome = VoiceDiagnostics.Event.INBOX_ALLOWED;
        VoiceDiagnostics.record(diagnostics, outcome);
        return outcome == VoiceDiagnostics.Event.INBOX_ALLOWED;
    }
    static synchronized boolean same(TdMessages.Snapshot a,TdMessages.Snapshot b){
        return a!=null&&b!=null&&a.chat!=0&&a.chat==b.chat&&a.id==b.id&&a.revision==b.revision;
    }
    static synchronized void maintain(Context c){
        if(!armed)return;
        TdMessages.Snapshot s=TdAuthorization.INSTANCE.messages();
        if(!smartInbox&&s.chat!=selectedChat){end(c);status("CHAT_INVALIDATED");return;}
        if(bound!=null&&(!allowed(c)||SystemClock.elapsedRealtime()>=expires||!same(bound,s)))cancel(c);
    }
    static synchronized void end(Context c){if(armed)status("DISCONNECTED");armed=false;alertScope=new Object();smartInbox=false;attached=false;selectedChat=0;handoffUntil=0;cancel(c);try{TdInboxReviewActivity.cancel(c);}catch(RuntimeException ignored){}}
    static synchronized void cancel(Context c){
        epoch++;capture=null;draft="";bound=null;token=null;expires=0;
        if(pending!=null){pending.cancel();pending=null;}
        try{NotificationManager nm=c.getSystemService(NotificationManager.class);if(nm!=null)nm.cancel(NOTIFICATION);}catch(RuntimeException ignored){}
    }
    static synchronized String captureId(Context c){
        if(capture!=null&&(!allowed(c)||SystemClock.elapsedRealtime()>=expires))cancel(c);
        return capture;
    }
    static synchronized boolean busy(){return bound!=null;}
    static synchronized boolean begin(Context c){
        cancel(c);TdMessages.Snapshot s=TdAuthorization.INSTANCE.messages();
        if(smartInbox||!allowed(c)||!ready(s)||s.chat!=selectedChat)return false;
        bound=s;capture=UUID.randomUUID().toString();expires=SystemClock.elapsedRealtime()+20000;
        return true;
    }
    static synchronized boolean complete(Context c,String id,String text){
        if(id==null||!id.equals(capture))return false;
        capture=null;
        if(!allowed(c)||SystemClock.elapsedRealtime()>=expires||!same(bound,TdAuthorization.INSTANCE.messages())
            ||!TdMessages.draft(text)||text.length()>200){cancel(c);return false;}
        draft=text.trim();expires=SystemClock.elapsedRealtime()+60000;return true;
    }
    static synchronized void failCapture(Context c,String id){if(id!=null&&id.equals(capture))cancel(c);}
    record DraftCompletion(long epoch, boolean saved) {}
    static synchronized DraftCompletion completeForPlayback(Context c, String id, String spoken) {
        if (id == null || !id.equals(capture)) return null;
        boolean saved = complete(c, id, spoken);
        return new DraftCompletion(epoch, saved);
    }
    static synchronized String ownDraft(Context c){
        maintain(c);return allowed(c)&&capture==null&&!draft.isEmpty()?draft:null;
    }
    static synchronized boolean offer(Context c){
        maintain(c);
        if(!allowed(c)||capture!=null||bound==null||draft.isEmpty()||token!=null)return false;
        try{
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            if(nm==null||!nm.areNotificationsEnabled())return false;
            if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return false;
            NotificationChannel channel=new NotificationChannel("td_send_review",c.getString(R.string.hf_title),NotificationManager.IMPORTANCE_DEFAULT);
            channel.setShowBadge(false);channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);nm.createNotificationChannel(channel);
            if(nm.getNotificationChannel("td_send_review").getImportance()==NotificationManager.IMPORTANCE_NONE)return false;
            token=UUID.randomUUID().toString();expires=SystemClock.elapsedRealtime()+30000;
            Intent i=new Intent(c,TdSendReviewActivity.class).putExtra("token",token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            pending=PendingIntent.getActivity(c,NOTIFICATION,i,PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
            nm.notify(NOTIFICATION,new NotificationCompat.Builder(c,"td_send_review").setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(c.getString(R.string.hf_title)).setContentText(c.getString(R.string.hf_review_notice))
                .setContentIntent(pending).setVisibility(NotificationCompat.VISIBILITY_SECRET).setLocalOnly(true).setSilent(true)
                .setAutoCancel(true).setTimeoutAfter(30000).build());
            String issued=token;Context app=c.getApplicationContext();new Handler(Looper.getMainLooper()).postDelayed(()->cancelIfCurrent(app,issued),30000);
            return true;
        }catch(RuntimeException ex){cancel(c);return false;}
    }
    static final class Review {
        final TdMessages.Snapshot message;final String text;final long epoch;
        Review(TdMessages.Snapshot message,String text,long epoch){this.message=message;this.text=text;this.epoch=epoch;}
    }
    static synchronized Review inspect(Context c,String supplied){
        maintain(c);
        if(token==null||!token.equals(supplied)||!allowed(c)||bound==null||draft.isEmpty())return null;
        return new Review(bound,draft,epoch);
    }
    static synchronized Review consume(Activity a,String supplied){
        if(!a.hasWindowFocus())return null;
        Review review=inspect(a,supplied);if(review==null)return null;
        token=null;bound=null;draft="";capture=null;expires=0;
        if(pending!=null){pending.cancel();pending=null;}
        return review;
    }
    static synchronized boolean validEpoch(Context c,long expected){return epoch==expected&&allowed(c);}
    static synchronized void cancelIfCurrent(Context c,String supplied){if(token!=null&&token.equals(supplied))cancel(c);}
}
