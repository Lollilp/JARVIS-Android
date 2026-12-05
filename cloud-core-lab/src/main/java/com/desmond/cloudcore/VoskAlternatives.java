package com.desmond.cloudcore;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Keeps lower alternatives only when they describe the complete decoded utterance. */
final class VoskAlternatives {
    record Decoded(String top, List<String> lower) {
        @Override public String toString() { return "Decoded[redacted]"; }
    }

    private final StringBuilder top = new StringBuilder();
    private final List<String> lower = new ArrayList<>(2);
    private int speechParts;

    void add(String response) throws JSONException {
        var json = new JSONObject(response);
        var alternatives = json.optJSONArray("alternatives");
        var first = alternatives == null ? null : alternatives.optJSONObject(0);
        String text = (first == null ? json : first).optString("text", "").trim();
        // A lower alternative to an empty top-1 still marks a competing speech part.
        if (text.isEmpty() && (alternatives == null || alternatives.length() <= 1)) return;
        if (!text.isEmpty()) {
            if (top.length() != 0) top.append(' ');
            top.append(text);
        }
        if (++speechParts != 1) {
            lower.clear();
            return;
        }
        if (alternatives == null) return;
        for (int i = 1; i < Math.min(3, alternatives.length()); i++) {
            var item = alternatives.optJSONObject(i);
            if (item == null) continue;
            String candidate = item.optString("text", "").trim();
            if (!candidate.isEmpty() && !candidate.equals(text) && !lower.contains(candidate)) lower.add(candidate);
        }
    }

    Decoded decoded() {
        return new Decoded(top.toString(), List.copyOf(lower));
    }
}
