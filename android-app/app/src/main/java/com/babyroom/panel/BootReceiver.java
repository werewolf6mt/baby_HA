package com.babyroom.panel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the speaker service and the panel after the phone boots or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !"android.intent.action.QUICKBOOT_POWERON".equals(a)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        RoomService.start(c);
        Intent i = new Intent(c, Prefs.ready(c) ? MainActivity.class : SetupActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }
}
