package com.desmond.gptwake;

import android.app.Activity;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;

/** An explicit local touch is required after voice confirmation. */
public final class TdSendReviewActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private String token;
    private TextView detail;
    private final Runnable poll=new Runnable(){@Override public void run(){
        if(TdHandsFree.inspect(TdSendReviewActivity.this,token)==null){finish();return;}
        ui.postDelayed(this,100);
    }};
    @Override public void onCreate(Bundle state){
        super.onCreate(state);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        token=getIntent().getStringExtra("token");TdHandsFree.Review r=TdHandsFree.inspect(this,token);
        if(r==null){finish();return;}
        ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(24*getResources().getDisplayMetrics().density);root.setPadding(p,p,p,p);
        TextView title=new TextView(this);title.setText(R.string.td_send_review);root.addView(title);
        detail=new TextView(this);detail.setText(r.message.title+"\n\n"+r.text);root.addView(detail);
        Button send=new Button(this);send.setText(R.string.td_send_now);send.setFilterTouchesWhenObscured(true);root.addView(send);
        send.setOnClickListener(v->{TdHandsFree.Review confirmed=TdHandsFree.consume(this,token);
            if(confirmed!=null)TdAuthorization.INSTANCE.sendHandsFree(confirmed);finish();});
        Button cancel=new Button(this);cancel.setText(R.string.editor_cancel);root.addView(cancel);
        cancel.setOnClickListener(v->{TdHandsFree.cancelIfCurrent(this,token);finish();});
        scroll.addView(root);setContentView(scroll);
    }
    @Override protected void onResume(){super.onResume();ui.post(poll);}
    @Override protected void onPause(){ui.removeCallbacks(poll);TdHandsFree.cancelIfCurrent(this,token);if(detail!=null)detail.setText("");super.onPause();finish();}
}
