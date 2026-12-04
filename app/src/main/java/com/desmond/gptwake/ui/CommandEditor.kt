package com.desmond.gptwake.ui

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
}
private fun errorLabel(e: Error): Int = when(e) {
    Error.PHRASE -> R.string.editor_err_phrase
    Error.RESERVED -> R.string.editor_err_reserved
    Error.DUPLICATE -> R.string.editor_err_duplicate
    Error.LIMIT -> R.string.editor_err_limit
    Error.REPLY -> R.string.editor_err_reply
    Error.ACTION -> R.string.editor_err_data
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
    val editable=!ui.foreground&&!ui.micRunning&&CommandStore.editable()&&fatal==null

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
            if(!editable&&fatal==null)Text(stringResource(R.string.editor_err_active))
            fatal?.let { Text(stringResource(errorLabel(it)),color=MaterialTheme.colorScheme.error) }
            error?.let { Text(stringResource(errorLabel(it)),color=MaterialTheme.colorScheme.error) }
            if(rules.isEmpty())Text(stringResource(R.string.editor_empty))
            for(rule in rules) key(rule.id) {
                HorizontalDivider()
                Text(rule.phrase,style=MaterialTheme.typography.titleSmall)
                Text(stringResource(actionLabel(rule.action)))
                if(rule.reply.isNotEmpty())Text(rule.reply,style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled=editable,onClick={error=null;editing=rule}){Text(stringResource(R.string.editor_edit))}
                    TextButton(enabled=editable,onClick={error=null;deleting=rule}){Text(stringResource(R.string.editor_delete))}
                    Switch(checked=rule.enabled,enabled=editable,onCheckedChange={ value ->
                        persist { CommandRegistry.upsert(rules,Rule(rule.id,rule.phrase,rule.action,value,rule.reply)) }
                    })
                }
                Text(stringResource(if(rule.enabled)R.string.editor_enabled else R.string.editor_disabled),style=MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(enabled=editable&&rules.size<CommandRegistry.MAX_RULES,onClick={
                error=null
                editing=Rule(UUID.randomUUID().toString(),"джарвис ",Action.TIME,true,"")
            }){Text(stringResource(R.string.editor_add))}
        }
    }
    editing?.let { rule ->
        key(rule.id) {
            EditCommandDialog(rule,editable,error,onDismiss={editing=null;error=null},onSave={ p,a,enabled,reply ->
                if(persist { CommandRegistry.upsert(rules,CommandRegistry.make(rule.id,p,a,enabled,reply)) })editing=null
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
                              onSave:(String,Action,Boolean,String)->Unit) {
    var phrase by remember { mutableStateOf(rule.phrase) }
    var action by remember { mutableStateOf(rule.action) }
    var reply by remember { mutableStateOf(rule.reply) }
    var enabled by remember { mutableStateOf(rule.enabled) }
    var menu by remember { mutableStateOf(false) }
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
                            action=a
                            if(!a.customReply)reply=""
                            menu=false
                        })
                    }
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
        confirmButton={TextButton(enabled=editable,onClick={onSave(phrase,action,enabled,reply)}){Text(stringResource(R.string.editor_save))}},
        dismissButton={TextButton(onClick=onDismiss){Text(stringResource(R.string.editor_cancel))}})
}
