package com.desmond.gptwake;

import android.os.SystemClock;
import org.drinkless.tdlib.JsonClient;
import org.json.*;

/** Worker-serialized, foreground-only, one explicitly selected personal chat. */
final class TdMessages {
    enum Phase { EMPTY, SEARCHING, LOADING, READY, SENDING, SUBMITTED, SENT, FAILED, UNAVAILABLE }
    static final class Snapshot {
        final long chat,id,revision; final String title,text; final Phase phase;
        Snapshot(long chat,long id,long revision,String title,String text,Phase phase){
            this.chat=chat;this.id=id;this.revision=revision;this.title=title;this.text=text;this.phase=phase;
        }
    }
    private volatile Snapshot snapshot=new Snapshot(0,0,0,"","",Phase.EMPTY);
    private long serial,chat,user,candidate,opened,read,submitted,deadline;
    private String title="",candidateTitle="",selectedUsername="",pending="",kind="";
    private int client;
    Snapshot snapshot(){return snapshot;}
    static boolean username(String s){return s!=null&&s.matches("@?[A-Za-z][A-Za-z0-9_]{3,31}");}
    static boolean draft(String s){return s!=null&&!s.trim().isEmpty()&&s.length()<=1024;}
    static boolean privateChat(JSONObject c){
        JSONObject t=c.optJSONObject("type");
        return "chat".equals(c.optString("@type"))&&c.optLong("id")!=0&&t!=null&&"chatTypePrivate".equals(t.optString("@type"))&&t.optLong("user_id")!=0;
    }
    static boolean regularUser(JSONObject u){
        JSONObject t=u.optJSONObject("type");
        return "user".equals(u.optString("@type"))&&t!=null&&"userTypeRegular".equals(t.optString("@type"));
    }
    static boolean activeUsername(JSONObject u,String name){
        JSONObject names=u.optJSONObject("usernames");JSONArray active=names==null?null:names.optJSONArray("active_usernames");
        if(active!=null)for(int i=0;i<active.length();i++)if(name.equalsIgnoreCase(active.optString(i)))return true;
        return false;
    }
    static String incoming(JSONObject m,long selected){
        if(m==null||selected==0||m.optLong("chat_id")!=selected||m.optLong("id")==0||
            m.optBoolean("is_outgoing",true)||!m.optBoolean("can_be_saved",false)||m.optBoolean("is_secret",false)||
            (m.has("restriction_info")&&!m.isNull("restriction_info"))||(m.has("ephemeral_content")&&!m.isNull("ephemeral_content"))||m.optInt("ephemeral_message_id",0)!=0||
            m.optDouble("self_destruct_in",0)>0||m.optDouble("auto_delete_in",0)>0||
            (m.has("self_destruct_type")&&!m.isNull("self_destruct_type")))return null;
        JSONObject c=m.optJSONObject("content");
        if(c==null||!"messageText".equals(c.optString("@type")))return null;
        JSONObject t=c.optJSONObject("text");if(t==null)return null;
        String s=t.optString("text","");return s.isEmpty()||s.length()>4096?null:s;
    }
    private static JSONObject q(String type)throws JSONException{return new JSONObject().put("@type",type);}
    private void publish(Phase phase,long id,String text){snapshot=new Snapshot(chat,id,++serial,title,text,phase);}
    private void phase(Phase phase){Snapshot s=snapshot;publish(phase,s.id,s.text);}
    private void fire(JSONObject request){JsonClient.send(client,request.toString());}
    private void req(String k,JSONObject request)throws JSONException{
        pending=java.util.UUID.randomUUID().toString();kind=k;deadline=SystemClock.elapsedRealtime()+30000;
        fire(request.put("@extra",pending));
    }
    synchronized void reset(int c){
        if(opened!=0&&client!=0){try{fire(q("closeChat").put("chat_id",opened));}catch(Exception|LinkageError ignored){}}
        client=c;chat=0;user=0;candidate=0;opened=0;read=0;submitted=0;title="";candidateTitle="";selectedUsername="";pending="";kind="";deadline=0;
        publish(Phase.EMPTY,0,"");
    }
    synchronized void select(int c,String name)throws Exception{
        reset(c);
        if(!username(name))return;
        selectedUsername=name.startsWith("@")?name.substring(1):name;
        publish(Phase.SEARCHING,0,"");
        req("search",q("searchPublicChat").put("username",selectedUsername));
    }
    synchronized void refresh()throws Exception{
        if(chat==0||!pending.isEmpty()||submitted!=0)return;
        publish(Phase.LOADING,0,"");req("history",q("getChatHistory").put("chat_id",chat).put("from_message_id",0).put("offset",0).put("limit",20).put("only_local",false));
    }
    synchronized void displayed(long id)throws Exception{
        if(chat==0||id==0||snapshot.id!=id||read==id)return;
        fire(q("viewMessages").put("chat_id",chat).put("message_ids",new JSONArray().put(id))
            .put("source",q("messageSourceChatHistory")).put("force_read",false));read=id;
    }
    synchronized boolean confirm(long c,long id,long revision,String text)throws Exception{
        Snapshot s=snapshot;
        if(!draft(text)||!pending.isEmpty()||submitted!=0||chat==0||c!=chat||s.revision!=revision||s.id!=id||
            !(s.phase==Phase.READY||s.phase==Phase.SENT||s.phase==Phase.FAILED))return false;
        JSONObject content=q("inputMessageText").put("text",q("formattedText").put("text",text.trim()).put("entities",new JSONArray()))
            .put("link_preview_options",q("linkPreviewOptions").put("is_disabled",true)).put("clear_draft",false);
        JSONObject request=q("sendMessage").put("chat_id",chat).put("input_message_content",content)
            .put("options",q("messageSendOptions").put("paid_message_star_count",0).put("allow_paid_broadcast",false));
        if(id!=0)request.put("reply_to",q("inputMessageReplyToMessage").put("message_id",id));
        phase(Phase.SENDING);req("send",request);return true;
    }
    synchronized void expire(){
        if(!pending.isEmpty()&&SystemClock.elapsedRealtime()>=deadline){
            boolean sending="send".equals(kind);pending="";kind="";
            if(sending){submitted=-1;phase(Phase.SUBMITTED);}else phase(Phase.UNAVAILABLE);
        }
    }
    synchronized void event(JSONObject event)throws Exception{
        String type=event.optString("@type");
        if(!pending.isEmpty()&&pending.equals(event.optString("@extra"))){
            String k=kind;pending="";kind="";
            if("error".equals(type)){phase(Phase.FAILED);return;}
            switch(k){
                case "search":
                    if(!privateChat(event)||event.optBoolean("has_protected_content",true)||event.optInt("message_auto_delete_time",-1)!=0){phase(Phase.UNAVAILABLE);return;}
                    candidate=event.optLong("id");user=event.optJSONObject("type").optLong("user_id");
                    candidateTitle=event.optString("title","");if(candidateTitle.isEmpty()){phase(Phase.UNAVAILABLE);return;}
                    req("user",q("getUser").put("user_id",user));return;
                case "user":
                    if(!regularUser(event)||event.optLong("id")!=user||event.optLong("paid_message_star_count",-1)!=0||!event.optBoolean("have_access",false)||(event.has("restriction_info")&&!event.isNull("restriction_info"))||!activeUsername(event,selectedUsername)){phase(Phase.UNAVAILABLE);return;}
                    chat=candidate;title=candidateTitle+" (@"+selectedUsername+")";opened=chat;
                    fire(q("openChat").put("chat_id",chat));refresh();return;
                case "history":
                    if(!"messages".equals(type)){phase(Phase.UNAVAILABLE);return;}
                    JSONArray a=event.optJSONArray("messages");
                    if(a!=null)for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);String text=incoming(m,chat);
                        if(text!=null){long id=m.optLong("id");if(snapshot.id>id)phase(Phase.READY);else publish(Phase.READY,id,text);return;}}
                    if(snapshot.id!=0)phase(Phase.READY);else publish(Phase.READY,0,"");return;
                case "send":
                    if(!"message".equals(type)||event.optLong("chat_id")!=chat){submitted=-1;phase(Phase.SUBMITTED);return;}
                    submitted=event.optLong("id");
                    JSONObject sending=event.optJSONObject("sending_state");
                    if(sending==null){submitted=0;phase(Phase.SENT);}
                    else if("messageSendingStateFailed".equals(sending.optString("@type"))){submitted=0;phase(Phase.FAILED);}
                    else{if(submitted==0)submitted=-1;phase(Phase.SUBMITTED);}
                    return;
                default:return;
            }
        }
        if(chat==0)return;
        if("updateUser".equals(type)){
            JSONObject u=event.optJSONObject("user");
            if(u!=null&&u.optLong("id")==user&&(!regularUser(u)||u.optLong("paid_message_star_count",-1)!=0||!activeUsername(u,selectedUsername)||(u.has("restriction_info")&&!u.isNull("restriction_info"))))reset(client);
        }else if("updateChatTitle".equals(type)&&event.optLong("chat_id")==chat){
            if(!candidateTitle.equals(event.optString("title","")))reset(client);
        }else if("updateChatMessageAutoDeleteTime".equals(type)&&event.optLong("chat_id")==chat&&event.optInt("message_auto_delete_time",-1)!=0){
            reset(client);
        }else if("updateNewMessage".equals(type)){
            JSONObject m=event.optJSONObject("message");
            String text=incoming(m,chat);
            if(text!=null&&m.optLong("id")>snapshot.id){
                Phase ph=snapshot.phase;
                if(ph!=Phase.SENDING&&ph!=Phase.SUBMITTED)ph=Phase.READY;
                publish(ph,m.optLong("id"),text);
            }
        }else if("updateDeleteMessages".equals(type)&&event.optLong("chat_id")==chat){
            JSONArray ids=event.optJSONArray("message_ids");
            if(ids!=null)for(int i=0;i<ids.length();i++)if(ids.optLong(i)==snapshot.id){publish(snapshot.phase,0,"");break;}
        }else if("updateMessageContent".equals(type)&&event.optLong("chat_id")==chat&&event.optLong("message_id")==snapshot.id){
            publish(snapshot.phase,0,""); // fail closed on edits; refresh explicitly
        }else if("updateChatHasProtectedContent".equals(type)&&event.optLong("chat_id")==chat&&event.optBoolean("has_protected_content"))reset(client);
        else if(("updateMessageSendSucceeded".equals(type)||"updateMessageSendFailed".equals(type))&&submitted!=0){
            JSONObject m=event.optJSONObject("message");
            if(m!=null&&m.optLong("chat_id")==chat&&event.optLong("old_message_id")==submitted){
                submitted=0;phase("updateMessageSendSucceeded".equals(type)?Phase.SENT:Phase.FAILED);
            }
        }
    }
}
