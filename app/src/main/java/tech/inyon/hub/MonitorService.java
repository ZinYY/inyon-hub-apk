package tech.inyon.hub;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.*;
import android.util.Log;
import android.webkit.CookieManager;
import org.json.*;

import java.util.*;


public final class MonitorService extends Service {
    static final String TAG="InyonMonitor", CHANNEL="inyon_monitor", ALERTS="inyon_events";
    static final int MONITOR=11;
    static final String ACTION_REFRESH="refresh-notification";
    static final String TASK_DISMISSED="monitorTaskDismissed";
    static final int ATTENTION_COLOR=0xFFFF9800;
    static volatile String status="尚未连接", preferredPath="/";
    static volatile String lastError="";
    static volatile long receivedBytes=0, receivedEvents=0;
    static volatile boolean running=false;
    static volatile String transport="未连接";
    private boolean nativeTransport=false;
    private long nativeRetryAfter=0, connectedAt=0;
    private PowerManager.WakeLock wakeLock;
    private Network currentNetwork;
    private final Handler main=new Handler(Looper.getMainLooper());
    private EventConnection socket;
    private NotificationManager notifications;
    private String origin="", cookie="", lastDisplay="";
    private boolean closed=false, authBlocked=false, connecting=false, connected=false, snapshotReady=false;
    private boolean eventFeed=false, feedPending=false, resuming=false;
    private final List<JSONObject> earlyEvents=new ArrayList<>();
    private String cursor="";
    private int attempt=0, generation=0;
    private android.graphics.Bitmap launcherIcon;
    private long heard=0;
    private final Map<String,LinkedHashMap<String,HubModel.Task>> devinTasks=new LinkedHashMap<>();
    private final Set<String> devinHosts=new HashSet<>(), onlineHosts=new HashSet<>();
    private Map<String,String> hostNames=new LinkedHashMap<>();
    private String critical="连接中";
    private LinkedHashMap<String,HubModel.Task> tasks=new LinkedHashMap<>();
    private final LinkedHashSet<String> companionIds=new LinkedHashSet<>();
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private final Runnable retry=()->connect();
    private final Runnable heartbeat=new Runnable() { public void run() {
        if (closed) return;
        updateWakeLock();
        if (socket!=null && connected) {
            if (SystemClock.elapsedRealtime()-heard>70000) { connectionFailed("Heartbeat timed out");main.postDelayed(this,25000);return; }
            socket.send("{\"t\":\"ping\"}");
            if(SystemClock.elapsedRealtime()-connectedAt>=30000)attempt=0;
        }
        main.postDelayed(this,25000);
    }};
    @Override public void onCreate() {
        super.onCreate(); running=true;
        notifications=getSystemService(NotificationManager.class);
        launcherIcon=android.graphics.BitmapFactory.decodeResource(getResources(),R.drawable.ic_launcher);
        NotificationChannel monitor=new NotificationChannel(CHANNEL,"后台监控 / Live Updates",NotificationManager.IMPORTANCE_DEFAULT);
        monitor.setSound(null,null); monitor.enableVibration(false); monitor.setShowBadge(false);
        notifications.createNotificationChannel(monitor);
        notifications.createNotificationChannel(new NotificationChannel(ALERTS,"任务完成与需要确认",NotificationManager.IMPORTANCE_HIGH));
        Notification initial=buildMonitor("Inyon · 正在连接","后台监控已开启",false,false,false);
        if(Build.VERSION.SDK_INT>=34) startForeground(MONITOR,initial,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(MONITOR,initial);
        connectivity=getSystemService(ConnectivityManager.class);
        networkCallback=new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { main.post(()->{
                if(closed||n.equals(currentNetwork))return;
                currentNetwork=n;attempt=0;nativeRetryAfter=0;
                disconnect();status="网络已切换，正在连接";render();
                main.removeCallbacks(retry);main.postDelayed(retry,500);
            }); }
            @Override public void onLost(Network n) { main.post(()->{
                if(closed||!n.equals(currentNetwork))return;
                currentNetwork=null;disconnect();main.removeCallbacks(retry);
                status="等待网络连接";render();updateWakeLock();
            }); }
        };
        currentNetwork=connectivity.getActiveNetwork();
        connectivity.registerDefaultNetworkCallback(networkCallback);
        wakeLock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Inyon:monitor");
        wakeLock.setReferenceCounted(false);
        main.postDelayed(heartbeat,25000);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if(!KernelApplication.ready){
            KernelApplication.whenReady(()->{if(!closed)onStartCommand(intent,flags,startId);});
            return START_STICKY;
        }
        if(!KernelApplication.error.isEmpty()){stopSelf();return START_NOT_STICKY;}
        diagnostic(intent==null?"service restored by Android":"service start action="+intent.getAction());
        if(intent!=null && "stop".equals(intent.getAction())) {
            stopMonitoring(this); stopSelf(); return START_NOT_STICKY;
        }
        android.content.SharedPreferences prefs=getSharedPreferences("hub",0);
        // Sticky recovery is allowed with the task retained even when automatic background
        // launch is off. A removed task must never bring the monitor back by a pending start.
        if(!prefs.getBoolean("monitor",true) &&
                (prefs.getBoolean(TASK_DISMISSED,false)||(!MainActivity.visible&&!hasRetainedTask()))) {
            diagnostic("restore refused; background notifications disabled and task absent/dismissed");
            closed=true;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY;
        }
        String next=prefs.getString("origin","");
        String credentials=next.isEmpty()?null:CookieManager.getInstance().getCookie(next);
        if(next.isEmpty() || credentials==null || credentials.isEmpty()) {stopSelf();return START_NOT_STICKY;}
        if(!next.equals(origin)||!credentials.equals(cookie)) {
            boolean changedHub=!next.equals(origin);
            origin=next;cookie=credentials;authBlocked=false;
            if(changedHub){tasks.clear();companionIds.clear();cursor=getSharedPreferences("hub",0).getString(cursorKey(origin),"");}
            reconnect("正在连接 Hub");
        } else if(socket==null&&!connecting&&!authBlocked) connect();
        updateWakeLock();
        // Foreground return restores a user-dismissed ongoing notification even when no task
        // state changed. Reuse its ID and real snapshot; do not replay alerts or reconnect.
        if(intent!=null&&ACTION_REFRESH.equals(intent.getAction()))render(true);
        // Explicit task removal calls stopSelf; sticky only restores an involuntarily lost
        // process. The OFF case is checked against retained tasks again on every restart.
        return START_STICKY;
    }
    private boolean hasRetainedTask() {
        try { return !getSystemService(ActivityManager.class).getAppTasks().isEmpty(); }
        catch(RuntimeException e) { diagnostic("retained task check unavailable");return false; }
    }
    private void updateWakeLock() {
        if(wakeLock==null)return;
        android.content.SharedPreferences prefs=getSharedPreferences("hub",0);
        // "Foreground" means the task is retained, including Home/screen-off, not just visible.
        // A persisted dismissal wins over a stale task list during onTaskRemoved or recovery.
        boolean wanted=!closed&&!authBlocked&&currentNetwork!=null&&
                (prefs.getBoolean("reliableBackground",false)||
                 (prefs.getBoolean("foregroundKeepalive",true)&&!prefs.getBoolean(TASK_DISMISSED,false)&&
                  (MainActivity.visible||hasRetainedTask())));
        // Both settings share one lock. Timeout bounds an abandoned lock; heartbeat renews it.
        if(wanted)wakeLock.acquire(120000);
        else if(wakeLock.isHeld())wakeLock.release();
    }
    private void disconnect(){
        ++generation;if(socket!=null)socket.cancel();socket=null;connected=false;connecting=false;
    }
    private void diagnostic(String text) {
        try { java.io.File f=new java.io.File(getFilesDir(),"monitor.log"); if(f.length()>65536)f.delete(); try(java.io.FileWriter w=new java.io.FileWriter(f,true)){w.write(System.currentTimeMillis()+" "+text+"\n");} } catch(Exception ignored){}
    }
    private void connect() {
        if(closed||authBlocked||connecting||connected||origin.isEmpty())return;
        main.removeCallbacks(retry);
        if(currentNetwork==null){status="等待网络连接";render();return;}
        String fresh=CookieManager.getInstance().getCookie(origin);
        if(fresh==null||!fresh.contains("inyon_session=")){authBlocked=true;status="登录已过期，请打开 Inyon";render();updateWakeLock();return;}
        cookie=fresh;
        if(socket!=null){socket.cancel();socket=null;}
        updateWakeLock();
        snapshotReady=false;devinTasks.clear();devinHosts.clear();onlineHosts.clear();eventFeed=false;feedPending=true;resuming=!cursor.isEmpty();earlyEvents.clear();
        connecting=true; status="正在连接 Hub";render();
        final int gen=++generation;
        String requested=getSharedPreferences("hub",0).getString("transport","auto");
        nativeTransport=!requested.equals("webview")&&(requested.equals("native")||SystemClock.elapsedRealtime()>=nativeRetryAfter);
        transport=nativeTransport?"Cronet HTTPS":"WebView WebSocket（兼容）";
        EventConnection.Listener listener=new EventConnection.Listener(){
            public void open(){
                if(gen!=generation||closed)return;
                connecting=false;connected=true;heard=SystemClock.elapsedRealtime();connectedAt=heard;status="后台监控已连接";if(nativeTransport)lastError="";
                socket.send("{\"t\":\"quiet\",\"on\":true}");
                socket.send("{\"t\":\"sub.overview\"}");
                try {
                    JSONObject sub=new JSONObject().put("t","sub.notifications");
                    if(!cursor.isEmpty())sub.put("after",cursor);
                    socket.send(sub.toString());
                } catch(JSONException ignored){}
                main.postDelayed(()->{
                    if(gen!=generation||closed||eventFeed)return;
                    if(nativeTransport){connectionFailed("Native subscription sync timed out");return;}
                    feedPending=false;
                    for(JSONObject event:new ArrayList<>(earlyEvents))notice(event,false);
                    earlyEvents.clear();
                },nativeTransport?20000:2000);
                render();diagnostic("connected transport="+transport+" native="+NativeEventStream.version);
                main.removeCallbacks(heartbeat);main.postDelayed(heartbeat,25000);
            }
            public void text(String text){
                if(gen!=generation||closed)return;
                heard=SystemClock.elapsedRealtime();receivedBytes+=text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                try{message(new JSONObject(text));}catch(JSONException e){diagnostic("ignored invalid event");}
            }
            public void signedOut(){
                if(gen!=generation||closed)return;
                ++generation;authBlocked=true;connecting=false;connected=false;
                if(socket!=null)socket.cancel();socket=null;tasks.clear();
                status="登录已过期，请打开 Inyon";render();updateWakeLock();diagnostic("authentication required");
            }
            public void closed(String reason){
                if(gen!=generation||closed)return;
                connectionFailed(reason);
            }
        };
        try {
            socket=nativeTransport?new NativeEventStream(this,origin,cookie,cursor,listener):new EventSocket(this,origin,listener);
        }catch(RuntimeException|LinkageError e){connectionFailed("Transport unavailable: "+e.getClass().getSimpleName());}
        main.postDelayed(()->{if(gen==generation&&connecting&&!closed){
            connectionFailed("Connection handshake timed out");
        }},20000);
    }

    private void connectionFailed(String reason){
        // A healthy stream's hourly renewal or network interruption should reconnect natively.
        // Only a failed native handshake/subscription selects the compatibility transport.
        boolean fallback=nativeTransport&&(!connected||!eventFeed)&&getSharedPreferences("hub",0).getString("transport","auto").equals("auto");
        if(fallback)nativeRetryAfter=SystemClock.elapsedRealtime()+30*60*1000L;
        lastError=reason;diagnostic(reason+" transport="+transport+" fallback="+fallback);
        disconnect();
        if(fallback){status="正在切换兼容连接";render();main.removeCallbacks(retry);main.postDelayed(retry,250);}
        else scheduleRetry();
    }
    private void reconnect(String text) {
        disconnect();main.removeCallbacks(retry);status=text;render();connect();
    }
    private void scheduleRetry(){
        status="连接中断，正在重连";render();
        if(closed||authBlocked||currentNetwork==null)return;
        long delay=Math.min(30000,1000L<<Math.min(attempt++,5));
        delay+=new java.util.Random().nextInt(500);
        main.removeCallbacks(retry);main.postDelayed(retry,delay);
        Log.i(TAG,"reconnect scheduled in "+delay+"ms");
    }
    static String cursorKey(String origin){return "notice.cursor:"+origin;}
    static void stopMonitoring(Context context){
        android.content.SharedPreferences prefs=context.getSharedPreferences("hub",0);
        prefs.edit().putBoolean("monitor",false).remove("monitorRun").remove(cursorKey(prefs.getString("origin",""))).apply();
    }
    private void saveCursor(String value){
        cursor=value;
        getSharedPreferences("hub",0).edit().putString(cursorKey(origin),value).apply();
    }
    private boolean alreadyReceived(String value){
        if(value.isEmpty())return true;
        if(value.equals(cursor))return true;
        int a=value.lastIndexOf(':'),b=cursor.lastIndexOf(':');
        if(a<0||b<0||!value.substring(0,a).equals(cursor.substring(0,b)))return false;
        try{return Long.parseLong(value.substring(a+1))<=Long.parseLong(cursor.substring(b+1));}catch(NumberFormatException e){return false;}
    }
    private void message(JSONObject msg) {
        String type=msg.optString("t");
        if(type.equals("overview")) {
            hostNames=HubModel.hostNames(msg);tasks=HubModel.tasks(msg);snapshotReady=true;
            onlineHosts.clear();for(JSONObject h:HubModel.objects(msg.optJSONArray("hosts"))){JSONObject c=h.optJSONObject("config");if(c!=null&&h.optString("status").equals("online"))onlineHosts.add(c.optString("id"));}
            clearAnswered(msg);render();
        } else if(type.equals("native.status")) {
            String host=msg.optString("host");devinHosts.add(host);
            devinTasks.put(host,HubModel.devinTasks(msg,hostNames.getOrDefault(host,host)));
            if(msg.optBoolean("muted"))for(android.service.notification.StatusBarNotification n:notifications.getActiveNotifications())
                if(n.getTag()!=null&&n.getTag().startsWith("devin:"+Uri.encode(host)+":"))notifications.cancel(n.getTag(),n.getId());
            render();
        } else if(type.equals("notification.sync")) {
            eventFeed=true;feedPending=false;
            // A fresh subscription has no replay: preserve live notices received during its handshake.
            if(!resuming)for(JSONObject event:new ArrayList<>(earlyEvents))notice(event,false);
            earlyEvents.clear();
            if(msg.optBoolean("gap"))diagnostic("notification history gap: replay limited to retained events");
            saveCursor(msg.optString("cursor"));
        } else if(type.equals("notification.event")) {
            eventFeed=true;feedPending=false;earlyEvents.clear();
            String next=msg.optString("cursor");
            if(alreadyReceived(next))return;
            JSONObject event=msg.optJSONObject("event");
            if(event==null)return;
            notice(event,msg.optBoolean("replay"));saveCursor(next);
        } else if(type.equals("notify")||type.equals("page.notify")||type.equals("companion.reply")||type.equals("native.notify")) {
            if(eventFeed)return;
            if(feedPending){if(earlyEvents.size()<256)earlyEvents.add(msg);}else notice(msg,false);
        }
    }
    private static String paneTag(String host,String pane){return "pane:"+Uri.encode(host)+":"+Uri.encode(pane);}
    private void clearAnswered(JSONObject overview){
        Set<String> online=new HashSet<>(), present=new HashSet<>(), resolved=new HashSet<>();
        for(JSONObject host:HubModel.objects(overview.optJSONArray("hosts"))){
            JSONObject config=host.optJSONObject("config");
            if(config==null||!host.optString("status").equals("online"))continue;
            String id=config.optString("id");online.add(id);
            for(JSONObject session:HubModel.objects(host.optJSONArray("sessions")))
                for(JSONObject window:HubModel.objects(session.optJSONArray("windows")))
                    for(JSONObject pane:HubModel.objects(window.optJSONArray("panes"))){
                        String key=id+":"+pane.optString("id");present.add(key);
                        JSONObject agent=pane.optJSONObject("agent");
                        String state=agent==null?"unknown":agent.optString("state");
                        if(pane.optBoolean("dead")||state.equals("working")||state.equals("idle"))resolved.add(key);
                    }
        }
        for(android.service.notification.StatusBarNotification item:notifications.getActiveNotifications()){
            Bundle extras=item.getNotification().extras;
            String host=extras.getString("inyon.host",""),pane=extras.getString("inyon.pane","");
            if(!extras.getBoolean("inyon.waiting")||!origin.equals(extras.getString("inyon.origin"))){
                // Upgrade cleanup for the previous release's per-kind waiting tag.
                String tag=item.getTag();
                if(item.getId()!=100||tag==null||!tag.endsWith(":waiting")||extras.containsKey("inyon.origin"))continue;
                String key=tag.substring(0,tag.length()-8);int colon=key.indexOf(':');
                if(colon<0)continue;host=key.substring(0,colon);pane=key.substring(colon+1);
            }
            String key=host+":"+pane;
            // Offline, unidentified agents and unknown states are not evidence of an answer.
            if(online.contains(host)&&(!present.contains(key)||resolved.contains(key)))notifications.cancel(item.getTag(),item.getId());
        }
    }
    private void notice(JSONObject msg,boolean replay){
        String type=msg.optString("t"),host=msg.optString("host"),pane=msg.optString("pane");
        boolean page=type.equals("page.notify"),companion=type.equals("companion.reply"),devin=type.equals("native.notify");
        if(!page&&!companion&&!devin&&!type.equals("notify"))return;
        String kind=devin?"done":companion?(msg.optBoolean("error")?"error":"done"):msg.optString("kind",type);
        if(companion&&!eventFeed){
            String id=msg.optString("id");
            if(!id.isEmpty()&&!companionIds.add(id))return;
            while(companionIds.size()>256)companionIds.remove(companionIds.iterator().next());
        }
        receivedEvents++;
        boolean attention=kind.equals("waiting")||kind.equals("permission")||kind.equals("approval");
        String path=devin?"/?native="+Uri.encode(host)+"&session="+Uri.encode(msg.optString("session")):page?"/pages/"+Uri.encode(host)+"/"+Uri.encode(msg.optString("slug")):
            pane.isEmpty()?"/machines/"+Uri.encode(host):HubModel.panePath(host,pane);
        String tag=devin?"devin:"+Uri.encode(host)+":"+Uri.encode(msg.optString("session")):page?"page:"+Uri.encode(host)+":"+Uri.encode(msg.optString("slug")):
            pane.isEmpty()?"host:"+Uri.encode(host):paneTag(host,pane);
        // Completion clears an old question even when completion alerts are disabled.
        if(kind.equals("done")||kind.equals("error")){notifications.cancel(tag,100);notifications.cancel(host+":"+pane+":waiting",100);}
        android.content.SharedPreferences prefs=getSharedPreferences("hub",0);
        if(page&&!prefs.getBoolean("notifyPages:"+origin,true))return;
        if(kind.equals("done")&&!prefs.getBoolean("notifyDone:"+origin,true))return;
        String heading=HubModel.eventTitle(msg,kind,hostNames);
        alert(heading,companion?msg.optString("text"):HubModel.notificationBody(msg,heading),path,tag,attention,host,pane,replay);
        diagnostic("received event kind="+kind+" replay="+replay+" background="+!MainActivity.visible);
    }
    private void render() {
        render(false);
    }
    private void render(boolean force) {
        List<HubModel.Task> combined=new ArrayList<>();
        combined.addAll(tasks.values()); // Hub already removes duplicate native/tmux rows.
        for(Map.Entry<String,LinkedHashMap<String,HubModel.Task>> entry:devinTasks.entrySet())if(onlineHosts.contains(entry.getKey())){
            for(HubModel.Task task:entry.getValue().values()){task.hostName=hostNames.getOrDefault(task.host,task.host);combined.add(task);}
        }
        List<HubModel.Task> active=new ArrayList<>();
        for(HubModel.Task t:combined)if(t.state.equals("working"))active.add(t);
        List<HubModel.Task> waiting=new ArrayList<>();
        for(HubModel.Task t:combined)if(t.state.equals("waiting"))waiting.add(t);

        String title="Inyon · "+status,body="连接恢复后更新会话状态";
        boolean ready=connected&&snapshotReady;
        boolean promote=ready;
        critical=ready?HubModel.capsule(active.size(),waiting.size()):"重连中";
        if(ready){
            title=active.size()+"活跃";
            body=active.isEmpty()?"当前没有活跃会话。":title+"："+HubModel.taskList(active);
            if(!waiting.isEmpty()){
                body+="\n"+waiting.size()+"个会话需操作：";
                body+=HubModel.taskList(waiting);title="需操作 · "+title;
            }
            status="已连接 · "+title;
        }
        String signature=title+"\n"+body+"\n"+promote;
        if(!force&&signature.equals(lastDisplay))return;
        lastDisplay=signature;
        Notification n=buildMonitor(title,body,promote,ready&&!waiting.isEmpty(),ready&&!active.isEmpty()&&waiting.isEmpty());
        notifications.notify(MONITOR,n);
        diagnostic("monitor updated active="+active.size()+" connected="+connected+" promotionRequested="+promote+" foregroundRestore="+force+" flags="+n.flags);
    }
    private Notification buildMonitor(String title,String body,boolean promote,boolean attention,boolean working){
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_status_inyon)
            .setColor(attention?ATTENTION_COLOR:Notification.COLOR_DEFAULT)
            .setLargeIcon(launcherIcon)
            .setContentTitle(title).setContentText(body).setContentIntent(openSettings())
            .setOngoing(true).setOnlyAlertOnce(true).setWhen(0).setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setStyle(new Notification.BigTextStyle().bigText(body));
        if(working) {
            // System-owned animation: no app timer, repeated notify calls or wake lock.
            boolean styled=false;
            if(Build.VERSION.SDK_INT>=36) {
                try {
                    Class<?> type=Class.forName("android.app.Notification$ProgressStyle");
                    Notification.Style progress=(Notification.Style)type.getConstructor().newInstance();
                    type.getMethod("setProgressIndeterminate",boolean.class).invoke(progress,true);
                    b.setStyle(progress);styled=true;
                } catch(ReflectiveOperationException e) { Log.w(TAG,"ProgressStyle unavailable; using standard progress bar"); }
            }
            if(!styled)b.setProgress(0,0,true);
        }
        if(promote && Build.VERSION.SDK_INT>=36){
            try{
                Notification.Builder.class.getMethod("setRequestPromotedOngoing",boolean.class).invoke(b,true);
                Notification.Builder.class.getMethod("setShortCriticalText",String.class).invoke(b,critical);
            }catch(ReflectiveOperationException e){Log.w(TAG,"Live Updates API not available");}
        }
        return b.build();
    }
    private PendingIntent openSettings(){
        Intent i=new Intent(this,MainActivity.class).setAction("tech.inyon.hub.SETTINGS")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this,2,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
    private PendingIntent open(String path){
        Intent i=new Intent(this,MainActivity.class).putExtra("path",path).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.setData(Uri.parse("inyon-internal:"+Uri.encode(path)));
        return PendingIntent.getActivity(this,0,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
    private void alert(String title,String body,String path,String tag,boolean attention,String host,String pane,boolean replay){
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
        Bundle extras=new Bundle();extras.putString("inyon.origin",origin);extras.putString("inyon.host",host);extras.putString("inyon.pane",pane);extras.putBoolean("inyon.waiting",attention);
        Notification n=new Notification.Builder(this,ALERTS).setSmallIcon(R.drawable.ic_status_inyon)
            .setColor(attention?ATTENTION_COLOR:Notification.COLOR_DEFAULT)
            .setLargeIcon(launcherIcon)
            .setContentTitle(title).setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body))
            .addExtras(extras).setOnlyAlertOnce(replay).setContentIntent(open(path)).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
        notifications.notify(tag,100,n);
    }
    @Override public void onTaskRemoved(Intent root){
        // Also record ON removals: foreground keepalive must stop even if monitoring continues.
        android.content.SharedPreferences prefs=getSharedPreferences("hub",0);
        android.content.SharedPreferences.Editor removed=prefs.edit().putBoolean(TASK_DISMISSED,true);
        boolean background=prefs.getBoolean("monitor",true);
        if(!background)removed.remove(cursorKey(origin));
        removed.commit();
        if(!background){
            // Task removal is an intentional stop when background notifications are off.
            // Drop the cursor so reopening does not replay work from this disabled interval.
            closed=true;disconnect();main.removeCallbacksAndMessages(null);
            if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();
            stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
            diagnostic("task removed; background notifications disabled; monitor stopped");
            return;
        }
        updateWakeLock();
        diagnostic("task removed; background notifications enabled; monitor continues");
    }
    @Override public void onDestroy(){
        closed=true;running=false;connected=false;++generation;main.removeCallbacksAndMessages(null);
        if(socket!=null)socket.cancel();
        if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();
        if(networkCallback!=null)try{connectivity.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}
        stopForeground(STOP_FOREGROUND_REMOVE);status="监控已停止";Log.i(TAG,"monitor stopped");super.onDestroy();
    }
    @Override public IBinder onBind(Intent i){return null;}
}
