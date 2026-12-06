package com.desmond.gptwake;

import android.os.SystemClock;
import java.util.*;
import org.drinkless.tdlib.JsonClient;
import org.json.*;

/** Worker-owned transient chat metadata only; no message text, history, read receipts or disk cache. */
final class TdInbox {
    static final int LIMIT=1000, PAGE_LIMIT=40;
    static final class Row {
        final long id;final String name;final int count;
        Row(long id,String name,int count){this.id=id;this.name=name;this.count=count;}
    }
    static final class Snapshot {
        final List<Row> rows;final long total;final boolean complete,connected,active;
        Snapshot(List<Row> rows,long total,boolean complete,boolean connected,boolean active){
            this.rows=Collections.unmodifiableList(rows);this.total=total;this.complete=complete;this.connected=connected;this.active=active;
        }
    }
    private static final Snapshot EMPTY=new Snapshot(Collections.emptyList(),0,false,false,false);
    private volatile Snapshot snapshot=EMPTY;
    Snapshot snapshot(){return snapshot;}
    private volatile String diagnostic="OFF";
    String diagnostic(){return diagnostic;}
    static boolean sameReport(Snapshot a,Snapshot b){
        if(a==b)return true;
        if(!b.active||!b.connected||a.complete!=b.complete||a.total!=b.total||a.rows.size()!=b.rows.size())return false;
        for(int i=0;i<a.rows.size();i++){Row x=a.rows.get(i),y=b.rows.get(i);if(x.id!=y.id||x.count!=y.count||!x.name.equals(y.name))return false;}
        return true;
    }
    private static final class Entry {
        long user;String title;int count,lists;boolean permitted;
    }
    private final Map<Long,Entry> chats=new HashMap<>();
    private final Map<Long,Boolean> users=new HashMap<>();
    private final Set<Long> known=new HashSet<>();
    private final LinkedHashSet<Long> missing=new LinkedHashSet<>();
    private final Map<Long,Integer> listHints=new HashMap<>();
    private boolean active,connected,partial,dirty,listed,resolveDirty,baselineReady;
    private final Map<Long, Integer> alertChanges = new LinkedHashMap<>();
    private final Set<Long> userRefs=new HashSet<>();
    record Arrival(Map<Long, Integer> previousCounts) {
        boolean relevant(Snapshot current) {
            if (!current.active || !current.connected) return false;
            for (Row row : current.rows) {
                Integer before = previousCounts.get(row.id);
                if (before != null && row.count > before) return true;
            }
            return false;
        }
    }
    Arrival takeArrival() {
        if (alertChanges.isEmpty()) return null;
        var arrival = new Arrival(Map.copyOf(alertChanges));
        alertChanges.clear();
        return arrival;
    }
    private int client,stage,pages;
    private long me,requested,deadline;
    private String pending="",kind="";
    private long nextRequest;
    static String name(String text){
        if(text==null)return "";
        String x=text.replaceAll("[\\p{Cc}\\p{Cf}]"," ").trim();
        int n=x.codePointCount(0,x.length());return n>100?x.substring(0,x.offsetByCodePoints(0,100)):x;
    }
    static int list(JSONObject list){
        if(list==null)return 0;
        switch(list.optString("@type")){case "chatListMain":return 1;case "chatListArchive":return 2;default:return 0;}
    }
    static int positions(JSONArray a){
        int mask=0;if(a!=null)for(int i=0;i<a.length();i++){
            JSONObject x=a.optJSONObject(i);if(x!=null&&!x.optString("order","0").equals("0"))mask|=list(x.optJSONObject("list"));
        }return mask;
    }
    static boolean chatAllowed(JSONObject c){
        return TdMessages.privateChat(c)&&!c.optBoolean("has_protected_content",true)&&c.optInt("message_auto_delete_time",-1)==0;
    }
    static boolean userAllowed(JSONObject u,long me){
        return me!=0&&u.optLong("id")!=me&&TdMessages.regularUser(u)&&u.optBoolean("have_access",false)&&
            (!u.has("restriction_info")||u.isNull("restriction_info"));
    }
    private static JSONObject q(String type)throws JSONException{return new JSONObject().put("@type",type);}
    void reset(){
        active=false;connected=false;partial=false;dirty=false;listed=false;resolveDirty=false;baselineReady=false;alertChanges.clear();userRefs.clear();client=0;stage=0;pages=0;me=0;requested=0;deadline=0;nextRequest=0;pending="";kind="";
        chats.clear();users.clear();known.clear();missing.clear();listHints.clear();snapshot=EMPTY;diagnostic="OFF";
    }
    void start(int c,boolean online){
        reset();client=c;active=true;connected=online;dirty=true;publish();
    }
    boolean active(){return active;}
    void connection(boolean online){if(active&&connected!=online){connected=online;dirty=true;if(!online)alertChanges.clear();}}
    private void chat(JSONObject c){
        if(c==null)return;
        long id=c.optLong("id");if(id==0)return;
        missing.remove(id);
        if(!known.contains(id)&&known.size()>=LIMIT){partial=true;dirty=true;return;}
        known.add(id);
        if(!TdMessages.privateChat(c)){if(chats.remove(id)!=null)dirty=true;return;}
        Entry x=new Entry();x.user=c.optJSONObject("type").optLong("user_id");x.title=name(c.optString("title",""));
        x.count=Math.max(0,c.optInt("unread_count",0));x.lists=positions(c.optJSONArray("positions"));
        JSONArray lists=c.optJSONArray("chat_lists");if(lists!=null)for(int i=0;i<lists.length();i++)x.lists|=list(lists.optJSONObject(i));
        Integer hint=listHints.remove(id);if(hint!=null)x.lists|=hint;
        x.permitted=chatAllowed(c);chats.put(id,x);if(userRefs.size()<LIMIT)userRefs.add(x.user);dirty=true;resolveDirty=true;
    }
    private void user(JSONObject u){
        if(u==null||me==0)return;long id=u.optLong("id");if(id==0||id==me||!userRefs.contains(id))return;
        boolean ok=userAllowed(u,me);Boolean old=users.put(id,ok);if(old==null||old!=ok){dirty=true;resolveDirty=true;}
    }
    private void req(String k,JSONObject request,long id)throws Exception{
        pending="inbox:"+UUID.randomUUID();kind=k;requested=id;deadline=SystemClock.elapsedRealtime()+30000;
        nextRequest=SystemClock.elapsedRealtime()+50;
        JsonClient.send(client,request.put("@extra",pending).toString());
    }
    private JSONObject which()throws JSONException{return q(stage<=2?"chatListMain":"chatListArchive");}
    private void fail(){
        partial=true;dirty=true;
        if("me".equals(kind)){stage=5;listed=true;}
        else if("load".equals(kind)){stage++;pages=0;}
        else if("list".equals(kind)){stage++;pages=0;}
        else if("chat".equals(kind)){missing.remove(requested);listHints.remove(requested);}
        else if("user".equals(kind))users.put(requested,false);
        pending="";kind="";
    }
    /** Invoked on the already existing TDLib receive loop; one request in flight, no polling API. */
    void tick()throws Exception{
        if(!active)return;
        long now=SystemClock.elapsedRealtime();
        if(!pending.isEmpty()&&now>=deadline)fail();
        if(pending.isEmpty()&&connected&&now>=nextRequest){
            if(stage==0)req("me",q("getMe"),0);
            else if(stage==1||stage==3){
                if(pages++>=PAGE_LIMIT){partial=true;stage++;pages=0;dirty=true;}
                else req("load",q("loadChats").put("chat_list",which()).put("limit",100),0);
            }else if(stage==2||stage==4)req("list",q("getChats").put("chat_list",which()).put("limit",LIMIT),0);
            else if(!missing.isEmpty()){long id=missing.iterator().next();req("chat",q("getChat").put("chat_id",id),id);}
            else if(me!=0&&(resolveDirty||!listed)){
                long id=0;for(Entry x:chats.values())if(x.count>0&&x.lists!=0&&x.permitted&&x.user!=me&&!users.containsKey(x.user)){id=x.user;break;}
                if(id!=0)req("user",q("getUser").put("user_id",id),id);
                else {resolveDirty=false;if(!listed){listed=true;dirty=true;}}
            }
        }
        if(dirty)publish();
        diagnostic="STAGE:"+stage+",ONLINE:"+(connected?1:0)+",KNOWN:"+known.size()+",PRIVATE:"+chats.size()+",ROWS:"+snapshot.rows.size()+",UNREAD:"+snapshot.total+",COMPLETE:"+(snapshot.complete?1:0)+",PENDING:"+(kind.isEmpty()?"NONE":kind);
    }
    private void publish(){
        List<Row> rows=new ArrayList<>();long count=0;boolean unknown=false;
        for(Map.Entry<Long,Entry> pair:chats.entrySet()){
            Entry x=pair.getValue();if(x.count==0||x.lists==0||!x.permitted||x.user==me)continue;
            Boolean ok=users.get(x.user);if(ok==null){unknown=true;continue;}
            if(!ok)continue;if(x.title.isEmpty()){unknown=true;continue;}
            rows.add(new Row(pair.getKey(),x.title,x.count));count+=x.count;
        }
        rows.sort(Comparator.comparingInt((Row r)->r.count).reversed().thenComparing(r->r.name).thenComparingLong(r->r.id));
        if (baselineReady && connected) {
            Map<Long, Integer> old = new HashMap<>();
            for (Row row : snapshot.rows) old.put(row.id, row.count);
            for (Row row : rows) {
                int before = old.getOrDefault(row.id, 0);
                if (row.count <= before) continue;
                if (alertChanges.containsKey(row.id) || alertChanges.size() < 8) {
                    alertChanges.merge(row.id, before, Math::min);
                }
            }
        }
        if(listed&&pending.isEmpty()&&missing.isEmpty()&&me!=0&&!unknown)baselineReady=true;
        snapshot=new Snapshot(rows,count,listed&&pending.isEmpty()&&missing.isEmpty()&&!partial&&!unknown&&me!=0&&connected,connected,active);dirty=false;
    }
    /** Returns true only on a verified unread count increase after initial synchronization. */
    boolean event(JSONObject v)throws Exception{
        if(!active)return false;
        String type=v.optString("@type");
        if(!pending.isEmpty()&&pending.equals(v.optString("@extra"))){
            String k=kind;
            if("error".equals(type)){
                if("load".equals(k)&&v.optInt("code")==404){stage++;pages=0;pending="";kind="";dirty=true;}
                else fail();
            }else{
                pending="";kind="";dirty=true;
                switch(k){
                    case "me":if("user".equals(type)&&v.optLong("id")!=0){me=v.optLong("id");stage=1;resolveDirty=true;}else{partial=true;stage=5;listed=true;}break;
                    case "load":if(!"ok".equals(type)){partial=true;stage++;pages=0;}break;
                    case "list":
                        JSONArray ids=v.optJSONArray("chat_ids");
                        if(!"chats".equals(type)||ids==null){partial=true;break;}
                        if(ids.length()>=LIMIT||v.optInt("total_count",0)>ids.length())partial=true;
                        for(int i=0;i<ids.length();i++){long id=ids.optLong(i);if(id!=0&&chats.containsKey(id)){Entry x=chats.get(id);x.lists|=stage==2?1:2;resolveDirty=true;}if(id!=0&&!known.contains(id)){
                            if(missing.contains(id)||missing.size()+known.size()<LIMIT){missing.add(id);listHints.put(id,listHints.getOrDefault(id,0)|(stage==2?1:2));}else partial=true;}}
                        break;
                    case "chat":if("chat".equals(type)&&v.optLong("id")==requested)chat(v);else{partial=true;missing.remove(requested);listHints.remove(requested);}break;
                    case "user":if("user".equals(type)&&v.optLong("id")==requested)user(v);else{partial=true;users.put(requested,false);}break;
                    default:break;
                }
                if("list".equals(k)){stage++;pages=0;}
            }
            publish();return false;
        }
        if("updateNewChat".equals(type)){chat(v.optJSONObject("chat"));return false;}
        if("updateUser".equals(type)){user(v.optJSONObject("user"));return false;}
        long id=v.optLong("chat_id");Entry x=chats.get(id);if(x==null)return false;
        switch(type){
            case "updateChatReadInbox":
                int before=x.count;
                x.count=Math.max(0,v.optInt("unread_count",0));if(before!=x.count){dirty=true;resolveDirty=true;}break;
            case "updateChatPosition":
                JSONObject pos=v.optJSONObject("position");if(pos!=null){int bit=list(pos.optJSONObject("list"));int old=x.lists;
                    if("0".equals(pos.optString("order","0")))x.lists&=~bit;else x.lists|=bit;if(old!=x.lists){dirty=true;resolveDirty=true;}}break;
            case "updateChatAddedToList":{int old=x.lists;x.lists|=list(v.optJSONObject("chat_list"));if(old!=x.lists){dirty=true;resolveDirty=true;}break;}
            case "updateChatRemovedFromList":{int old=x.lists;x.lists&=~list(v.optJSONObject("chat_list"));if(old!=x.lists){dirty=true;resolveDirty=true;}break;}
            case "updateChatLastMessage":{int mask=positions(v.optJSONArray("positions"));if(mask!=x.lists){x.lists=mask;dirty=true;resolveDirty=true;}break;}
            case "updateChatTitle":x.title=name(v.optString("title",""));dirty=true;break;
            case "updateChatHasProtectedContent":if(v.optBoolean("has_protected_content",true)){x.permitted=false;dirty=true;}break;
            case "updateChatMessageAutoDeleteTime":if(v.optInt("message_auto_delete_time",-1)!=0){x.permitted=false;dirty=true;}break;
            default:break;
        }
        return false;
    }
}
