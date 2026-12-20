package tech.inyon.hub;

/** Only the active system provider counts; installed browsers are irrelevant. */
final class WebViewEnginePolicy {
    static String resolve(String saved, String provider) {
        if (saved == null) return useSystem(provider) ? "system:" + provider : "bundled";
        if ("bundled".equals(saved)) return saved;
        if (saved.startsWith("system:") && useSystem(provider) && saved.equals("system:" + provider)) return saved;
        throw new IllegalStateException("已选定的系统 WebView 不可用，请恢复该提供者；不会自动切换内核。");
    }

    static boolean useSystem(String provider) {
        if (provider == null) return false;
        switch (provider) {
            case "com.google.android.webview":
            case "com.google.android.webview.beta":
            case "com.google.android.webview.dev":
            case "com.google.android.webview.canary":
            case "com.android.chrome":
            case "com.chrome.beta":
            case "com.chrome.dev":
            case "com.chrome.canary":
                return true;
            default:
                return false;
        }
    }
}
