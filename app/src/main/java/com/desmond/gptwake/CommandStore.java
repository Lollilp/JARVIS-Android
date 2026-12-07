package com.desmond.gptwake;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import org.json.*;
import java.util.*;

/** Private, versioned, bounded storage. Corrupt data is never silently overwritten. */
public final class CommandStore {
    private static final String PREF="custom_commands_v1", KEY="document";
    static final int MAX_JSON=65536;
    private CommandStore(){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(PREF,Context.MODE_PRIVATE);}
    public static boolean editable(){
        return !WakeService.isForegroundNow()&&WakeService.controller()==null&&!AudioProbe.isRunning();
    }
    public static List<CommandRegistry.Rule> load(Context c){
        try{return decode(prefs(c).getString(KEY,"{\"schemaVersion\":1,\"commands\":[]}"));}
        catch(CommandRegistry.Invalid e){throw e;}
        catch(Exception e){throw new CommandRegistry.Invalid(CommandRegistry.Error.DATA);}
    }
    static boolean reserves(Context context, String phrase) {
        return load(context).stream().anyMatch(rule -> phrase.equals(rule.phrase));
    }
    /** UI writes occur on main looper, serialized with service lifecycle callbacks. */
    public static void save(Context c,List<CommandRegistry.Rule> rules){
        if(Looper.myLooper()!=Looper.getMainLooper()||!editable())
            throw new CommandRegistry.Invalid(CommandRegistry.Error.ACTIVE);
        // Detect corruption before any replacement.
        load(c);
        String data=encode(rules);
        if(!editable())throw new CommandRegistry.Invalid(CommandRegistry.Error.ACTIVE);
        if(!prefs(c).edit().putString(KEY,data).commit())
            throw new CommandRegistry.Invalid(CommandRegistry.Error.STORAGE);
    }
    public static String encode(List<CommandRegistry.Rule> rules){
        try{
            JSONArray arr=new JSONArray();
            for(CommandRegistry.Rule r:CommandRegistry.validate(rules)){
                arr.put(new JSONObject().put("id",r.id).put("phrase",r.phrase)
                    .put("actionId",r.action.name()).put("enabled",r.enabled).put("successReply",r.reply).put("target",r.target));
            }
            String result=new JSONObject().put("schemaVersion",2).put("commands",arr).toString();
            if(result.length()>MAX_JSON)throw new CommandRegistry.Invalid(CommandRegistry.Error.LIMIT);
            return result;
        }catch(JSONException e){throw new CommandRegistry.Invalid(CommandRegistry.Error.DATA);}
    }
    private static String str(JSONObject o,String key)throws JSONException{
        Object value=o.get(key);
        if(!(value instanceof String))throw new JSONException("Type");
        return (String)value;
    }
    public static List<CommandRegistry.Rule> decode(String data){
        if(data==null||data.length()>MAX_JSON)throw new CommandRegistry.Invalid(CommandRegistry.Error.DATA);
        try{
            JSONObject root=new JSONObject(data);
            Object version=root.get("schemaVersion");
            boolean v1=Integer.valueOf(1).equals(version);
            if((!v1&&!Integer.valueOf(2).equals(version))||root.length()!=2)throw new JSONException("Schema");
            JSONArray arr=root.getJSONArray("commands");
            if(arr.length()>CommandRegistry.MAX_RULES)throw new CommandRegistry.Invalid(CommandRegistry.Error.LIMIT);
            List<CommandRegistry.Rule> rules=new ArrayList<>();
            for(int i=0;i<arr.length();i++){
                JSONObject o=arr.getJSONObject(i);
                if(o.length()!=(v1?5:6)||!(o.get("enabled") instanceof Boolean))throw new JSONException("Fields");
                CommandRegistry.Action action=CommandRegistry.Action.valueOf(str(o,"actionId"));
                if(v1&&action.systemControl())throw new JSONException("Version");
                rules.add(CommandRegistry.make(str(o,"id"),str(o,"phrase"),
                    action,o.getBoolean("enabled"),str(o,"successReply"),v1?"":str(o,"target")));
            }
            return CommandRegistry.validate(rules);
        }catch(CommandRegistry.Invalid e){throw e;}
        catch(Exception e){throw new CommandRegistry.Invalid(CommandRegistry.Error.DATA);}
    }
}
