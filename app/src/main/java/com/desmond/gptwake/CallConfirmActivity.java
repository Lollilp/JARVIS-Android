package com.desmond.gptwake;
import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.*;

public final class CallConfirmActivity extends Activity {
    private String token;
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        token=getIntent().getStringExtra("token");
        String number=CallOffer.inspect(this,token);
        if(number==null){finish();return;}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);root.setPadding(pad,pad,pad,pad);
        TextView text=new TextView(this);text.setText(getString(R.string.call_confirm,number));root.addView(text);
        Button dial=new Button(this);dial.setText(R.string.call_dial);root.addView(dial);
        dial.setOnClickListener(v->{if(!CallOffer.dial(this,token))Toast.makeText(this,R.string.call_unavailable,Toast.LENGTH_SHORT).show();finish();});
        Button cancel=new Button(this);cancel.setText(R.string.editor_cancel);root.addView(cancel);
        cancel.setOnClickListener(v->{CallOffer.cancelIfCurrent(this,token);finish();});
        setContentView(root);
    }
    @Override protected void onResume(){super.onResume();if(CallOffer.inspect(this,token)==null)finish();}
    @Override protected void onStop(){super.onStop();CallOffer.cancelIfCurrent(this,token);finish();}
}
