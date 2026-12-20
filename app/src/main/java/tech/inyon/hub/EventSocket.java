package tech.inyon.hub;

import android.content.Context;
import android.os.*;
import android.webkit.*;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;

/** An isolated, script-only Chromium transport. No remote HTML or JavaScript bridge on the Hub UI. */
final class EventSocket implements EventConnection {
    private WebView engine;
    private final Handler main=new Handler(Looper.getMainLooper());
    private boolean cancelled=false;
    EventSocket(Context context,String origin,Listener listener) {
        engine=new WebView(context);
        WebSettings s=engine.getSettings();s.setJavaScriptEnabled(true);s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        engine.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r){if(r.getUrl().toString().equals(origin+"/api/session"))return null;return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));}
            @Override public boolean onRenderProcessGone(WebView w,RenderProcessGoneDetail detail){
                if(engine==w)engine=null;w.destroy();
                main.post(()->{if(!cancelled)listener.closed("WebView renderer ended");});return true;
            }
        });
        engine.addJavascriptInterface(new Object(){
            @JavascriptInterface public void event(String kind,String text){main.post(()->{
                if(cancelled)return;
                switch(kind){case "open":listener.open();break;case "text":listener.text(text);break;case "close":listener.closed("WebView socket closed");break;case "auth":listener.signedOut();break;}
            });}
        },"InyonEvents");
        String ws=origin.replaceFirst("^https:","wss:")+"/ws?catalog=2";
        String html="<!doctype html><meta charset='utf-8'><script>"+
            "let socket; async function connect(){try{const response=await fetch('/api/session',{credentials:'include'}); const session=await response.json(); if(!session.authed){InyonEvents.event('auth','');return;}}catch(e){InyonEvents.event('close','');return;}socket=new WebSocket("+JSONObject.quote(ws)+");"+
            "socket.onopen=()=>InyonEvents.event('open','');"+
            "socket.onmessage=e=>InyonEvents.event('text',e.data);"+
            "socket.onclose=()=>InyonEvents.event('close','');} connect();"+
            "function send(text){if(socket&&socket.readyState===1)socket.send(text)}"+
            "</script>";
        engine.loadDataWithBaseURL(origin+"/",html,"text/html","UTF-8",null);
    }
    public void send(String text){if(!cancelled&&engine!=null)engine.evaluateJavascript("send("+JSONObject.quote(text)+")",null);}
    public void cancel(){if(cancelled)return;cancelled=true;if(engine==null)return;engine.removeJavascriptInterface("InyonEvents");engine.stopLoading();engine.destroy();engine=null;}
}
