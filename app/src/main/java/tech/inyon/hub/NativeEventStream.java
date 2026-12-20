package tech.inyon.hub;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import org.chromium.net.*;
import org.chromium.net.impl.NativeCronetProvider;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Chromium networking without a WebView/JS renderer. No Play services or proxy dependency. */
final class NativeEventStream implements EventConnection {
    private static final ExecutorService NETWORK=Executors.newSingleThreadExecutor();
    private static CronetEngine engine; // Constructed and accessed on NETWORK; reused across reconnects.
    static volatile String version="";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Listener listener;
    private volatile boolean cancelled;
    private volatile UrlRequest request;
    NativeEventStream(Context context,String origin,String cookie,String cursor,Listener listener) {
        this.listener=listener;
        Context app=context.getApplicationContext();
        NETWORK.execute(()->{
            try {
                if(cancelled)return;
                if(engine==null)engine=new NativeCronetProvider(app).createBuilder()
                    .enableQuic(false).enableHttp2(true).enableHttpCache(CronetEngine.Builder.HTTP_CACHE_DISABLED,0).build();
                version=engine.getVersionString();
                String url=origin+"/api/monitor/events?catalog=2"+(cursor.isEmpty()?"":"&after="+Uri.encode(cursor));
                EventStreamParser parser=new EventStreamParser();
                request=engine.newUrlRequestBuilder(url,new UrlRequest.Callback(){
                    @Override public void onRedirectReceived(UrlRequest r,UrlResponseInfo i,String next){fail("Native redirect refused");}
                    @Override public void onResponseStarted(UrlRequest r,UrlResponseInfo info){
                        int code=info.getHttpStatusCode();
                        if(code==401){main.post(()->{if(!cancelled){cancel();listener.signedOut();}});return;}
                        String type="";
                        for(Map.Entry<String,String> h:info.getAllHeadersAsList())if(h.getKey().equalsIgnoreCase("content-type"))type=h.getValue();
                        if(code!=200||!type.toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream")){fail("Native HTTP "+code+" (no event stream)");return;}
                        main.post(()->{
                            if(cancelled)return;
                            // Same-origin response only; redirects are never followed with a cookie.
                            for(Map.Entry<String,String> h:info.getAllHeadersAsList())if(h.getKey().equalsIgnoreCase("set-cookie"))CookieManager.getInstance().setCookie(origin,h.getValue());
                            CookieManager.getInstance().flush();
                            listener.open();
                            if(!cancelled)r.read(ByteBuffer.allocateDirect(16384));
                        });
                    }
                    @Override public void onReadCompleted(UrlRequest r,UrlResponseInfo info,ByteBuffer buffer){
                        if(cancelled)return;
                        try {
                            buffer.flip();List<String> frames=parser.read(buffer);buffer.clear();
                            // Backpressure: read again only after the UI/service thread consumed this chunk.
                            main.post(()->{if(cancelled)return;for(String text:frames){if(cancelled)return;listener.text(text);}if(!cancelled)r.read(buffer);});
                        }catch(RuntimeException e){fail("Invalid or oversized event stream");}
                    }
                    @Override public void onSucceeded(UrlRequest r,UrlResponseInfo info){fail("Native stream ended");}
                    @Override public void onFailed(UrlRequest r,UrlResponseInfo info,CronetException error){
                        // No URLs, cookies or event contents in diagnostics.
                        String detail=error instanceof NetworkException?" network code="+((NetworkException)error).getErrorCode():"";
                        fail("Native connection failed"+detail);
                    }
                },NETWORK).addHeader("Cookie",cookie).addHeader("Origin",origin).addHeader("Accept","text/event-stream").build();
                if(cancelled)request.cancel();else request.start();
            }catch(RuntimeException|LinkageError e){fail("Native engine unavailable: "+e.getClass().getSimpleName());}
        });
    }
    private void fail(String why){main.post(()->{if(!cancelled){cancel();listener.closed(why);}});}
    // Read-only stream: subscriptions and heartbeat are supplied by Hub. No per-tick HTTP requests.
    public void send(String text){}
    public void cancel(){cancelled=true;UrlRequest r=request;if(r!=null)r.cancel();}
}
