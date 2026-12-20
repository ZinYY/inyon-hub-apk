package tech.inyon.hub;
public final class WebViewEnginePolicyTest {
 private static int count;
 private static void equal(String expected,String saved,String provider){
  if(!expected.equals(WebViewEnginePolicy.resolve(saved,provider)))throw new AssertionError(provider);count++;
 }
 private static void rejected(String saved,String provider){
  try{WebViewEnginePolicy.resolve(saved,provider);}catch(IllegalStateException expected){count++;return;}
  throw new AssertionError("silently changed saved selection: "+saved);
 }
 public static void main(String[] args){
  String[] google={"com.google.android.webview","com.google.android.webview.beta","com.google.android.webview.dev","com.google.android.webview.canary","com.android.chrome","com.chrome.beta","com.chrome.dev","com.chrome.canary"};
  for(String provider:google){equal("system:"+provider,null,provider);equal("system:"+provider,"system:"+provider,provider);equal("bundled","bundled",provider);}
  for(String provider:new String[]{null,"","com.huawei.webview","com.android.webview","com.microsoft.emmx","com.google.android.webview.fake"}){
   equal("bundled",null,provider);equal("bundled","bundled",provider);rejected("system:com.google.android.webview",provider);
  }
  rejected("system:com.google.android.webview","com.android.chrome");
  rejected("corrupt","com.google.android.webview");
  System.out.println(count+" first-selection/persistence/provider-loss cases passed");
 }
}
