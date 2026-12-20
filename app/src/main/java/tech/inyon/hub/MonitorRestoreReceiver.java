package tech.inyon.hub;

import android.content.*;
import android.util.Log;

/** Restore the user's enabled monitor after normal boot/update, never bypass a forced stop. */
public final class MonitorRestoreReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent) {
        if(intent==null||(!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())&&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())))return;
        android.content.SharedPreferences prefs=context.getSharedPreferences("hub",0);
        if(!prefs.getBoolean("monitor",true)||prefs.getString("origin","").isEmpty())return;
        try{context.startForegroundService(new Intent(context,MonitorService.class).setAction("restore"));}
        catch(RuntimeException e){Log.w(MonitorService.TAG,"System refused background restore: "+e.getClass().getSimpleName());}
    }
}
