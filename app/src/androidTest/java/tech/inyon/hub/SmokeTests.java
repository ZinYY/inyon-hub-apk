package tech.inyon.hub;
import android.app.*;
import android.os.*;
import org.json.*;
import java.util.*;

/** Device-side tests; no live Hub sessions are changed. */
public class SmokeTests extends Instrumentation {
    private int count;
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    private void check(boolean value,String label){if(!value)throw new AssertionError(label);count++;}
    @Override public void onStart(){
        Bundle result=new Bundle();
        try {
            check(HubModel.origin("https://example.com:4777/").equals("https://example.com:4777"),"HTTPS port preserved");
            for(String bad:new String[]{"http://example.com","javascript:alert(1)","https://user:pass@example.com/","https://example.com/path","https://example.com/?token=secret","https://example.com/#fragment"}){
                boolean refused=false;try{HubModel.origin(bad);}catch(IllegalArgumentException e){refused=true;}check(refused,"reject unsafe origin");
            }
            String json="{\"hosts\":[{\"status\":\"online\",\"config\":{\"id\":\"mac\"},\"sessions\":[{\"name\":\"San Diego\",\"windows\":[{\"panes\":[{\"id\":\"%35\",\"agent\":{\"kind\":\"codex\",\"state\":\"working\"}}]}]}]}]}";
            JSONObject message=new JSONObject(json);
            HubModel.Task task=HubModel.tasks(message).get("mac:%35");
            check(task!=null&&task.busy()&&task.path.equals("/m/mac/p/35"),"active task routes to correct pane");
            JSONObject host=message.getJSONArray("hosts").getJSONObject(0);
            host.put("status","error");check(HubModel.tasks(message).isEmpty(),"offline host does not keep stale capsule");
            host.put("status","online");
            JSONObject pane=host.getJSONArray("sessions").getJSONObject(0).getJSONArray("windows").getJSONObject(0).getJSONArray("panes").getJSONObject(0);
            pane.getJSONObject("agent").put("state","idle");check(!HubModel.tasks(message).get("mac:%35").busy(),"completed task leaves capsule");
            pane.getJSONObject("agent").put("state","waiting");check(HubModel.tasks(message).get("mac:%35").busy(),"approval remains active");
            pane.put("dead",true);check(HubModel.tasks(message).isEmpty(),"dead pane leaves capsule");
            if(Build.VERSION.SDK_INT>=36){
                Notification.Builder b=new Notification.Builder(getTargetContext(),"inyon_monitor").setSmallIcon(tech.inyon.hub.R.drawable.ic_inyon).setContentTitle("San Diego itinerary").setOngoing(true);
                Notification.Builder.class.getMethod("setRequestPromotedOngoing",boolean.class).invoke(b,true);
                Notification n=b.build();
                check(n.extras.getBoolean("android.requestPromotedOngoing"),"public promotion API available");
                check((boolean)Notification.class.getMethod("hasPromotableCharacteristics").invoke(n),"notification eligible for promotion");
            }
            titleTests();
            deliveredTitleTests();
            parserTests();
            result.putString("stream","\nPASS "+count+" device assertions\n");finish(Activity.RESULT_OK,result);
        }catch(Throwable e){result.putString("stream","\nFAIL "+e+"\n");finish(Activity.RESULT_CANCELED,result);}
    }
    private void titleTests() throws Exception {
        Map<String,String> hosts=new LinkedHashMap<>();hosts.put("laptop","Renamed machine");
        JSONObject event=new JSONObject().put("t","notify").put("host","laptop").put("pane","%3")
            .put("title","SanDiego_Paper (Test Mac): 完成").put("body","Walk ready");
        check(HubModel.eventTitle(event,"done",hosts).equals("SanDiego_Paper (Test Mac): 完成"),"event preserves session and machine at completion time");
        event.put("title","SanDiego_Paper (Test Mac): 待操作");
        check(HubModel.eventTitle(event,"waiting",hosts).equals("SanDiego_Paper (Test Mac): 待操作"),"waiting heading unchanged");
        hosts.clear();
        check(HubModel.eventTitle(event,"waiting",hosts).equals("SanDiego_Paper (Test Mac): 待操作"),"replay needs no overview or session cache");
        check(HubModel.notificationBody(event,"SanDiego_Paper (Test Mac): 待操作").equals("Walk ready"),"heading not repeated in body");
        event.put("t","native.notify").put("title","Devin (Test Mac): 完成");
        check(HubModel.eventTitle(event,"done",hosts).equals("Devin (Test Mac): 完成"),"Devin title unchanged");
        event.put("t","notify").put("title","Test Mac is offline");
        check(HubModel.eventTitle(event,"offline",hosts).equals("Test Mac is offline"),"machine event preserves Hub title too");
        check(HubModel.panePath("laptop","%3").equals("/m/laptop/p/3"),"notification destination independent of heading");
    }
    private void deliveredTitleTests() throws Exception {
        // Exercise the actual service notice -> Android NotificationManager path without
        // starting a second monitor, opening a network connection or touching real tasks.
        android.content.Context context=getTargetContext();
        NotificationManager manager=context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(MonitorService.ALERTS,"任务完成与需要确认",NotificationManager.IMPORTANCE_HIGH));
        MonitorService service=new MonitorService();
        java.lang.reflect.Method attach=android.content.ContextWrapper.class.getDeclaredMethod("attachBaseContext",android.content.Context.class);
        attach.setAccessible(true);attach.invoke(service,context);
        java.lang.reflect.Field field=MonitorService.class.getDeclaredField("notifications");field.setAccessible(true);field.set(service,manager);
        field=MonitorService.class.getDeclaredField("origin");field.setAccessible(true);field.set(service,"https://notification-test.invalid");
        java.lang.reflect.Method notice=MonitorService.class.getDeclaredMethod("notice",JSONObject.class,boolean.class);notice.setAccessible(true);
        String host="notification-title-test",pane="%fixture";
        String[] tags={"pane:"+host+":%25fixture","devin:"+host+":park"};
        try {
            for(String kind:new String[]{"done","waiting"}){
                String title="SanDiego_Paper (Test Mac): "+(kind.equals("done")?"完成":"待操作");
                JSONObject event=new JSONObject().put("t","notify").put("host",host).put("pane",pane).put("kind",kind).put("title",title).put("body","Balboa Park test reply");
                notice.invoke(service,event,false);SystemClock.sleep(300);
                android.service.notification.StatusBarNotification delivered=null;
                for(android.service.notification.StatusBarNotification n:manager.getActiveNotifications())
                    if(n.getId()==100&&host.equals(n.getNotification().extras.getString("inyon.host")))delivered=n;
                check(delivered!=null,"native "+kind+" notification delivered");
                Notification n=delivered.getNotification();
                check(title.equals(n.extras.getString(Notification.EXTRA_TITLE)),"native "+kind+" uses frozen tmux title");
                check("Balboa Park test reply".equals(n.extras.getString(Notification.EXTRA_TEXT)),"native body does not repeat heading");
                check(n.extras.getBoolean("inyon.waiting")==kind.equals("waiting"),"native attention classification unchanged");
                check(n.contentIntent!=null,"native session navigation retained");
            }
            JSONObject event=new JSONObject().put("t","native.notify").put("host",host).put("session","park").put("title","Devin (Test Mac): 完成").put("body","San Diego walk ready");
            notice.invoke(service,event,true);SystemClock.sleep(300);
            boolean found=false;
            for(android.service.notification.StatusBarNotification n:manager.getActiveNotifications())
                if(tags[1].equals(n.getTag()))found="Devin (Test Mac): 完成".equals(n.getNotification().extras.getString(Notification.EXTRA_TITLE));
            check(found,"native Devin replay delivered with Devin title");
        } finally {
            for(android.service.notification.StatusBarNotification n:manager.getActiveNotifications())
                if(host.equals(n.getNotification().extras.getString("inyon.host")))manager.cancel(n.getTag(),n.getId());
        }
    }
    private void parserTests(){
        String wire=": keepalive\r\n\r\ndata: {\"text\":\"San Diego ☀️\"}\r\n\r\ndata: first\ndata: second\n\n";
        byte[] bytes=wire.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for(int split=1;split<bytes.length;split++){
            EventStreamParser parser=new EventStreamParser();
            java.util.List<String> frames=new java.util.ArrayList<>();
            frames.addAll(parser.read(java.nio.ByteBuffer.wrap(bytes,0,split)));
            frames.addAll(parser.read(java.nio.ByteBuffer.wrap(bytes,split,bytes.length-split)));
            check(frames.equals(java.util.Arrays.asList("{\"text\":\"San Diego ☀️\"}","first\nsecond")),"SSE split "+split);
        }
        EventStreamParser parser=new EventStreamParser();
        check(parser.read(java.nio.ByteBuffer.wrap("data: partial".getBytes(java.nio.charset.StandardCharsets.UTF_8))).isEmpty(),"incomplete event never delivered");
        byte[] huge=new byte[2*1024*1024+1];java.util.Arrays.fill(huge,(byte)'x');
        boolean bounded=false;try{new EventStreamParser().read(java.nio.ByteBuffer.wrap(huge));}catch(IllegalArgumentException expected){bounded=true;}
        check(bounded,"malformed event bounded");
    }
}
