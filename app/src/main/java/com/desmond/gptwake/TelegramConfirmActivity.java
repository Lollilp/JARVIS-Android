package com.desmond.gptwake;

import android.app.Activity;
import android.os.Bundle;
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
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        token=getIntent().getStringExtra("token");
        String target=TelegramOffer.inspect(this,token);
        if(target==null){finish();return;}
        ScrollView scroll=new ScrollView(this);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);root.setPadding(pad,pad,pad,pad);
        TextView heading=new TextView(this);heading.setText(getString(R.string.telegram_confirm,target));root.addView(heading);
        draft=new EditText(this);
        draft.setHint(R.string.telegram_draft);
        draft.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        draft.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        draft.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        draft.setSaveEnabled(false);
        draft.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TelegramTargets.MAX_DRAFT)});
        draft.setMinLines(3);root.addView(draft);
        Button open=new Button(this);open.setText(R.string.telegram_open);root.addView(open);
        open.setOnClickListener(v->{
            if(!TelegramOffer.open(this,token,draft.getText().toString()))
                Toast.makeText(this,R.string.telegram_unavailable,Toast.LENGTH_SHORT).show();
            finish();
        });
        Button cancel=new Button(this);cancel.setText(R.string.editor_cancel);root.addView(cancel);
        cancel.setOnClickListener(v->{TelegramOffer.cancelIfCurrent(this,token);finish();});
        scroll.addView(root);setContentView(scroll);
    }
    @Override protected void onResume(){super.onResume();if(TelegramOffer.inspect(this,token)==null)finish();}
    @Override protected void onStop(){super.onStop();TelegramOffer.cancelIfCurrent(this,token);if(draft!=null)draft.setText("");finish();}
}
