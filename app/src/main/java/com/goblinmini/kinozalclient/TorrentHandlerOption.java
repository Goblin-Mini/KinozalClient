package com.goblinmini.kinozalclient;

import android.content.pm.ResolveInfo;

/** Resolved Android activity capable of receiving a torrent file. */
final class TorrentHandlerOption {
    final ResolveInfo resolveInfo;
    final String action;

    TorrentHandlerOption(ResolveInfo info, String action) {
        this.resolveInfo = info;
        this.action = action;
    }
}
