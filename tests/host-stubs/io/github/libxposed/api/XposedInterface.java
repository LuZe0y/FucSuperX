package io.github.libxposed.api;

import android.content.SharedPreferences;

/** Only the remote-preferences entry point is used by the production Conf class under test. */
@FunctionalInterface
public interface XposedInterface {
    SharedPreferences getRemotePreferences(String group);
}
