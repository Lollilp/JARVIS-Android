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
    private Button submit;
    private TdAuthorization.State shown;
    private boolean shownVault;
    private final Runnable tick=new Runnable(){public void run(){
        if(root==null||!TdAuthorization.unlocked(TdAccountActivity.this)){clear();finish();return;}
        TdAuthorization.State state=auth.state();
        boolean vault=TdVault.exists(TdAccountActivity.this);
        if(state!=shown||vault!=shownVault)render();
        if(status!=null)status.setText(getString(auth.busy()?R.string.td_wait:R.string.td_status,state.name())+
            (auth.errorCode()==0?"":(" · "+getString(R.string.td_error,auth.errorCode()))));
        if(submit!=null)submit.setEnabled(!auth.busy());
        handler.postDelayed(this,250);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(!TdAuthorization.unlocked(this)){Toast.makeText(this,R.string.td_lock,Toast.LENGTH_LONG).show();finish();return;}
        ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(20*getResources().getDisplayMetrics().density);root.setPadding(p,p,p,p);
        scroll.addView(root);setContentView(scroll);render();
    }
    @Override public void onResume(){super.onResume();if(root==null)return;auth.visible(true);handler.removeCallbacks(tick);handler.post(tick);}
    @Override public void onPause(){handler.removeCallbacks(tick);clear();auth.visible(false);super.onPause();}
    private void clear(){for(EditText x:new EditText[]{id,hash,input})if(x!=null)x.setText("");}
    private TextView label(int res){TextView v=new TextView(this);v.setText(res);root.addView(v);return v;}
    private EditText field(int hint,int type){
        EditText v=new EditText(this);v.setHint(hint);v.setInputType(type);v.setSingleLine(true);
        v.setSaveEnabled(false);v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        v.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        v.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});root.addView(v);return v;
    }
    private Button button(int res,Runnable action){Button b=new Button(this);b.setText(res);b.setOnClickListener(v->action.run());root.addView(b);return b;}
    private void toast(){Toast.makeText(this,R.string.td_invalid,Toast.LENGTH_SHORT).show();}
    private void render(){
        clear();root.removeAllViews();id=null;hash=null;input=null;submit=null;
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
