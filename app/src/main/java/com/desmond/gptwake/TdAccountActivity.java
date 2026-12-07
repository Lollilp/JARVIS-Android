package com.desmond.gptwake;

import android.app.*;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

/** No secrets in saved state, intents, logs, clipboard automation or command exports. */
public final class TdAccountActivity extends Activity {
    private final TdAuthorization auth=TdAuthorization.INSTANCE;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private EditText id,hash,input;
    private TextView status;
    private Button submit,dictate,send;
    private EditText username,draft;
    private TextView incoming,chatStatus;
    private TdMessages.Snapshot displayed;
    private TdVoiceDraft voice;
    private long visibleChat,readRequested;
    private boolean confirming;
    private AlertDialog confirmation;
    private TdAuthorization.State shown;
    private boolean shownVault,startingHandsFree;
    private long startDeadline;
    private final Runnable tick=new Runnable(){public void run(){
        if(root==null||!TdAuthorization.unlocked(TdAccountActivity.this)){clear();clearMessages();finish();return;}
        if(startingHandsFree){
            WakeController ctl=WakeService.controller();
            if(TdHandsFree.armed()&&WakeService.isForegroundNow()&&ctl!=null&&ctl.state()==WakeController.State.KWS_LISTENING){
                startingHandsFree=false;finish();return;
            }
            if(!TdHandsFree.armed()||SystemClock.elapsedRealtime()>=startDeadline||(ctl!=null&&ctl.state()==WakeController.State.ERROR)){
                abortHandsFree();Toast.makeText(TdAccountActivity.this,R.string.hf_start_failed,Toast.LENGTH_LONG).show();finish();return;
            }
            handler.postDelayed(this,250);return;
        }
        TdAuthorization.State state=auth.state();
        boolean vault=TdVault.exists(TdAccountActivity.this);
        if(state!=shown||vault!=shownVault)render();
        if(status!=null)status.setText(getString(auth.busy()?R.string.td_wait:R.string.td_status,state.name())+
            (auth.errorCode()==0?"":(" · "+getString(R.string.td_error,auth.errorCode()))));
        if(submit!=null)submit.setEnabled(!auth.busy());
        if(state==TdAuthorization.State.READY)updateMessages();
        handler.postDelayed(this,250);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(!BuildConfig.TELEGRAM_ENABLED){finish();return;}
        if(!TdAuthorization.unlocked(this)){Toast.makeText(this,R.string.td_lock,Toast.LENGTH_LONG).show();finish();return;}
        ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(20*getResources().getDisplayMetrics().density);root.setPadding(p,p,p,p);
        scroll.addView(root);setContentView(scroll);render();
    }
    @Override public void onResume(){super.onResume();if(root==null)return;auth.visible(true);handler.removeCallbacks(tick);handler.post(tick);}
    @Override public void onPause(){handler.removeCallbacks(tick);if(startingHandsFree)abortHandsFree();clear();clearMessages();auth.visible(false);super.onPause();}
    private void abortHandsFree(){startingHandsFree=false;TdHandsFree.end(this);auth.disconnect(false);stopService(new android.content.Intent(this,WakeService.class));}
    private void startHandsFree(TdMessages.Snapshot selected){
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED||WakeWordStore.read(this).language!=WakeLanguage.RUSSIAN||Cfg.evalMode){Toast.makeText(this,R.string.hf_requirements,Toast.LENGTH_LONG).show();return;}
        if(selected==null){if(!TdHandsFree.armInbox(this)){toast();return;}auth.enableInbox();}
        else if(!TdHandsFree.arm(this,selected)){toast();return;}
        startingHandsFree=true;startDeadline=SystemClock.elapsedRealtime()+55000;
        clearMessages();root.removeAllViews();label(R.string.hf_starting);button(R.string.editor_cancel,()->{abortHandsFree();finish();});
        try{startForegroundService(new android.content.Intent(this,WakeService.class));}
        catch(RuntimeException ex){abortHandsFree();Toast.makeText(this,R.string.hf_start_failed,Toast.LENGTH_LONG).show();finish();}
    }
    private void clear(){for(EditText x:new EditText[]{id,hash,input})if(x!=null)x.setText("");}
    private TextView label(int res){TextView v=new TextView(this);v.setText(res);root.addView(v);return v;}
    private EditText field(int hint,int type){
        EditText v=new EditText(this);v.setHint(hint);v.setInputType(type);v.setSingleLine(true);
        v.setSaveEnabled(false);v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        v.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        v.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});root.addView(v);return v;
    }
    private Button button(int res,Runnable action){Button b=new Button(this);b.setText(res);b.setOnClickListener(v->action.run());root.addView(b);return b;}
    private void clearMessages(){
        if(voice!=null){voice.cancel();voice=null;}
        if(confirmation!=null){confirmation.dismiss();confirmation=null;}confirming=false;
        if(draft!=null)draft.setText("");if(username!=null)username.setText("");if(incoming!=null)incoming.setText("");if(chatStatus!=null)chatStatus.setText("");displayed=null;readRequested=0;
    }
    private void messagePanel(){
        label(R.string.inbox_help);
        button(R.string.inbox_enable,()->{
            if(!hasWindowFocus()||voice!=null||confirming){toast();return;}
            new AlertDialog.Builder(this).setMessage(R.string.inbox_consent).setNegativeButton(R.string.editor_cancel,null)
                .setPositiveButton(R.string.inbox_enable,(d,w)->startHandsFree(null)).show();
        });
        label(R.string.td_message_privacy);
        username=field(R.string.td_username,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        button(R.string.td_select_chat,()->{String name=username.getText().toString().trim();if(!hasWindowFocus()||!TdMessages.username(name)){toast();return;}clearMessages();auth.selectChat(name);});
        button(R.string.td_clear_chat,()->{clearMessages();auth.clearChat();});
        button(R.string.td_refresh_chat,()->auth.refreshMessages());
        button(R.string.hf_enable,()->{
            TdMessages.Snapshot selected=auth.messages();
            if(!hasWindowFocus()||voice!=null||!TdHandsFree.ready(selected)||displayed==null||!TdHandsFree.same(selected,displayed)){toast();return;}
            new AlertDialog.Builder(this).setMessage(R.string.hf_enable_help).setNegativeButton(R.string.editor_cancel,null)
                .setPositiveButton(R.string.hf_enable,(d,w)->{startHandsFree(selected);}).show();
        });
        chatStatus=label(R.string.td_wait);incoming=new TextView(this);incoming.setTextIsSelectable(false);root.addView(incoming);
        draft=field(R.string.telegram_draft,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        draft.setSingleLine(false);draft.setMinLines(3);draft.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(1024)});
        dictate=button(R.string.telegram_dictate,()->{
            if(voice!=null){voice.cancel();voice=null;dictate.setText(R.string.telegram_dictate);return;}
            if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){Toast.makeText(this,R.string.td_mic_permission,Toast.LENGTH_LONG).show();return;}
            TdMessages.Snapshot m=auth.messages();if(m.chat==0||!hasWindowFocus())return;
            TdVoiceDraft v=new TdVoiceDraft();voice=v;dictate.setText(R.string.td_voice_loading);
            if(!v.start(this,text->{if(voice!=v)return;voice=null;dictate.setText(R.string.telegram_dictate);if(auth.messages().chat==m.chat&&auth.state()==TdAuthorization.State.READY&&hasWindowFocus()&&!text.isEmpty()){if(draft.length()>0)draft.append(" ");draft.append(text);}else Toast.makeText(this,R.string.telegram_dictation_failed,Toast.LENGTH_SHORT).show();},()->{if(voice==v)dictate.setText(R.string.td_voice_recording);})){voice=null;dictate.setText(R.string.telegram_dictate);toast();}
        });
        send=button(R.string.td_send_review,()->{
            TdMessages.Snapshot m=auth.messages();String text=draft.getText().toString().trim();
            if(!hasWindowFocus()||!TdMessages.draft(text)||m.chat==0||displayed==null||displayed.revision!=m.revision||voice!=null||confirming){toast();return;}
            confirming=true;
            confirmation=new AlertDialog.Builder(this).setTitle(R.string.td_send_review).setMessage(m.title+"\\n\\n"+text)
                .setNegativeButton(R.string.editor_cancel,null).setPositiveButton(R.string.td_send_now,(d,w)->{
                    if(!TdAuthorization.unlocked(this)||auth.state()!=TdAuthorization.State.READY||isFinishing()){toast();return;}
                    auth.sendConfirmed(m.chat,m.id,m.revision,text);draft.setText("");
                }).create();
            confirmation.setOnDismissListener(d->{confirmation=null;confirming=false;});
            confirmation.show();if(confirmation.getWindow()!=null)confirmation.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        });
    }
    private void updateMessages(){
        if(chatStatus==null)return;TdMessages.Snapshot m=auth.messages();
        if(visibleChat!=m.chat){visibleChat=m.chat;readRequested=0;if(draft!=null)draft.setText("");if(voice!=null){voice.cancel();voice=null;}if(confirmation!=null)confirmation.dismiss();}
        if(displayed==null||displayed.revision!=m.revision){
            if(confirmation!=null)confirmation.dismiss();displayed=m;
            chatStatus.setText(m.title+" · "+getString(R.string.td_chat_state,m.phase.name()));incoming.setText(m.text);
        }
        if(m.id!=0&&readRequested!=m.id&&hasWindowFocus()){auth.messageDisplayed(m.id);readRequested=m.id;}
        boolean ready=m.chat!=0&&(m.phase==TdMessages.Phase.READY||m.phase==TdMessages.Phase.SENT||m.phase==TdMessages.Phase.FAILED);
        dictate.setEnabled(ready||voice!=null);send.setEnabled(ready&&voice==null&&!confirming);
    }
    private void toast(){Toast.makeText(this,R.string.td_invalid,Toast.LENGTH_SHORT).show();}
    private void render(){
        clear();clearMessages();root.removeAllViews();id=null;hash=null;input=null;submit=null;username=null;draft=null;incoming=null;chatStatus=null;dictate=null;send=null;displayed=null;visibleChat=0;
        shown=auth.state();shownVault=TdVault.exists(this);
        label(R.string.td_account_title);label(R.string.td_account_help);status=label(R.string.td_wait);
        switch(shown){
            case IDLE:case ERROR:
                if(shownVault){
                    submit=button(R.string.td_resume,()->{if(!auth.start(this,0,"",true))toast();});
                }else{
                    id=field(R.string.td_api_id,InputType.TYPE_CLASS_NUMBER);
                    hash=field(R.string.td_api_hash,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
                    submit=button(R.string.td_connect,()->{
                        try{int n=Integer.parseInt(id.getText().toString().trim());String h=hash.getText().toString().trim();
                            if(auth.start(this,n,h,false))clear();else toast();}
                        catch(NumberFormatException ex){toast();}
                    });
                }
                button(R.string.td_erase,()->new AlertDialog.Builder(this).setMessage(R.string.td_erase_warning)
                    .setNegativeButton(R.string.editor_cancel,null).setPositiveButton(R.string.td_erase,(d,w)->{
                        if(!auth.canErase()){toast();return;}
                        try{TdVault.erase(this);render();}catch(Exception ex){toast();}
                    }).show());
                break;
            case PHONE:case CODE:case PASSWORD:case EMAIL:case EMAIL_CODE:
                TdAuthorization.State expected=shown;
                int hint=expected==TdAuthorization.State.PHONE?R.string.td_phone:expected==TdAuthorization.State.PASSWORD?R.string.td_password:
                    expected==TdAuthorization.State.EMAIL?R.string.td_email:R.string.td_code;
                int type=expected==TdAuthorization.State.PHONE?InputType.TYPE_CLASS_PHONE:expected==TdAuthorization.State.EMAIL?
                    InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS:InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD;
                input=field(hint,type);
                submit=button(R.string.td_continue,()->{
                    String v=input.getText().toString();if(expected!=TdAuthorization.State.PASSWORD)v=v.trim();
                    if(auth.submit(expected,v))clear();else toast();
                });
                break;
            case READY:
                label(R.string.td_ready);
                messagePanel();
                button(R.string.td_logout,()->new AlertDialog.Builder(this).setMessage(R.string.td_logout_warning)
                    .setNegativeButton(R.string.editor_cancel,null).setPositiveButton(R.string.td_logout,(d,w)->{if(!auth.disconnect(true))toast();}).show());
                break;
            case UNSUPPORTED:label(R.string.td_unsupported);break;
            default:break;
        }
        if(shown!=TdAuthorization.State.IDLE&&shown!=TdAuthorization.State.ERROR)
            button(R.string.td_disconnect,()->auth.disconnect(false));
        button(R.string.editor_cancel,()->{auth.disconnect(false);finish();});
    }
}
