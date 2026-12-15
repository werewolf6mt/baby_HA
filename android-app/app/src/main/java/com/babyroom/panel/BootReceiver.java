package com.babyroom.panel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the speaker service and the panel after the phone boots or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        RoomService.start(c);
        Intent i = new Intent(c, Prefs.ready(c) ? MainActivity.class : SetupActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }
}
