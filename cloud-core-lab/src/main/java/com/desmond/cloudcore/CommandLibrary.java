package com.desmond.cloudcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads a bounded, versioned library from the signed APK assets. */
final class CommandLibrary {
    static final String ASSET = "command-library.json";
    private static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_PHRASES = 512;
    private static final Pattern ID = Pattern.compile("[A-Z][A-Z0-9_]{1,39}");

    static IntentEngine load(InputStream input) throws IOException, JSONException {
        var data = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (data.size() + count > MAX_BYTES) throw new JSONException("Command library exceeds size limit");
            data.write(buffer, 0, count);
        }
        var root = new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
        if (root.getInt("schemaVersion") != 1 || root.getInt("libraryVersion") <= 0) {
            throw new JSONException("Unsupported command library");
        }
        JSONArray commands = root.getJSONArray("commands");
        if (commands.length() < 1 || commands.length() > 32) throw new JSONException("Invalid number of commands");
        var ids = new HashSet<String>();
        var phrases = new ArrayList<IntentEngine.Phrase>();
        for (int i = 0; i < commands.length(); i++) {
            JSONObject command = commands.getJSONObject(i);
            String id = command.getString("id");
            if (!ID.matcher(id).matches() || id.equals("NONE") || !ids.add(id)) throw new JSONException("Invalid command ID");
            var intent = new IntentEngine.Intent(id);
            Set<String> fuzzy = words(command, "fuzzy");
            Set<String> strict = words(command, "strict");
            if (strict.isEmpty()) throw new JSONException("Missing strict phrases");
            append(phrases, strict, fuzzy, intent, IntentEngine.Reason.ALLOWED_PHRASE);
            append(phrases, words(command, "morphology"), fuzzy, intent, IntentEngine.Reason.INFLECTED_FORM);
            append(phrases, words(command, "synonyms"), fuzzy, intent, IntentEngine.Reason.SYNONYM);
            append(phrases, words(command, "alternatives"), fuzzy, intent, IntentEngine.Reason.ALTERNATIVE);
            if (!fuzzy.isEmpty()) throw new JSONException("Undeclared fuzzy target");
            append(phrases, words(command, "phonetic"), Set.of(), intent, IntentEngine.Reason.PHONETIC_FORM);
            if (phrases.size() > MAX_PHRASES) throw new JSONException("Too many command phrases");
        }
        return new IntentEngine(root.getInt("libraryVersion"), phrases);
    }

    private static Set<String> words(JSONObject command, String key) throws JSONException {
        JSONArray values = command.getJSONArray(key);
        if (values.length() > MAX_PHRASES) throw new JSONException("Too many phrases in category");
        var words = new java.util.LinkedHashSet<String>();
        for (int i = 0; i < values.length(); i++) {
            String value = values.getString(i);
            if (!IntentEngine.validLibraryPhrase(value)) throw new JSONException("Invalid command phrase");
            words.add(value);
        }
        return words;
    }

    private static void append(ArrayList<IntentEngine.Phrase> phrases, Set<String> words, Set<String> fuzzy,
                               IntentEngine.Intent intent, IntentEngine.Reason reason) {
        for (String word : words) {
            boolean target = reason != IntentEngine.Reason.PHONETIC_FORM && fuzzy.remove(word);
            phrases.add(new IntentEngine.Phrase(word, intent, reason, target));
        }
    }
}
