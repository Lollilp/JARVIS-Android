package io.jarvis.c63graphlab;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class GraphInput {
    static final String REVISION = "synthetic-ipa-1";
    private static final String[][] CASES = {
        {"m a ."},
        {"p r ʲ i v ʲ e t ."},
        {"ˈ o s ʲ ɪ n ʲ ~ t u t ."},
        {"ʂ u m ?", "n ʲ e t ."},
        {"p ɐ v t ɐ r ʲ i ~ ˈ e t ə !"},
        {"t ʲ i ʂ ɨ n a .", "p a u z ə ."},
        {"z v u k ~ d ɐ ~ n a t ɕ a l ə ."},
        {"s ʲ ɪ ˈ ɡ o d ʲ n ʲ ə ~ ˈ u t r ə ."},
        {"v r ʲ e m ʲ ə ~ i ~ d a t ə ?", "p r o b ə ."},
        {"t ʲ i x ə ~ i ~ r o v n ə , ~ d o l g ə ~ i ~ m ʲ e d l ʲ ɪ n ə .",
         "p ɐ v t ɐ r ʲ i ~ r a z , ~ d v a , ~ t r ʲ i ."},
        {"ʐ a r k ə ~ i l ʲ i ~ x o l ə d n ə ?"},
        {"v o t ~ i ~ v s ʲ o !"}
    };

    private GraphInput() {}

    static int[][][] fromVerifiedJson(byte[] json) throws JSONException {
        JSONObject config = new JSONObject(new String(json, StandardCharsets.UTF_8));
        int limit = config.getInt("num_symbols");
        JSONObject symbols = config.getJSONObject("phoneme_id_map");
        int[][][] result = new int[CASES.length][][];
        for (int i = 0; i < CASES.length; i++) {
            result[i] = new int[CASES[i].length][];
            for (int j = 0; j < CASES[i].length; j++) {
                List<Integer> ids = new ArrayList<>();
                append(ids, symbols.getJSONArray("^"), limit);
                append(ids, symbols.getJSONArray("_"), limit);
                for (String symbol : CASES[i][j].split(" ")) {
                    append(ids, symbols.getJSONArray(symbol.equals("~") ? " " : symbol), limit);
                    append(ids, symbols.getJSONArray("_"), limit);
                }
                append(ids, symbols.getJSONArray("$"), limit);
                result[i][j] = ids.stream().mapToInt(Integer::intValue).toArray();
            }
        }
        return result;
    }

    private static void append(List<Integer> ids, JSONArray token, int limit) throws JSONException {
        int count = token.length();
        if (count == 0 || ids.size() + count > 768) throw new JSONException("token size");
        for (int j = 0; j < count; j++) {
            int value = token.getInt(j);
            if (value < 0 || value >= limit) throw new JSONException("token range");
            ids.add(value);
        }
    }
}
