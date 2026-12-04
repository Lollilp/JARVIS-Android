package com.desmond.gptwake;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.util.List;

public final class CommandTransfer {
    private CommandTransfer(){}
    public static List<CommandRegistry.Rule> read(Context context,Uri uri){
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException("Input");
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            byte[] buf=new byte[4096];int n;
            while((n=in.read(buf))!=-1){
                if(data.size()+n>CommandStore.MAX_JSON)throw new IOException("Limit");
                data.write(buf,0,n);
            }
            String json=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data.toByteArray())).toString();
            return prepareImport(CommandStore.decode(json));
        }catch(CommandRegistry.Invalid e){throw e;}
        catch(Exception e){throw new CommandRegistry.Invalid(CommandRegistry.Error.DATA);}
    }
    /** Imported app targets are never armed; owner must choose locally again. */
    public static List<CommandRegistry.Rule> prepareImport(List<CommandRegistry.Rule> rules){
        java.util.ArrayList<CommandRegistry.Rule> safe=new java.util.ArrayList<>();
        for(CommandRegistry.Rule r:CommandRegistry.validate(rules)){
            safe.add((r.action==CommandRegistry.Action.OPEN_APP||r.action==CommandRegistry.Action.CALL_CONTACT||r.action==CommandRegistry.Action.TELEGRAM_CHAT||r.action==CommandRegistry.Action.TELEGRAM_READ||r.action==CommandRegistry.Action.TELEGRAM_REPLY)
                ?CommandRegistry.make(r.id,r.phrase,r.action,false,"",""):r);
        }
        return CommandRegistry.validate(safe);
    }
    public static List<CommandRegistry.Rule> prepareExport(List<CommandRegistry.Rule> rules){
        java.util.ArrayList<CommandRegistry.Rule> safe=new java.util.ArrayList<>();
        for(CommandRegistry.Rule r:CommandRegistry.validate(rules))safe.add((r.action==CommandRegistry.Action.CALL_CONTACT||r.action==CommandRegistry.Action.TELEGRAM_CHAT)
            ?CommandRegistry.make(r.id,r.phrase,r.action,false,"",""):r);
        return CommandRegistry.validate(safe);
    }
    public static void write(Context context,Uri uri,List<CommandRegistry.Rule> rules){
        byte[] data=CommandStore.encode(prepareExport(rules)).getBytes(StandardCharsets.UTF_8);
        if(data.length>CommandStore.MAX_JSON)throw new CommandRegistry.Invalid(CommandRegistry.Error.LIMIT);
        try(OutputStream out=context.getContentResolver().openOutputStream(uri,"wt")){
            if(out==null)throw new IOException("Output");
            out.write(data);out.flush();
        }catch(Exception e){throw new CommandRegistry.Invalid(CommandRegistry.Error.STORAGE);}
    }
}
