package com.desmond.gptwake.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.desmond.gptwake.CommandTransfer
import com.desmond.gptwake.SystemControl
import com.desmond.gptwake.DirectAppLaunch
import com.desmond.gptwake.MediaTimeControl
import com.desmond.gptwake.TimerCatalog
import com.desmond.gptwake.AlarmCatalog
import com.desmond.gptwake.CallTargets
import com.desmond.gptwake.TelegramTargets
import com.desmond.gptwake.TelegramInbox
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.CommandRegistry
import com.desmond.gptwake.CommandStore
import com.desmond.gptwake.R
import java.util.UUID

private typealias Rule = CommandRegistry.Rule
private typealias Action = CommandRegistry.Action
private typealias Error = CommandRegistry.Error

private fun actionLabel(a: Action): Int = when(a) {
    Action.TIME -> R.string.editor_time
    Action.TORCH_ON -> R.string.editor_torch_on
    Action.TORCH_OFF -> R.string.editor_torch_off
    Action.QUIETER -> R.string.editor_quieter
    Action.LOUDER -> R.string.editor_louder
    Action.DIAGNOSTIC -> R.string.editor_diagnostic
    Action.READY -> R.string.editor_ready
    Action.OPEN_APP -> R.string.system_app_title
    Action.BRIGHTNESS_UP -> R.string.system_brightness_up
    Action.BRIGHTNESS_DOWN -> R.string.system_brightness_down
    Action.BRIGHTNESS_LOW -> R.string.system_brightness_low
    Action.BRIGHTNESS_MEDIUM -> R.string.system_brightness_medium
    Action.BRIGHTNESS_HIGH -> R.string.system_brightness_high
    Action.MEDIA_PLAY -> R.string.media_play
    Action.MEDIA_PAUSE -> R.string.media_pause
    Action.MEDIA_NEXT -> R.string.media_next
    Action.MEDIA_PREVIOUS -> R.string.media_previous
    Action.CALL_CONTACT -> R.string.call_title
    Action.TELEGRAM_CHAT -> R.string.telegram_title
    Action.TELEGRAM_READ -> R.string.inbox_read_action
    Action.TELEGRAM_REPLY -> R.string.inbox_reply_action
}
private fun errorLabel(e: Error): Int = when(e) {
    Error.PHRASE -> R.string.editor_err_phrase
    Error.RESERVED -> R.string.editor_err_reserved
    Error.DUPLICATE -> R.string.editor_err_duplicate
    Error.LIMIT -> R.string.editor_err_limit
    Error.REPLY -> R.string.editor_err_reply
    Error.ACTION -> R.string.system_action_error
    Error.DATA -> R.string.editor_err_data
    Error.ACTIVE -> R.string.editor_err_active
    Error.STORAGE -> R.string.editor_err_storage
}

@Composable
internal fun CommandEditor(ui: WakeUiState) {
    val context=LocalContext.current
    val loaded=remember {
        try { Pair(CommandStore.load(context),null as Error?) }
        catch(e: CommandRegistry.Invalid) { Pair(emptyList<Rule>(),e.error) }
    }
    var rules by remember { mutableStateOf(loaded.first) }
    var fatal by remember { mutableStateOf(loaded.second) }
    var error by remember { mutableStateOf<Error?>(null) }
    var editing by remember { mutableStateOf<Rule?>(null) }
    var deleting by remember { mutableStateOf<Rule?>(null) }
    val scope=rememberCoroutineScope()
    var canWrite by remember { mutableStateOf(SystemControl.brightnessAllowed(context)) }
    var direct by remember { mutableStateOf(DirectAppLaunch.enabled(context)) }
    var timerEnabled by remember { mutableStateOf(MediaTimeControl.timerEnabled(context)) }
    var alarmEnabled by remember { mutableStateOf(MediaTimeControl.alarmEnabled(context)) }
    var callsEnabled by remember { mutableStateOf(CallTargets.enabled(context)) }
    var telegramEnabled by remember { mutableStateOf(TelegramTargets.enabled(context)) }
    var inboxEnabled by remember { mutableStateOf(TelegramInbox.enabled(context)) }
    var announce by remember { mutableStateOf(TelegramInbox.announce(context)) }
    var inboxAccess by remember { mutableStateOf(TelegramInbox.access(context)) }
    var overlay by remember { mutableStateOf(DirectAppLaunch.hasPermission(context)) }
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME){
                canWrite=SystemControl.brightnessAllowed(context)
                overlay=DirectAppLaunch.hasPermission(context)
                direct=DirectAppLaunch.enabled(context)
                inboxAccess=TelegramInbox.access(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose{owner.lifecycle.removeObserver(observer)}
    }
    var busy by remember { mutableStateOf(false) }
    var imported by remember { mutableStateOf<List<Rule>?>(null) }
    var exportRules by remember { mutableStateOf<List<Rule>?>(null) }
    var exportConfirm by remember { mutableStateOf(false) }
    var transferStatus by remember { mutableStateOf<Int?>(null) }
    val editable=!ui.foreground&&!ui.micRunning&&CommandStore.editable()&&fatal==null&&!busy
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri ->
        if(uri!=null){
            busy=true;transferStatus=null
            scope.launch {
                val candidate=withContext(Dispatchers.IO){
                    try{CommandTransfer.read(context.applicationContext,uri)}catch(e:CommandRegistry.Invalid){null}
                }
                busy=false
                if(candidate==null)transferStatus=R.string.editor_transfer_fail
                else imported=candidate
            }
        }
    }
    val writer=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){ uri ->
        val snapshot=exportRules
        exportRules=null
        if(uri!=null&&snapshot!=null){
            busy=true;transferStatus=null
            scope.launch {
                val success=withContext(Dispatchers.IO){
                    try{CommandTransfer.write(context.applicationContext,uri,snapshot);true}catch(e:CommandRegistry.Invalid){false}
                }
                busy=false
                transferStatus=if(success)R.string.editor_export_done else R.string.editor_transfer_fail
            }
        }
    }

    fun persist(next: () -> List<Rule>): Boolean {
        return try {
            if(!editable)throw CommandRegistry.Invalid(Error.ACTIVE)
            val candidate=next()
            CommandStore.save(context,candidate)
            rules=candidate
            error=null
            true
        } catch(e: CommandRegistry.Invalid) {
            error=e.error
            if(e.error==Error.DATA||e.error==Error.STORAGE)fatal=e.error
            false
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.editor_title),style=MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.editor_alpha),color=MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.editor_count,rules.size,CommandRegistry.MAX_RULES))
            Text(stringResource(if(canWrite)R.string.system_permission_yes else R.string.system_permission_no))
            OutlinedButton(enabled=editable,onClick={
                if(!SystemControl.requestBrightness(context))transferStatus=R.string.system_action_error
            }){Text(stringResource(R.string.system_permission_button))}
            Text(stringResource(R.string.system_permission_help),style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=direct,enabled=editable,onCheckedChange={value->
                    if(DirectAppLaunch.setEnabled(context,value))direct=value
                    else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.system_direct_toggle))
            }
            Text(stringResource(R.string.system_direct_help),style=MaterialTheme.typography.bodySmall)
            if(direct&&!overlay)Text(stringResource(R.string.system_direct_permission),color=MaterialTheme.colorScheme.error)
            HorizontalDivider()
            Text(stringResource(R.string.media_time_title),style=MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.media_suspended),style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=timerEnabled,enabled=editable,onCheckedChange={value->
                    if(MediaTimeControl.setTimerEnabled(context,value))timerEnabled=value
                    else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.timer_toggle))
            }
            Text(stringResource(R.string.timer_help),style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=alarmEnabled,enabled=editable,onCheckedChange={value->
                    if(MediaTimeControl.setAlarmEnabled(context,value))alarmEnabled=value
                    else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.alarm_toggle))
            }
            Text(stringResource(R.string.alarm_help),style=MaterialTheme.typography.bodySmall)
            if((timerEnabled||alarmEnabled)&&!overlay)Text(stringResource(R.string.system_direct_permission),color=MaterialTheme.colorScheme.error)
            val alarmConflicts=AlarmCatalog.conflictCount(rules)
            if(alarmConflicts>0)Text(stringResource(R.string.alarm_conflicts,alarmConflicts),color=MaterialTheme.colorScheme.error)
            val conflicts=TimerCatalog.conflictCount(rules)
            if(conflicts>0)Text(stringResource(R.string.timer_conflicts,conflicts),color=MaterialTheme.colorScheme.error)
            HorizontalDivider()
            Text(stringResource(R.string.call_title),style=MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=callsEnabled,enabled=editable,onCheckedChange={value->
                    if(CallTargets.setEnabled(context,value))callsEnabled=value
                    else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.call_toggle))
            }
            Text(stringResource(R.string.call_help),style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text(stringResource(R.string.telegram_title),style=MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=telegramEnabled,enabled=editable,onCheckedChange={value->
                    if(TelegramTargets.setEnabled(context,value))telegramEnabled=value
                    else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.telegram_toggle))
            }
            Text(stringResource(R.string.telegram_help),style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text(stringResource(R.string.inbox_title),style=MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.inbox_privacy),style=MaterialTheme.typography.bodySmall)
            Text(stringResource(if(inboxAccess)R.string.inbox_access_yes else R.string.inbox_access_no))
            OutlinedButton(onClick={try{TelegramInbox.openSettings(context)}catch(e:Exception){transferStatus=R.string.system_action_error}}){
                Text(stringResource(R.string.inbox_settings))
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=inboxEnabled,enabled=(editable&&inboxAccess)||inboxEnabled,onCheckedChange={value->
                    if(TelegramInbox.setEnabled(context,value))inboxEnabled=value else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.inbox_toggle))
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Switch(checked=announce,enabled=(editable&&inboxEnabled)||announce,onCheckedChange={value->
                    if(TelegramInbox.setAnnounce(context,value))announce=value else transferStatus=R.string.system_action_error
                })
                Text(stringResource(R.string.inbox_announce_toggle))
            }
            if(!editable&&fatal==null&&!busy)Text(stringResource(R.string.editor_err_active))
            fatal?.let { Text(stringResource(errorLabel(it)),color=MaterialTheme.colorScheme.error) }
            error?.let { Text(stringResource(errorLabel(it)),color=MaterialTheme.colorScheme.error) }
            if(rules.isEmpty())Text(stringResource(R.string.editor_empty))
            for(rule in rules) key(rule.id) {
                HorizontalDivider()
                Text(rule.phrase,style=MaterialTheme.typography.titleSmall)
                Text(stringResource(actionLabel(rule.action)))
                if(rule.action.media())Text(stringResource(R.string.media_suspended),color=MaterialTheme.colorScheme.error)
                if(rule.action==Action.OPEN_APP)Text(if(rule.target.isEmpty())stringResource(R.string.system_select_app) else rule.target)
                if(rule.action==Action.CALL_CONTACT)Text(if(rule.target.isEmpty())stringResource(R.string.call_number) else "•••• "+rule.target.takeLast(4))
                if(rule.action==Action.TELEGRAM_CHAT)Text(if(rule.target.isEmpty())stringResource(R.string.telegram_target) else "••••")
                if(rule.reply.isNotEmpty())Text(rule.reply,style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled=editable,onClick={error=null;editing=rule}){Text(stringResource(R.string.editor_edit))}
                    TextButton(enabled=editable,onClick={error=null;deleting=rule}){Text(stringResource(R.string.editor_delete))}
                    Switch(checked=rule.enabled&&!rule.action.media(),enabled=editable&&!rule.action.media()&&((rule.action!=Action.OPEN_APP&&rule.action!=Action.CALL_CONTACT&&rule.action!=Action.TELEGRAM_CHAT)||rule.target.isNotEmpty()),onCheckedChange={ value ->
                        persist { CommandRegistry.upsert(rules,Rule(rule.id,rule.phrase,rule.action,value,rule.reply,rule.target)) }
                    })
                }
                Text(stringResource(if(rule.enabled&&!rule.action.media())R.string.editor_enabled else R.string.editor_disabled),style=MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(enabled=editable&&rules.size<CommandRegistry.MAX_RULES,onClick={
                error=null
                editing=Rule(UUID.randomUUID().toString(),"джарвис ",Action.TIME,true,"")
            }){Text(stringResource(R.string.editor_add))}
            OutlinedButton(enabled=editable,onClick={picker.launch(arrayOf("application/json","text/plain","application/octet-stream"))}){
                Text(stringResource(R.string.editor_import))
            }
            OutlinedButton(enabled=editable,onClick={exportConfirm=true}){
                Text(stringResource(R.string.editor_export))
            }
            transferStatus?.let { Text(stringResource(it)) }
            if(busy)Text(stringResource(R.string.editor_transfer_busy))
        }
    }
    if(exportConfirm)AlertDialog(onDismissRequest={exportConfirm=false},title={Text(stringResource(R.string.editor_export))},
        text={Column{Text(stringResource(R.string.editor_export_warning));Text(stringResource(R.string.call_transfer));Text(stringResource(R.string.telegram_transfer))}},
        confirmButton={TextButton(enabled=editable,onClick={
            exportConfirm=false;exportRules=rules.toList();writer.launch("JARVIS-commands.json")
        }){Text(stringResource(R.string.editor_export))}},
        dismissButton={TextButton(onClick={exportConfirm=false}){Text(stringResource(R.string.editor_cancel))}})
    imported?.let { candidate ->
        AlertDialog(onDismissRequest={imported=null},title={Text(stringResource(R.string.editor_import))},
            text={
                Column(Modifier.heightIn(max=280.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(stringResource(R.string.editor_import_warning,candidate.size))
                    if(candidate.any{it.action==Action.OPEN_APP})Text(stringResource(R.string.system_import_apps))
                    if(candidate.any{it.action==Action.CALL_CONTACT})Text(stringResource(R.string.call_transfer))
                    if(candidate.any{it.action==Action.TELEGRAM_CHAT})Text(stringResource(R.string.telegram_transfer))
                    for(r in candidate){
                        Text(r.phrase,style=MaterialTheme.typography.titleSmall)
                        Text(stringResource(actionLabel(r.action))+" · "+stringResource(if(r.enabled)R.string.editor_enabled else R.string.editor_disabled))
                        if(r.action==Action.OPEN_APP)Text(r.target)
                        if(r.reply.isNotEmpty())Text(r.reply)
                    }
                }
            },
            confirmButton={TextButton(enabled=editable,onClick={
                if(persist{CommandTransfer.prepareImport(candidate)}){imported=null;transferStatus=R.string.editor_import_done}
            }){Text(stringResource(R.string.editor_import))}},
            dismissButton={TextButton(onClick={imported=null}){Text(stringResource(R.string.editor_cancel))}})
    }
    editing?.let { rule ->
        key(rule.id) {
            EditCommandDialog(rule,editable,error,onDismiss={editing=null;error=null},onSave={ p,a,enabled,reply,target ->
                if(persist {
                    if(a==Action.OPEN_APP&&SystemControl.apps(context).none{it.packageName==target})throw CommandRegistry.Invalid(Error.ACTION)
                    CommandRegistry.upsert(rules,CommandRegistry.make(rule.id,p,a,enabled,reply,target))
                })editing=null
            })
        }
    }
    deleting?.let { rule ->
        AlertDialog(onDismissRequest={deleting=null},title={Text(stringResource(R.string.editor_delete))},
            text={Text(rule.phrase)},
            confirmButton={TextButton(enabled=editable,onClick={
                if(persist { CommandRegistry.remove(rules,rule.id) })deleting=null
            }){Text(stringResource(R.string.editor_delete))}},
            dismissButton={TextButton(onClick={deleting=null}){Text(stringResource(R.string.editor_cancel))}})
    }
}

@Composable
private fun EditCommandDialog(rule: Rule,editable: Boolean,error: Error?,onDismiss:()->Unit,
                              onSave:(String,Action,Boolean,String,String)->Unit) {
    var phrase by remember { mutableStateOf(rule.phrase) }
    var action by remember { mutableStateOf(rule.action) }
    var reply by remember { mutableStateOf(rule.reply) }
    var enabled by remember { mutableStateOf(rule.enabled) }
    var menu by remember { mutableStateOf(false) }
    val context=LocalContext.current
    var target by remember { mutableStateOf(rule.target) }
    var appMenu by remember { mutableStateOf(false) }
    val apps=remember { SystemControl.apps(context) }
    var pickFailed by remember { mutableStateOf(false) }
    val contactPicker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){ result ->
        if(result.resultCode==android.app.Activity.RESULT_OK&&editable&&CommandStore.editable()&&action==Action.CALL_CONTACT){
            val number=CallTargets.selected(context,result.data?.data)
            if(number.isNotEmpty()){target=number;pickFailed=false}else pickFailed=true
        }
    }
    AlertDialog(onDismissRequest=onDismiss,title={Text(stringResource(R.string.editor_title))},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(value=phrase,onValueChange={phrase=it.take(CommandRegistry.MAX_PHRASE)},enabled=editable,
                    label={Text(stringResource(R.string.editor_phrase))},singleLine=true,modifier=Modifier.fillMaxWidth())
                Text(stringResource(R.string.editor_action))
                Box {
                    OutlinedButton(enabled=editable,onClick={menu=true}){Text(stringResource(actionLabel(action)))}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        for(a in Action.values())DropdownMenuItem(text={Text(stringResource(actionLabel(a)))},onClick={
                            if(action!=a)target=""
                            action=a
                            if(!a.customReply)reply=""
                            menu=false
                        })
                    }
                }
                if(action==Action.OPEN_APP){
                    Box {
                        OutlinedButton(enabled=editable,onClick={appMenu=true}){
                            Text(apps.firstOrNull{it.packageName==target}?.label?:stringResource(R.string.system_select_app))
                        }
                        DropdownMenu(expanded=appMenu,onDismissRequest={appMenu=false}){
                            for(app in apps)DropdownMenuItem(text={Text(app.label+" ("+app.packageName+")")},onClick={
                                target=app.packageName;appMenu=false
                            })
                        }
                    }
                    Text(stringResource(R.string.system_direct_help),style=MaterialTheme.typography.bodySmall)
                }
                if(action==Action.CALL_CONTACT){
                    OutlinedButton(enabled=editable,onClick={try{contactPicker.launch(CallTargets.picker())}catch(e:Exception){pickFailed=true}}){Text(stringResource(R.string.call_pick))}
                    OutlinedTextField(value=target,onValueChange={target=it.take(64)},enabled=editable,singleLine=true,label={Text(stringResource(R.string.call_number))},modifier=Modifier.fillMaxWidth())
                    if(pickFailed)Text(stringResource(R.string.call_pick_failed),color=MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.call_help),style=MaterialTheme.typography.bodySmall)
                }
                if(action==Action.TELEGRAM_CHAT){
                    OutlinedTextField(value=target,onValueChange={target=it.take(64)},enabled=editable,singleLine=true,label={Text(stringResource(R.string.telegram_target))},modifier=Modifier.fillMaxWidth())
                    Text(stringResource(R.string.telegram_help),style=MaterialTheme.typography.bodySmall)
                }
                if(action.customReply)OutlinedTextField(value=reply,onValueChange={reply=it.take(CommandRegistry.MAX_REPLY)},
                    enabled=editable,label={Text(stringResource(R.string.editor_reply))},maxLines=3,modifier=Modifier.fillMaxWidth())
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Switch(checked=enabled,onCheckedChange={enabled=it},enabled=editable)
                    Text(stringResource(R.string.editor_enabled))
                }
                if(!editable)Text(stringResource(R.string.editor_err_active))
                error?.let{Text(stringResource(errorLabel(it)),color=MaterialTheme.colorScheme.error)}
            }
        },
        confirmButton={TextButton(enabled=editable&&(action!=Action.OPEN_APP||target.isNotEmpty())&&(action!=Action.CALL_CONTACT||CallTargets.normalize(target).isNotEmpty())&&(action!=Action.TELEGRAM_CHAT||TelegramTargets.normalize(target).isNotEmpty()),onClick={onSave(phrase,action,enabled,reply,if(action==Action.CALL_CONTACT)CallTargets.normalize(target) else if(action==Action.TELEGRAM_CHAT)TelegramTargets.normalize(target) else target)}){Text(stringResource(R.string.editor_save))}},
        dismissButton={TextButton(onClick=onDismiss){Text(stringResource(R.string.editor_cancel))}})
}
