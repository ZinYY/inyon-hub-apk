package tech.inyon.hub;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.window.*;
import org.json.JSONObject;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.webkit.*;
import android.widget.*;

public final class MainActivity extends Activity {
    static volatile boolean visible=false, currentTerminal=false;
    static volatile String currentPath="/";
    private WebView web;
    private int pageLoads=0;
    private boolean backRegistered=false, rendererLost=false, monitorRestorePending=false, batteryCheckPending=true;
    private OnBackInvokedCallback backCallback;
    private Bundle restore;
    private LinearLayout root;
    private String origin="",lastCookie="",recoveryPath="/";
    private final Handler main=new Handler(Looper.getMainLooper());
    private ValueCallback<Uri[]> files;
    private final Runnable tick=new Runnable(){public void run(){
        if(!visible)return;
        checkLogin();
        updateBack();
        main.postDelayed(this,2000);
    }};
    @Override public void onCreate(Bundle state){
        setTheme(R.style.AppTheme);
        super.onCreate(state);
        restore=state;applyColors();
        if(!KernelApplication.ready){base();root.setPadding(dp(24),dp(64),dp(24),dp(24));root.addView(text("正在准备网页内核…",18));}
        KernelApplication.whenReady(()->{if(!isFinishing()&&!isDestroyed())openHubAfterKernel();});
    }
    private void openHubAfterKernel(){
        if(!KernelApplication.error.isEmpty()){
            base();root.setPadding(dp(24),dp(64),dp(24),dp(24));root.addView(text("网页内核加载失败："+KernelApplication.error,16));return;
        }
        CookieManager.getInstance().setAcceptCookie(true);
        origin=getSharedPreferences("hub",0).getString("origin","");
        if(origin.isEmpty())setup();else showHub(safePath(getIntent().getStringExtra("path")));
        if("tech.inyon.hub.SETTINGS".equals(getIntent().getAction()))main.post(this::menu);
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},1);
    }
    private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density);}
    private void base(){
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(background());
        setContentView(root);
    }
    private TextView text(String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(dark()?Color.rgb(241,240,236):Color.rgb(30,44,40));return t;}
    private void setup(){
        if(web!=null){web.destroy();web=null;}
        base();root.setPadding(dp(24),dp(64),dp(24),dp(24));
        TextView title=text("Inyon",32);root.addView(title);
        TextView intro=text("连接你的 Hub\n聊天、后台任务状态与通知",16);intro.setPadding(0,dp(12),0,dp(32));root.addView(intro);
        EditText address=new EditText(this);address.setSingleLine(true);address.setText(origin.isEmpty()?"":origin+"/");address.setHint("https://hub.example.com");address.setInputType(17);address.setTextSize(16);root.addView(address);
        Button connect=new Button(this);connect.setText("连接 Hub");root.addView(connect);
        TextView help=text("密码在 Hub 自己的登录页输入。\n开启后台通知后，按 Home 或划掉最近任务仍继续监控。",14);help.setPadding(0,dp(24),0,0);root.addView(help);
        connect.setOnClickListener(v->{try{
            String next=HubModel.origin(address.getText().toString());
            if(!next.equals(origin)){stopService(new Intent(this,MonitorService.class));getSystemService(NotificationManager.class).cancelAll();lastCookie="";}
            origin=next;getSharedPreferences("hub",0).edit().putString("origin",origin).putBoolean("monitor",true).apply();showHub("/");
        }catch(IllegalArgumentException e){address.setError(e.getMessage());}});
    }
    private void showHub(String path){
        rendererLost=false;
        base();
        Object retained=getLastNonConfigurationInstance();
        boolean reuse=web!=null;
        if(!reuse && retained instanceof WebView){web=(WebView)retained;reuse=true;((MutableContextWrapper)web.getContext()).setBaseContext(this);}
        if(web==null)web=new WebView(new MutableContextWrapper(this));
        if(web.getParent() instanceof ViewGroup)((ViewGroup)web.getParent()).removeView(web);
        web.setBackgroundColor(background());
        WebView.setWebContentsDebuggingEnabled((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0);
        WebSettings s=web.getSettings();s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);s.setMediaPlaybackRequiresUserGesture(true);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                String url=request.getUrl().toString();
                if(url.equals(origin)||url.startsWith(origin+"/"))return false;
                if(request.isForMainFrame()&&(url.startsWith("https://")||url.startsWith("http://"))){try{startActivity(new Intent(Intent.ACTION_VIEW,request.getUrl()));}catch(Exception ignored){}}
                return true;
            }
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){pageLoads++;}
            @Override public void onPageFinished(WebView view,String url){CookieManager.getInstance().flush();checkLogin();updateBack();}
            @Override public void doUpdateVisitedHistory(WebView view,String url,boolean reload){
                if(url.startsWith(origin+"/")){recoveryPath=safePath(url.substring(origin.length()));currentPath=Uri.parse(url).getPath();currentTerminal="terminal".equals(Uri.parse(url).getQueryParameter("view"));MonitorService.preferredPath=currentPath;}
                updateBack();
            }
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                // OEM background cleanup can reclaim Chromium. Handle every WebView sharing it,
                // otherwise Android terminates our process, including the notification service.
                rendererLost=true;
                if(view.getParent() instanceof ViewGroup)((ViewGroup)view.getParent()).removeView(view);
                if(web==view)web=null;
                view.destroy();
                if(visible)main.post(()->{if(web==null&&!isFinishing()&&!isDestroyed())showHub(recoveryPath);});
                return true;
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest req,WebResourceError error){if(req.isForMainFrame())Toast.makeText(MainActivity.this,"页面连接失败，可在通知 Settings 中刷新",Toast.LENGTH_LONG).show();}
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onShowFileChooser(WebView w,ValueCallback<Uri[]> cb,FileChooserParams params){
                if(files!=null)files.onReceiveValue(null);files=cb;
                try{startActivityForResult(params.createIntent(),5);}catch(Exception e){files=null;cb.onReceiveValue(null);}return true;
            }
        });
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        if(!reuse){
            Bundle saved=restore==null||getIntent().hasExtra("path")?null:restore.getBundle("web");
            if(saved==null || web.restoreState(saved)==null)web.loadUrl(origin+safePath(path));
        }
        restore=null;
        updateBack();
    }
    private static String safePath(String p){return p!=null&&p.startsWith("/")&&!p.startsWith("//")&&!p.contains("\\")?p:"/";}
    private void checkLogin(){
        if(origin.isEmpty()||web==null)return;
        syncNotificationPreferences();
        String c=CookieManager.getInstance().getCookie(origin);
        if(c==null||!c.contains("inyon_session=")){
            if(!lastCookie.isEmpty()){stopService(new Intent(this,MonitorService.class));lastCookie="";}
            return;
        }
        if(monitorRestorePending||!c.equals(lastCookie)||!MonitorService.running){
            if(!c.equals(lastCookie))CookieManager.getInstance().flush();
            lastCookie=c;
            startForegroundService(new Intent(this,MonitorService.class).setAction(monitorRestorePending?MonitorService.ACTION_REFRESH:"start"));
            monitorRestorePending=false;
        }
        // Ask while the authenticated App is visible, never from the background service.
        // Focus defers this until any notification permission dialog has finished.
        if(batteryCheckPending&&visible&&hasWindowFocus()){
            batteryCheckPending=false;requestBatteryExemption(true);
        }
    }
    private void requestBatteryExemption(boolean automatic){
        if(!visible||isFinishing()||isDestroyed())return;
        if(getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())){
            if(!automatic)Toast.makeText(this,"已允许忽略电池优化；与两个后台开关独立",Toast.LENGTH_LONG).show();
            return;
        }
        android.content.SharedPreferences prefs=getSharedPreferences("hub",0);
        if(automatic&&prefs.getBoolean("batteryExemptionAsked",false))return;
        // Persist before opening Settings so cancelling or returning cannot create a prompt loop.
        prefs.edit().putBoolean("batteryExemptionAsked",true).apply();
        try{startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:"+getPackageName())));}
        catch(RuntimeException e){
            try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}
            catch(Exception ignored){Toast.makeText(this,"请在系统设置中允许 Inyon 忽略电池优化",Toast.LENGTH_LONG).show();}
        }
    }
    private void syncNotificationPreferences(){
        if(web==null||origin.isEmpty()||web.getUrl()==null||!web.getUrl().startsWith(origin+"/"))return;
        final String hub=origin;
        web.evaluateJavascript("(()=>{try{const s=JSON.parse(localStorage.getItem('inyon.settings.v2')||'{}');return {done:s.notifyDone!==false,pages:s.notifyPages!==false}}catch(e){return null}})()",result->{
            if(!hub.equals(origin))return;
            try{JSONObject prefs=new JSONObject(result);getSharedPreferences("hub",0).edit()
                .putBoolean("notifyDone:"+hub,prefs.optBoolean("done",true))
                .putBoolean("notifyPages:"+hub,prefs.optBoolean("pages",true)).apply();}catch(Exception ignored){}
        });
    }
    private void menu(){
        android.content.SharedPreferences prefs=getSharedPreferences("hub",0);
        LinearLayout switches=new LinearLayout(this);switches.setOrientation(LinearLayout.VERTICAL);switches.setPadding(dp(24),dp(12),dp(24),dp(8));
        Switch notify=new Switch(this);notify.setText("后台通知");notify.setChecked(prefs.getBoolean("monitor",true));notify.setPadding(0,dp(10),0,dp(10));switches.addView(notify);
        TextView notice=text("开启后，划掉最近任务仍继续监控，并允许系统回收、开机或更新后的自动恢复。关闭时，保留最近任务仍可在系统回收后恢复；划掉任务则停止，开机和更新不自动启动。当前通知、灵动岛和 Settings 不受影响。",13);switches.addView(notice);
        Switch foreground=new Switch(this);foreground.setText("前台保活");foreground.setChecked(prefs.getBoolean("foregroundKeepalive",true));foreground.setPadding(0,dp(16),0,dp(10));switches.addView(foreground);
        switches.addView(text("默认开启。只要最近任务还在，回到桌面或息屏后也使用 CPU 防休眠锁；划掉任务后不再通过此选项持锁。会增加耗电。",13));
        foreground.setOnCheckedChangeListener((button,on)->{
            prefs.edit().putBoolean("foregroundKeepalive",on).apply();
            if(MonitorService.running)startForegroundService(new Intent(this,MonitorService.class));
        });
        Switch reliable=new Switch(this);reliable.setText("后台保活");reliable.setChecked(prefs.getBoolean("reliableBackground",false));reliable.setPadding(0,dp(16),0,dp(10));switches.addView(reliable);
        switches.addView(text("监控运行期间始终使用 CPU 防休眠锁；开启后台通知后，划掉任务也继续持锁。会增加耗电，默认关闭。电池优化豁免独立申请。",13));
        notify.setOnCheckedChangeListener((button,on)->{
            prefs.edit().putBoolean("monitor",on).apply();
            monitorRestorePending=true;checkLogin();
        });
        reliable.setOnCheckedChangeListener((button,on)->{
            prefs.edit().putBoolean("reliableBackground",on).apply();
            if(MonitorService.running)startForegroundService(new Intent(this,MonitorService.class));

        });
        String[] options={"刷新网页","后台与通知设置","更换 Hub 地址","连接诊断"};
        new AlertDialog.Builder(this).setTitle("Inyon").setView(switches).setItems(options,(d,n)->{
            if(n==0&&web!=null)web.reload();
            if(n==1)backgroundSettings();
            if(n==2)setup();
            if(n==3)new AlertDialog.Builder(this).setTitle("连接诊断").setMessage("网页内核："+KernelApplication.description+"\n"+MonitorService.status+"\n通知通道："+MonitorService.transport+"\n最近连接错误："+MonitorService.lastError+"\n前台保活："+getSharedPreferences("hub",0).getBoolean("foregroundKeepalive",true)+"\n后台保活："+getSharedPreferences("hub",0).getBoolean("reliableBackground",false)+"\n页面加载："+pageLoads+"\n事件："+MonitorService.receivedEvents+"\n状态流量："+MonitorService.receivedBytes+" 字节\n电池优化豁免："+getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())+"\n通知权限："+getSystemService(NotificationManager.class).areNotificationsEnabled()+"\nLive Updates："+promotedPermission()).setPositiveButton("关闭",null).show();
        }).show();
    }
    private String promotedPermission(){try{return String.valueOf(NotificationManager.class.getMethod("canPostPromotedNotifications").invoke(getSystemService(NotificationManager.class)));}catch(Exception e){return "当前系统未提供此接口";}}
    private void backgroundSettings(){
        String[] options={"通知权限与通知类别","允许实时更新 / 上岛","申请电池优化豁免","应用后台运行设置","通知连接方式"};
        new AlertDialog.Builder(this).setTitle("后台与通知设置").setItems(options,(d,n)->{
            if(n==4){
                String[] modes={"auto","native","webview"};
                String current=getSharedPreferences("hub",0).getString("transport","auto");int selected=java.util.Arrays.asList(modes).indexOf(current);
                new AlertDialog.Builder(this).setTitle("通知连接方式").setSingleChoiceItems(new String[]{"自动（原生优先，失败时兼容）","原生 Cronet","兼容 WebView"},Math.max(0,selected),(dialog,which)->{
                    getSharedPreferences("hub",0).edit().putString("transport",modes[which]).apply();
                    if(MonitorService.running){stopService(new Intent(this,MonitorService.class));lastCookie="";main.postDelayed(this::checkLogin,300);}
                    dialog.dismiss();
                }).setNegativeButton("取消",null).show();return;
            }
            if(n==2){requestBatteryExemption(false);return;}
            Intent i;
            if(n==0)i=new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName());
            else if(n==1)i=new Intent("android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS").setData(Uri.parse("package:"+getPackageName())).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName());
            else i=new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName()));
            try{startActivity(i);}catch(Exception e){Toast.makeText(this,"请在系统设置中允许 Inyon 后台运行",Toast.LENGTH_LONG).show();}
        }).show();
    }
    @Override protected void onNewIntent(Intent i){
        super.onNewIntent(i);setIntent(i);
        if("tech.inyon.hub.SETTINGS".equals(i.getAction())){menu();return;}
        if(web!=null&&i.hasExtra("path")){
            String path=safePath(i.getStringExtra("path"));
            String current=web.getUrl();
            if(current!=null && (current.equals(origin+path)||Uri.parse(current).getPath().equals(path)))return;
            if(current!=null&&current.startsWith(origin+"/"))
                web.evaluateJavascript("history.pushState({idx:(history.state?.idx||0)+1},'',"+JSONObject.quote(path)+");dispatchEvent(new PopStateEvent('popstate',{state:history.state}));",null);
            else web.loadUrl(origin+path);
        }
    }
    private boolean dark(){return (getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;}
    private int background(){return dark()?Color.rgb(21,21,19):Color.rgb(247,248,250);}
    private void applyColors(){
        setTheme(R.style.AppTheme);
        getWindow().setStatusBarColor(background());getWindow().setNavigationBarColor(background());
        int flags=dark()?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if(Build.VERSION.SDK_INT>=27&&!dark())flags|=View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        if(root!=null)root.setBackgroundColor(background());
        if(web!=null)web.setBackgroundColor(background());
    }
    @Override public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);applyColors();}
    @Override public Object onRetainNonConfigurationInstance(){
        if(web!=null){if(web.getParent() instanceof ViewGroup)((ViewGroup)web.getParent()).removeView(web);((MutableContextWrapper)web.getContext()).setBaseContext(getApplicationContext());}
        return web;
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);if(web!=null){Bundle state=new Bundle();web.saveState(state);out.putBundle("web",state);}}
    private void updateBack(){
        if(Build.VERSION.SDK_INT<33)return;
        boolean needed=web!=null;
        if(needed&&!backRegistered){
            backCallback=this::goBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,backCallback);backRegistered=true;
        }else if(!needed&&backRegistered){getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);backRegistered=false;}
    }
    private void goBack(){
        if(web==null){moveTaskToBack(true);return;}
        // Browser navigation stays with Chromium. No history/click hooks or synthetic transitions.
        if(web.canGoBack()){web.goBack();return;}
        String url=web.getUrl();
        if(url!=null && url.startsWith(origin+"/") && !"/".equals(Uri.parse(url).getPath())){
            // A cold notification deep link has no previous entry: use the Hub's own Back link.
            web.evaluateJavascript("(()=>{const a=document.querySelector('a[aria-label=Back]');if(a){a.click();return true;}return false})()",result->{
                if(!"true".equals(result))web.loadUrl(origin+"/");
            });
        }else moveTaskToBack(true);
    }
    @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==5&&files!=null){files.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result,data));files=null;}}
    @Override protected void onResume(){super.onResume();applyColors();visible=true;batteryCheckPending=true;getSharedPreferences("hub",0).edit().remove(MonitorService.TASK_DISMISSED).apply();monitorRestorePending=true;if(rendererLost&&web==null&&!origin.isEmpty())showHub(recoveryPath);if(web!=null){web.onResume();}main.removeCallbacks(tick);main.post(tick);}
    @Override protected void onPause(){syncNotificationPreferences();visible=false;main.removeCallbacks(tick);if(web!=null){CookieManager.getInstance().flush();web.onPause();}super.onPause();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);if(files!=null)files.onReceiveValue(null);if(Build.VERSION.SDK_INT>=33&&backRegistered)getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);if(web!=null&&!isChangingConfigurations())web.destroy();super.onDestroy();}
    @Override public void onBackPressed(){goBack();}
}
