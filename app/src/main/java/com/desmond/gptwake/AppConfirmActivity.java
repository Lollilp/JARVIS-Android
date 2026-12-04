package com.desmond.gptwake;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Visible confirmation; no exported component or lock-screen bypass. */
public final class AppConfirmActivity extends Activity {
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        String token=getIntent().getStringExtra("token");
        String target=AppOffer.inspect(this,token);
        if(target==null){Toast.makeText(this,R.string.system_app_unavailable,Toast.LENGTH_SHORT).show();finish();return;}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);root.setPadding(pad,pad,pad,pad);
        TextView text=new TextView(this);
        String label=target;
        for(SystemControl.App app:SystemControl.apps(this))if(app.packageName.equals(target)){label=app.label;break;}
        text.setText(getString(R.string.system_app_confirm,label));root.addView(text);
        Button open=new Button(this);open.setText(R.string.device_open);root.addView(open);
        open.setOnClickListener(v->{if(!AppOffer.launch(this,token))Toast.makeText(this,R.string.system_app_unavailable,Toast.LENGTH_SHORT).show();finish();});
        Button cancel=new Button(this);cancel.setText(R.string.editor_cancel);root.addView(cancel);
        cancel.setOnClickListener(v->{if(AppOffer.inspect(this,token)!=null)AppOffer.cancel(this);finish();});
        setContentView(root);
    }
}
