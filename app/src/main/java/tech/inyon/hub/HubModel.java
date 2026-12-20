package tech.inyon.hub;

import org.json.*;
import java.util.*;
import android.net.Uri;

/** Status-only projection. No transcript, terminal data or passwords are retained here. */
final class HubModel {
    static final class Task {
        String key, title, host, hostName, pane, agent, state, detail, path;
        boolean busy() { return state.equals("working") || state.equals("waiting") || !detail.isEmpty(); }
    }
    static LinkedHashMap<String,Task> tasks(JSONObject message) {
        LinkedHashMap<String,Task> result = new LinkedHashMap<>();
        JSONArray hosts = message.optJSONArray("hosts");
        if (hosts == null) return result;
        for (int h=0;h<hosts.length();h++) {
            JSONObject host = hosts.optJSONObject(h);
            if (host == null || !host.optString("status").equals("online")) continue;
            JSONObject config = host.optJSONObject("config");
            if (config == null) continue;
            for (JSONObject session : objects(host.optJSONArray("sessions")))
                for (JSONObject window : objects(session.optJSONArray("windows")))
                    for (JSONObject pane : objects(window.optJSONArray("panes"))) {
                        JSONObject agent = pane.optJSONObject("agent");
                        if (agent == null || pane.optBoolean("dead")) continue;
                        Task t = new Task();
                        t.host = config.optString("id"); t.hostName=config.optString("name",t.host); t.pane = pane.optString("id");
                        t.key = t.host+":"+t.pane;
                        t.agent = agent.optString("kind","Agent");
                        if(t.agent.equals("custom")) t.agent=agent.optString("custom",t.agent);
                        t.title = pane.optString("label");
                        if (t.title.isBlank()) t.title = session.optString("name","Conversation");
                        t.state = agent.optString("state","unknown");
                        t.detail = agent.optString("background","");
                        t.path = panePath(t.host,t.pane);
                        result.put(t.key,t);
                    }
        }
        return result;
    }
    static LinkedHashMap<String,Task> devinTasks(JSONObject message,String machine){
        LinkedHashMap<String,Task> result=new LinkedHashMap<>();
        if(!message.optBoolean("online"))return result;
        String host=message.optString("host");
        for(JSONObject row:objects(message.optJSONArray("sessions"))){
            Task task=new Task();task.host=host;task.hostName=machine;task.agent=row.optString("agent","devin");
            task.key=host+":devin:"+row.optString("id");task.title=task.agent.equals("codex")?"Codex":task.agent.equals("antigravity")?"AGY":"Devin";
            task.state=row.optString("state","unknown");task.detail="";task.pane=row.optString("pane","");
            task.path="/?native="+Uri.encode(host);result.put(task.key,task);
        }
        return result;
    }
    static List<JSONObject> objects(JSONArray arr) {
        List<JSONObject> result=new ArrayList<>();
        if (arr!=null) for(int i=0;i<arr.length();i++) if(arr.optJSONObject(i)!=null) result.add(arr.optJSONObject(i));
        return result;
    }
    static LinkedHashMap<String,String> hostNames(JSONObject message) {
        LinkedHashMap<String,String> names=new LinkedHashMap<>();
        for(JSONObject h:objects(message.optJSONArray("hosts"))){JSONObject c=h.optJSONObject("config");if(c!=null)names.put(c.optString("id"),c.optString("name",c.optString("id")));}
        return names;
    }
    static String taskList(List<Task> tasks) {
        List<String> labels=new ArrayList<>();
        for(Task t:tasks) labels.add((t.agent.equals("devin")?"Devin":t.title)+" ("+t.hostName+")");
        return String.join(", ",labels);
    }
    static String capsule(int working,int waiting){return waiting>0?"需操作":working>=10?"多活跃":working+"活跃";}
    static String notificationTitle(String label,String kind){
        String state;
        switch(kind){case "done": state="完成";break; case "waiting":case "permission":case "approval":state="待操作";break;case "offline":state="已离线";break;case "online":state="已上线";break;case "error":state="出现错误";break;default:state="新通知";}
        return label+"："+state;
    }
    static String eventTitle(JSONObject message,String kind,Map<String,String> hosts) {
        String type=message.optString("t");
        // Session notifications already carry the authoritative name, machine and state
        // from the Hub. Replays must not be relabelled from a newer overview snapshot.
        if(type.equals("notify")||type.equals("native.notify"))return message.optString("title");
        String host=message.optString("host");
        return notificationTitle(hosts.getOrDefault(host,host.isEmpty()?"Inyon":host),kind);
    }
    static String notificationBody(JSONObject message,String heading) {
        String title=message.optString("title"),body=message.optString("body");
        if(title.isEmpty()||title.equals(heading))return body;
        return body.isEmpty()||title.equals(body)?title:title+"\n"+body;
    }
    static String panePath(String host,String pane) {
        return "/m/"+Uri.encode(host)+"/p/"+Uri.encode(pane.startsWith("%")?pane.substring(1):pane);
    }
    static String origin(String value) {
        Uri u=Uri.parse(value.trim());
        if (!"https".equals(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null || u.getQuery()!=null || u.getFragment()!=null || !(u.getPath()==null || u.getPath().isEmpty() || u.getPath().equals("/"))) throw new IllegalArgumentException("请输入 HTTPS Hub 地址，不包含页面路径");
        return "https://"+u.getEncodedAuthority();
    }
}
