package com.goblinmini.kinozalclient;

import android.content.Context;

/**
 * DEX template. DynamicPlusClassLoader replaces the 16 zeroes in this class name
 * with a fresh random suffix, fixes the DEX header and loads the resulting class.
 */
public final class DynamicGateTemplate0000000000000000 implements PlusRuntimeGate {
    public DynamicGateTemplate0000000000000000() { }

    @Override
    public boolean verify(Context context, String compactGrant) {
        return NativePlusGuard.verifyNativeSession(context, compactGrant);
    }
}
