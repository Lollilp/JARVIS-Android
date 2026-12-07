package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;
import org.drinkless.tdlib.JsonClient;
import org.json.JSONObject;
import java.io.File;
import java.util.concurrent.*;
import java.util.UUID;

/** Explicit authorization and foreground-only personal message session. */
final class TdAuthorization {
    enum State { IDLE, STARTING, PARAMETERS, PHONE, CODE, PASSWORD, EMAIL, EMAIL_CODE, READY, CLOSING, UNSUPPORTED, ERROR }
    static final TdAuthorization INSTANCE=new TdAuthorization();
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"td-auth"));
    private final ConcurrentLinkedQueue<Runnable> queue=new ConcurrentLinkedQueue<>();
    private volatile State state=State.IDLE;
    private volatile boolean running, busy, foreground;
    private volatile int errorCode;
    private final TdMessages messages=new TdMessages();
    private final TdInbox inbox=new TdInbox();
    private boolean connectionReady;
    private volatile boolean privacyStop;
    TdInbox.Snapshot inbox(){return inbox.snapshot();}
    String inboxDiagnostic(){return privacyStop?"LOCKED":inbox.diagnostic();}
    void screenOff(Context c){
        if(!running)return;
        privacyStop=true;TdHandsFree.end(c);TdHandsFree.status("LOCKED");
        disconnect(false);
    }
    private boolean screenInteractive(){android.os.PowerManager pm=ctx.getSystemService(android.os.PowerManager.class);return pm!=null&&pm.isInteractive();}
    void enableInbox(){messageTask(()->{if(TdHandsFree.inboxMode()){messages.reset(client);inbox.start(client,connectionReady);}});}
    TdMessages.Snapshot messages(){return messages.snapshot();}
    private void voiceArrival(Object scope, java.util.function.BooleanSupplier relevant) {
        if (scope == null || scope != TdHandsFree.alertScope()) return;
        TdHandsFree.received();
        WakeController controller = WakeService.controller();
        if (controller != null) controller.tdArrival(scope, foreground, relevant);
    }

    private boolean messageAllowed(){return BuildConfig.TELEGRAM_ENABLED&&!privacyStop&&state==State.READY&&screenInteractive()&&unlocked(ctx)&&((foreground&&CommandStore.editable())||TdHandsFree.keep(ctx));}
    private void messageTask(Throwing task){if(!messageAllowed())return;queue.add(()->{if(!messageAllowed())return;try{task.run();}catch(Exception|LinkageError ex){messages.reset(client);errorCode=-3;}});}
    private interface Throwing {void run()throws Exception;}
    void selectChat(String name){messageTask(()->{if(foreground&&CommandStore.editable())messages.select(client,name);});}
    void refreshMessages(){messageTask(messages::refresh);}
    void messageDisplayed(long id){messageTask(()->{if(foreground&&CommandStore.editable())messages.displayed(id);});}
    void sendHandsFree(TdHandsFree.Review r){messageTask(()->{if(TdHandsFree.validEpoch(ctx,r.epoch)&&!messages.confirm(r.message.chat,r.message.id,r.message.revision,r.text))errorCode=-4;});}
    void clearChat(){messageTask(()->{if(foreground&&CommandStore.editable())messages.reset(client);});}
    void sendConfirmed(long chat,long id,long revision,String text){messageTask(()->{if(!foreground||!CommandStore.editable()||!messages.confirm(chat,id,revision,text))errorCode=-4;});}
    private volatile long backgroundAt;
    private Context ctx;
    private int client;
    private String pending="";
    private long sentAt;
    private boolean logout, logoutAccepted, closed;
    private TdVault.Credentials credentials;
    State state(){return state;}
    boolean busy(){return busy;}
    int errorCode(){return errorCode;}
    static boolean unlocked(Context c){
        KeyguardManager k=c.getSystemService(KeyguardManager.class);
        return k!=null&&k.isDeviceSecure()&&!DeviceActions.locked(c);
    }
    void visible(boolean on){foreground=on;if(!on){backgroundAt=SystemClock.elapsedRealtime();if(state==State.READY&&!TdHandsFree.keep(ctx)){queue.clear();queue.add(()->{messages.reset(client);closeNative(false);});}}}
    synchronized boolean start(Context c,int id,String hash,boolean resume){
        if(!BuildConfig.TELEGRAM_ENABLED||running||!foreground||!unlocked(c)||!CommandStore.editable()||(!resume&&!TdVault.valid(id,hash)))return false;
        ctx=c.getApplicationContext();running=true;busy=true;state=State.STARTING;errorCode=0;logout=false;logoutAccepted=false;closed=false;client=0;pending="";connectionReady=false;privacyStop=false;queue.clear();
        worker.execute(()->loop(id,hash,resume));return true;
    }
    private void loop(int id,String hash,boolean resume){
        try{
            credentials=resume?TdVault.load(ctx):TdVault.create(ctx,id,hash);
            requireOk(JsonClient.execute(obj("setLogVerbosityLevel").put("new_verbosity_level",0).toString()));
            requireOk(JsonClient.execute(obj("setLogStream").put("log_stream",obj("logStreamEmpty")).toString()));
            client=JsonClient.createClientId();
            JsonClient.send(client,obj("getAuthorizationState").toString());
            busy=false;
            while(!closed){
                if(!screenInteractive()||!unlocked(ctx))privacyStop=true;
                boolean background=state==State.READY&&TdHandsFree.keep(ctx);
                if((privacyStop||!screenInteractive()||!unlocked(ctx)||(!background&&(!CommandStore.editable()||(!foreground&&(state==State.READY||SystemClock.elapsedRealtime()-backgroundAt>120000L)))))&&state!=State.CLOSING)closeNative(false);
                TdHandsFree.maintain(ctx);
                if(inbox.active()&&!TdHandsFree.inboxMode())inbox.reset();
                if(!messageAllowed()&&messages.snapshot().phase!=TdMessages.Phase.EMPTY)messages.reset(client);
                Runnable r;while((r=queue.poll())!=null)r.run();
                messages.expire();
                if(!privacyStop&&inbox.active()&&messageAllowed()&&TdHandsFree.inboxMode()){
                    Object alertScope = TdHandsFree.alertScope();
                    inbox.tick();
                    var arrival = inbox.takeArrival();
                    if (arrival != null) voiceArrival(alertScope, () -> arrival.relevant(inbox.snapshot()));
                }
                String raw=JsonClient.receive(0.25);
                if(raw!=null){
                    JSONObject event=new JSONObject(raw);
                    if(event.optInt("@client_id",client)==client){
                        handle(event);
                        if("updateConnectionState".equals(event.optString("@type"))){JSONObject cs=event.optJSONObject("state");connectionReady=cs!=null&&"connectionStateReady".equals(cs.optString("@type"));inbox.connection(connectionReady);}
                        if(messageAllowed()&&TdHandsFree.inboxMode()){
                            inbox.event(event);
                        }else if(messageAllowed()){
                            Object alertScope = TdHandsFree.alertScope();
                            TdMessages.Snapshot before=messages.snapshot();messages.event(event);TdMessages.Snapshot after=messages.snapshot();
                            if(TdHandsFree.armed()&&"updateNewMessage".equals(event.optString("@type"))&&after.chat==before.chat&&after.id!=0&&after.id!=before.id){
                                long chat = after.chat, message = after.id;
                                voiceArrival(alertScope, () -> {
                                    var current = messages.snapshot();
                                    return current.chat == chat && current.id == message;
                                });
                            }
                        }
                    }
                }
                if(!pending.isEmpty()&&SystemClock.elapsedRealtime()-sentAt>90000L){
                    if(state==State.CLOSING)throw new IllegalStateException();
                    closeNative(false);errorCode=-2;
                }
            }
            if(logout&&logoutAccepted)TdVault.erase(ctx);
            state=errorCode==0?State.IDLE:State.ERROR;
        }catch(Exception|LinkageError ex){
            errorCode=-1;state=State.ERROR;
            // Do not create a second native client if the previous one could not be closed.
            if(client!=0&&!closed){
                try{
                    JsonClient.send(client,obj("close").toString());
                    long end=SystemClock.elapsedRealtime()+15000;
                    while(!closed&&SystemClock.elapsedRealtime()<end){
                        String raw=JsonClient.receive(0.25);
                        if(raw!=null){
                            JSONObject event=new JSONObject(raw);
                            if(event.optInt("@client_id",client)==client&&"updateAuthorizationState".equals(event.optString("@type"))){
                                JSONObject a=event.optJSONObject("authorization_state");
                                closed=a!=null&&"authorizationStateClosed".equals(a.optString("@type"));
                            }
                        }
                    }
                }catch(Exception|LinkageError ignored){}
            }
        }finally{
            TdHandsFree.end(ctx);inbox.reset();messages.reset(0);
            if(credentials!=null)credentials.clear();credentials=null;queue.clear();busy=false;
            if(client==0||closed)running=false;
        }
    }
    private static void requireOk(String response)throws Exception{
        if(response==null||!"ok".equals(new JSONObject(response).optString("@type")))throw new IllegalStateException();
    }
    private static JSONObject obj(String type)throws org.json.JSONException{return new JSONObject().put("@type",type);}
    private void request(JSONObject request)throws Exception{
        pending=UUID.randomUUID().toString();sentAt=SystemClock.elapsedRealtime();busy=true;errorCode=0;
        JsonClient.send(client,request.put("@extra",pending).toString());
    }
    private void parameters()throws Exception{
        File dir=TdVault.db(ctx);if(!dir.isDirectory()&&!dir.mkdirs())throw new java.io.IOException();
        File media=new File(dir,"files");if(!media.isDirectory()&&!media.mkdirs())throw new java.io.IOException();
        request(obj("setTdlibParameters").put("use_test_dc",false)
            .put("database_directory",dir.getAbsolutePath()).put("files_directory",media.getAbsolutePath())
            .put("database_encryption_key",Base64.encodeToString(credentials.databaseKey,Base64.NO_WRAP))
            .put("use_file_database",false).put("use_chat_info_database",false).put("use_message_database",false)
            .put("use_secret_chats",false).put("api_id",credentials.id).put("api_hash",credentials.hash)
            .put("system_language_code","ru").put("device_model","JARVIS Android")
            .put("system_version",android.os.Build.VERSION.RELEASE).put("application_version","2.4 TDLib Beta 5.0.4"));
    }
    private void handle(JSONObject event)throws Exception{
        String type=event.optString("@type");
        if(!pending.isEmpty()&&pending.equals(event.optString("@extra"))){
            pending="";busy=false;
            if("error".equals(type)){
                errorCode=event.optInt("code",-1);
                if(state==State.PARAMETERS){int code=errorCode;closeNative(false);errorCode=code;}
                else if(state==State.CLOSING){int code=errorCode;logout=false;logoutAccepted=false;request(obj("close"));errorCode=code;}
            }else if("ok".equals(type)&&logout)logoutAccepted=true;
        }
        JSONObject auth="updateAuthorizationState".equals(type)?event.optJSONObject("authorization_state"):type.startsWith("authorizationState")?event:null;
        if(auth==null)return;
        String next=auth.optString("@type");
        if("authorizationStateClosed".equals(next)){closed=true;return;}
        if(state==State.CLOSING){if("authorizationStateLoggingOut".equals(next))logoutAccepted=logout;return;}
        switch(next){
            case "authorizationStateWaitTdlibParameters":
                if(state!=State.PARAMETERS){state=State.PARAMETERS;parameters();}break;
            case "authorizationStateWaitPhoneNumber": state=State.PHONE;break;
            case "authorizationStateWaitCode":state=State.CODE;break;
            case "authorizationStateWaitPassword":state=State.PASSWORD;break;
            case "authorizationStateWaitEmailAddress":state=State.EMAIL;break;
            case "authorizationStateWaitEmailCode":state=State.EMAIL_CODE;break;
            case "authorizationStateReady":state=State.READY;L.i("TD_AUTH_READY");break;
            case "authorizationStateLoggingOut":case "authorizationStateClosing":state=State.CLOSING;break;
            default:state=State.UNSUPPORTED;break;
        }
    }
    static boolean validInput(State s,String value){
        if(value==null)return false;
        switch(s){
            case PHONE:return value.matches("\\+[1-9][0-9]{6,14}");
            case CODE:case EMAIL_CODE:return value.matches("[0-9]{3,12}");
            case PASSWORD:return !value.isEmpty()&&value.length()<=256;
            case EMAIL:return value.length()<=254&&value.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
            default:return false;
        }
    }
    synchronized boolean submit(State expected,String value){
        if(!running||busy||state!=expected||!foreground||!unlocked(ctx)||!validInput(expected,value))return false;
        busy=true;
        queue.add(()->{
            if(state!=expected||!foreground||!unlocked(ctx)||!CommandStore.editable()){busy=false;return;}
            try{
                JSONObject q;
                switch(expected){
                    case PHONE:q=obj("setAuthenticationPhoneNumber").put("phone_number",value);break;
                    case CODE:q=obj("checkAuthenticationCode").put("code",value);break;
                    case PASSWORD:q=obj("checkAuthenticationPassword").put("password",value);break;
                    case EMAIL:q=obj("setAuthenticationEmailAddress").put("email_address",value);break;
                    case EMAIL_CODE:q=obj("checkAuthenticationEmailCode").put("code",obj("emailAddressAuthenticationCode").put("code",value));break;
                    default:busy=false;return;
                }
                request(q);
            }catch(Exception|LinkageError ex){errorCode=-1;busy=false;}
        });return true;
    }
    synchronized boolean disconnect(boolean signOut){
        if(!running||state==State.CLOSING||(signOut&&(state!=State.READY||busy||!foreground||!unlocked(ctx))))return false;
        queue.add(()->closeNative(signOut));return true;
    }
    private void closeNative(boolean signOut){
        if(state==State.CLOSING)return;
        TdHandsFree.end(ctx);inbox.reset();messages.reset(client);state=State.CLOSING;logout=signOut;
        try{request(obj(signOut?"logOut":"close"));}
        catch(Exception|LinkageError ex){errorCode=-1;}
    }
    boolean canErase(){return !running;}
}
