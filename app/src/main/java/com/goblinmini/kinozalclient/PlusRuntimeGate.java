package com.goblinmini.kinozalclient;

import android.content.Context;

/** Parent-loader contract implemented by a freshly materialized DEX class. */
public interface PlusRuntimeGate {
    boolean verify(Context context, String compactGrant);
}
