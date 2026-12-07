package com.desmond.gptwake;

import android.content.Context;

/** Fail closed on unreadable custom rules; never reserve or overwrite a user's phrase. */
final class CoreAliasAccess {
    private CoreAliasAccess() {}
    static boolean permitted(Context context, String phrase) {
        if (!BuildConfig.CORE_READONLY_ALIASES || BuildConfig.TELEGRAM_ENABLED
                || CoreReadOnlyAliases.candidate(phrase) == null || DeviceActions.locked(context)) return false;
        try {
            // Disabled rules also reserve their phrase.
            for (CommandRegistry.Rule rule : CommandStore.load(context))
                if (phrase.equals(rule.phrase)) return false;
            return true;
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
