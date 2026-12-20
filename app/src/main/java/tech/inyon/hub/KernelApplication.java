package tech.inyon.hub;
import android.app.Application;
import android.os.*;
import android.webkit.WebView;
import android.util.Log;
import java.io.File;
import java.util.ArrayList;
import com.norman.webviewup.lib.WebViewReplace;
import com.norman.webviewup.lib.source.UpgradeAssetSource;
import com.norman.webviewup.lib.source.UpgradeSource;

/** Select the engine before UI or notification WebViews are created. */
public final class KernelApplication extends Application {
    static boolean ready=false;
    static String error="",description="系统 WebView";
    private static final ArrayList<Runnable> pending=new ArrayList<>();
    static void whenReady(Runnable callback){if(ready)callback.run();else pending.add(callback);}
    private void finish(Throwable failure){
        if(failure!=null){error=failure.getClass().getSimpleName()+": "+failure.getMessage();Log.e("InyonKernel","load failed",failure);}
        ready=true;for(Runnable r:new ArrayList<>(pending))r.run();pending.clear();
    }
    @Override public void onCreate(){
        super.onCreate();
        if(!getPackageName().equals(Application.getProcessName()))return;
        // Resolve once per installation, before CookieManager or any WebView.
        // This private preference survives process death and APK updates. Backup
        // is disabled in the manifest; clearing data/uninstalling resets it.
        android.content.SharedPreferences selection=getSharedPreferences("webview_engine",MODE_PRIVATE);
        String engine=selection.getString("choice",null);
        android.content.pm.PackageInfo systemProvider=null;
        try {
            if(engine==null||engine.startsWith("system:"))systemProvider=WebView.getCurrentWebViewPackage();
            String provider=systemProvider==null?null:systemProvider.packageName;
            String resolved=WebViewEnginePolicy.resolve(engine,provider);
            if(engine==null){
                if(!selection.edit().putString("choice",resolved).commit())
                    throw new IllegalStateException("Cannot save WebView engine choice");
                Log.i("InyonKernel","saved engine choice="+resolved);
            }
            engine=resolved;
        }catch(Exception e){finish(e);return;}
        if(engine.startsWith("system:")){
            // Preserve the original system-WebView profile. No bundled loader,
            // asset extraction or hooks run on this path.
            description="系统："+systemProvider.packageName+" "+systemProvider.versionName;
            Log.i("InyonKernel","ready "+description);finish(null);return;
        }
        Log.i("InyonKernel","using saved bundled engine choice");
        // Keep the existing bundled-engine profile, separate from the original
        // system profile so switching providers cannot downgrade its databases.
        WebView.setDataDirectorySuffix("inyon");
        UpgradeAssetSource source=new UpgradeAssetSource(this,"webview146.apk","146.0.7680.164-min29"){
            @Override protected void onSuccess(){
                File marker=new File(getLibsPath(),"inyon-146-ready");
                File lib=new File(getLibsPath(),"arm64-v8a/libwebviewchromium.so");
                if(marker.isFile()&&lib.isFile()&&lib.length()>100000000&&new File(getApkPath()).length()==229131407L)return;
                super.onSuccess();
                try{marker.createNewFile();}catch(java.io.IOException e){throw new RuntimeException(e);}
            }
        };
        // Asset copying/decompression is never performed on the UI thread.
        new Thread(()->source.prepare(new UpgradeSource.OnPrepareCallback(){
            public void onPrepareProcess(UpgradeSource s,float percent){}
            public void onPrepareError(UpgradeSource s,Throwable error){finish(error);}
            public void onPrepareSuccess(UpgradeSource s){
                try{
                    WebViewReplace.replace(KernelApplication.this,source.getApkPath(),source.getLibsPath());
                    android.content.pm.PackageInfo info=WebView.getCurrentWebViewPackage();
                    if(info==null||!"146.0.7680.164".equals(info.versionName))throw new IllegalStateException("Unexpected WebView provider");
                    description="内置："+info.packageName+" "+info.versionName;
                    Log.i("InyonKernel","ready "+description);finish(null);
                }catch(Throwable e){finish(e);}
            }
        }),"Inyon-kernel-prepare").start();
    }
}
