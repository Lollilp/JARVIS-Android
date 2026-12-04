package com.desmond.gptwake;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

/** Explicit, private draft review. Telegram owns actual delivery. */
public final class TelegramConfirmActivity extends Activity {
    private String token;
    private EditText draft;
    private Button dictate;
    private TextView status;
    private String dictation;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable poll=new Runnable(){
        @Override public void run(){
            if(TelegramOffer.inspect(TelegramConfirmActivity.this,token)==null){finish();return;}
            if(dictation!=null){
                String text=TelegramOffer.takeDictation(TelegramConfirmActivity.this,token,dictation);
                if(text!=null){
                    dictation=null;dictate.setText(R.string.telegram_dictate);
                    if(!text.isEmpty()){
                        if(draft.length()>0)draft.append(" ");
                        draft.append(text);
                        status.setText(R.string.telegram_dictation_ready);
                    }else status.setText(R.string.telegram_dictation_failed);
                }
            }
            ui.postDelayed(this,100);
        }
    };
    private void stopDictation(){
        TelegramOffer.cancelDictation(dictation);dictation=null;
        if(dictate!=null)dictate.setText(R.string.telegram_dictate);
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        token=getIntent().getStringExtra("token");
        String target=TelegramOffer.inspect(this,token);
        if(target==null){finish();return;}
        ScrollView scroll=new ScrollView(this);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);root.setPadding(pad,pad,pad,pad);
        TelegramInbox.Message incoming=TelegramOffer.replyMessage(this,token);
        if(target.isEmpty()&&incoming==null){TelegramOffer.cancelIfCurrent(this,token);finish();return;}
        TextView heading=new TextView(this);heading.setText(getString(incoming==null?R.string.telegram_confirm:R.string.inbox_reply_heading,incoming==null?target:incoming.sender));root.addView(heading);
        if(incoming!=null){TextView original=new TextView(this);original.setText(incoming.text);root.addView(original);}
        draft=new EditText(this);
        draft.setHint(R.string.telegram_draft);
        draft.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        draft.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        draft.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        draft.setSaveEnabled(false);
        draft.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TelegramTargets.MAX_DRAFT)});
        draft.setMinLines(3);root.addView(draft);
        dictate=new Button(this);dictate.setText(R.string.telegram_dictate);root.addView(dictate);
        status=new TextView(this);root.addView(status);
        dictate.setOnClickListener(v->{
            if(dictation!=null){stopDictation();status.setText(R.string.telegram_dictation_failed);return;}
            dictation=TelegramOffer.armDictation(this,token);
            if(dictation==null){status.setText(R.string.telegram_dictation_failed);return;}
            dictate.setText(R.string.editor_cancel);
            status.setText(R.string.telegram_dictating);
        });
        Button read=new Button(this);read.setText(R.string.inbox_read_draft);root.addView(read);
        read.setOnClickListener(v->{
            stopDictation(); WakeController ctl=WakeService.controller();
            if(ctl!=null&&draft.length()>0)ctl.readTelegramDraft(this,token,draft.getText().toString());
        });
        Button open=new Button(this);open.setText(incoming==null?R.string.telegram_open:R.string.inbox_send);root.addView(open);
        open.setOnClickListener(v->{
            if(incoming!=null&&draft.getText().toString().trim().isEmpty()){status.setText(R.string.inbox_empty_reply);return;}
            stopDictation();
            if(!TelegramOffer.open(this,token,draft.getText().toString()))
                Toast.makeText(this,R.string.telegram_unavailable,Toast.LENGTH_SHORT).show();
            finish();
        });
        Button cancel=new Button(this);cancel.setText(R.string.editor_cancel);root.addView(cancel);
        cancel.setOnClickListener(v->{TelegramOffer.cancelIfCurrent(this,token);finish();});
        scroll.addView(root);setContentView(scroll);
    }
    @Override protected void onResume(){
        super.onResume();
        if(TelegramOffer.inspect(this,token)==null)finish();
        else {ui.removeCallbacks(poll);ui.post(poll);}
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);
        if(!focus)stopDictation();
    }
    @Override protected void onStop(){
        ui.removeCallbacks(poll);stopDictation();
        super.onStop();TelegramOffer.cancelIfCurrent(this,token);
        if(draft!=null)draft.setText("");finish();
    }
}
