package net.yougoradio.app;

import android.app.Activity;
import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final String APP_URL = "https://yougoradio.netlify.app/";
    private static final String APP_HOST = "yougoradio.netlify.app";
    private WebView webView;
    private BroadcastReceiver mediaCommandReceiver;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(7, 7, 5));
        getWindow().setNavigationBarColor(Color.rgb(7, 7, 5));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(7, 7, 5));
        webView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(settings.getUserAgentString() + " YouGoRadioAndroid/1.0");

        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new NativeBridge(), "YouGoAndroid");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectNativePlaybackBridge(view);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if ("https".equalsIgnoreCase(uri.getScheme())
                        && APP_HOST.equalsIgnoreCase(uri.getHost())) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception ignored) {
                    // Aplikacija ostaje otvorena ako nema programa za vanjski link.
                }
                return true;
            }
        });

        setContentView(webView);
        registerMediaCommands();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1401);
        }
        if (state == null) webView.loadUrl(APP_URL);
        else webView.restoreState(state);
    }

    private final class NativeBridge {
        @JavascriptInterface
        public void updateStation(String name, String country, String logoUrl, boolean playing,
                                  String streamUrl, String streamUrlsJson) {
            Intent service = new Intent(MainActivity.this, PlaybackNotificationService.class);
            service.setAction(PlaybackNotificationService.ACTION_UPDATE);
            service.putExtra(PlaybackNotificationService.EXTRA_NAME, name);
            service.putExtra(PlaybackNotificationService.EXTRA_COUNTRY, country);
            service.putExtra(PlaybackNotificationService.EXTRA_LOGO, logoUrl);
            service.putExtra(PlaybackNotificationService.EXTRA_PLAYING, playing);
            service.putExtra(PlaybackNotificationService.EXTRA_STREAM_URL, streamUrl);
            service.putExtra(PlaybackNotificationService.EXTRA_STREAM_URLS, streamUrlsJson);
            startPlaybackService(service);
        }

        @JavascriptInterface
        public void updateStation(String name, String country, String logoUrl, boolean playing) {
            updateStation(name, country, logoUrl, playing, "", "[]");
        }

        @JavascriptInterface
        public void playStation(String name, String country, String logoUrl,
                                String streamUrl, String streamUrlsJson) {
            Intent service = new Intent(MainActivity.this, PlaybackNotificationService.class);
            service.setAction(PlaybackNotificationService.ACTION_PLAY_STATION);
            service.putExtra(PlaybackNotificationService.EXTRA_NAME, name);
            service.putExtra(PlaybackNotificationService.EXTRA_COUNTRY, country);
            service.putExtra(PlaybackNotificationService.EXTRA_LOGO, logoUrl);
            service.putExtra(PlaybackNotificationService.EXTRA_STREAM_URL, streamUrl);
            service.putExtra(PlaybackNotificationService.EXTRA_STREAM_URLS, streamUrlsJson);
            startPlaybackService(service);
        }

        @JavascriptInterface
        public void pause() {
            startPlaybackService(new Intent(MainActivity.this, PlaybackNotificationService.class)
                    .setAction(PlaybackNotificationService.COMMAND_PAUSE));
        }

        @JavascriptInterface
        public void resume() {
            startPlaybackService(new Intent(MainActivity.this, PlaybackNotificationService.class)
                    .setAction(PlaybackNotificationService.COMMAND_PLAY));
        }

        @JavascriptInterface
        public void setVolume(double volume) {
            Intent service = new Intent(MainActivity.this, PlaybackNotificationService.class);
            service.setAction(PlaybackNotificationService.ACTION_SET_VOLUME);
            service.putExtra(PlaybackNotificationService.EXTRA_VOLUME, (float) volume);
            startPlaybackService(service);
        }
    }

    private void startPlaybackService(Intent service) {
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);
    }

    private void injectNativePlaybackBridge(WebView view) {
        view.evaluateJavascript(NATIVE_PLAYBACK_BRIDGE, null);
    }

    private static final String NATIVE_PLAYBACK_BRIDGE =
            "(function(){"
                    + "if(window.__YGR_ANDROID_AUDIO_PATCH__)return;"
                    + "window.__YGR_ANDROID_AUDIO_PATCH__=true;"
                    + "window.YGR_NATIVE_PLAYBACK=true;"
                    + "var nativePlaying=false,nativeLoaded=false,lastStream='';"
                    + "var originalPlay=HTMLMediaElement.prototype.play;"
                    + "var originalPause=HTMLMediaElement.prototype.pause;"
                    + "function abs(v){try{return new URL(v,location.href).href}catch(e){return v||''}}"
                    + "function txt(id){var el=document.getElementById(id);return el?el.textContent.trim():''}"
                    + "function logo(){var img=document.getElementById('miniLogo')||document.getElementById('expandedLogo');return img&&img.src?img.src:''}"
                    + "function norm(v){return String(v||'').normalize('NFD').replace(/[\\u0300-\\u036f]/g,'').replace(/[đĐ]/g,'d').toLowerCase().replace(/[^a-z0-9]+/g,' ').trim()}"
                    + "function stationStreams(name,country,current){"
                    + "var out=[];if(current)out.push(current);"
                    + "try{var data=document.getElementById('data');var list=data?JSON.parse(data.textContent):[];"
                    + "var item=list.find(function(x){return norm(x.n)===norm(name)&&(!country||norm(x.c)===norm(country))})||list.find(function(x){return norm(x.n)===norm(name)});"
                    + "if(item&&Array.isArray(item.s)){var raw=(typeof expanded==='function')?expanded(item.s):item.s;raw.forEach(function(u){try{u=(typeof playableUrl==='function')?playableUrl(u):u}catch(e){};u=abs(u);if(u&&out.indexOf(u)<0)out.push(u)})}"
                    + "}catch(e){}return JSON.stringify(out)}"
                    + "function fire(audio,type){try{audio.dispatchEvent(new Event(type))}catch(e){}}"
                    + "function setNativePausedGetter(audio){try{Object.defineProperty(audio,'paused',{configurable:true,get:function(){return !nativePlaying}})}catch(e){}}"
                    + "function startNative(audio){"
                    + "var stream=abs(audio.currentSrc||audio.src||'');"
                    + "if(!stream)return false;"
                    + "var name=txt('nowName')||txt('expandedName')||'YouGo Radio';"
                    + "var country=txt('expandedCountry')||'';"
                    + "lastStream=stream;nativeLoaded=true;nativePlaying=true;setNativePausedGetter(audio);"
                    + "try{window.YouGoAndroid.playStation(name,country,logo(),stream,stationStreams(name,country,stream));}catch(e){return false}"
                    + "setTimeout(function(){fire(audio,'canplay');fire(audio,'playing')},35);"
                    + "return true;"
                    + "}"
                    + "HTMLMediaElement.prototype.play=function(){"
                    + "if(this&&this.id==='audio'&&window.YouGoAndroid&&typeof window.YouGoAndroid.playStation==='function'){"
                    + "if(startNative(this))return Promise.resolve();"
                    + "}"
                    + "return originalPlay.apply(this,arguments);"
                    + "};"
                    + "HTMLMediaElement.prototype.pause=function(){"
                    + "if(this&&this.id==='audio'&&window.YouGoAndroid){"
                    + "nativePlaying=false;try{window.YouGoAndroid.pause()}catch(e){};fire(this,'pause');return;"
                    + "}"
                    + "return originalPause.apply(this,arguments);"
                    + "};"
                    + "window.YouGoNativeStatus=function(status,message){"
                    + "var audio=document.getElementById('audio');"
                    + "if(status==='playing'){nativePlaying=true;nativeLoaded=true;if(audio){setNativePausedGetter(audio);fire(audio,'playing')}}"
                    + "else if(status==='paused'){nativePlaying=false;if(audio)fire(audio,'pause')}"
                    + "else if(status==='error'){nativePlaying=false;if(audio)fire(audio,'pause')}"
                    + "var label=status==='playing'?'Uživo':status==='paused'?'Pauzirano':status==='loading'?'Povezivanje…':status==='reconnecting'?'Ponovno povezivanje…':(message||'Stanica trenutno nije dostupna');"
                    + "['status','expandedStatus'].forEach(function(id){var el=document.getElementById(id);if(el)el.textContent=label});"
                    + "};"
                    + "['mainPlay','expandedPlay'].forEach(function(id){var b=document.getElementById(id);if(!b)return;b.addEventListener('click',function(e){"
                    + "if(!nativeLoaded)return;"
                    + "e.preventDefault();e.stopImmediatePropagation();"
                    + "if(nativePlaying){nativePlaying=false;try{window.YouGoAndroid.pause()}catch(x){};var a=document.getElementById('audio');if(a)fire(a,'pause')}"
                    + "else{nativePlaying=true;try{window.YouGoAndroid.resume()}catch(x){};var a=document.getElementById('audio');if(a)fire(a,'playing')}"
                    + "},true)});"
                    + "window.dispatchEvent(new Event('yougo-native-ready'));"
                    + "})();";

    private void registerMediaCommands() {
        mediaCommandReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (webView == null) return;
                if (PlaybackNotificationService.ACTION_PLAYBACK_STATE.equals(intent.getAction())) {
                    String status = intent.getStringExtra(PlaybackNotificationService.EXTRA_STATUS);
                    String message = intent.getStringExtra(PlaybackNotificationService.EXTRA_MESSAGE);
                    String script = "window.YouGoNativeStatus&&window.YouGoNativeStatus("
                            + JSONObject.quote(status == null ? "" : status) + ","
                            + JSONObject.quote(message == null ? "" : message) + ")";
                    webView.post(() -> webView.evaluateJavascript(script, null));
                    return;
                }
                String command = intent.getStringExtra(PlaybackNotificationService.EXTRA_COMMAND);
                if (command == null) return;
                String script;
                switch (command) {
                    case PlaybackNotificationService.COMMAND_PREVIOUS:
                        script = "stepStation(-1)";
                        break;
                    case PlaybackNotificationService.COMMAND_NEXT:
                        script = "stepStation(1)";
                        break;
                    default:
                        return;
                }
                webView.post(() -> webView.evaluateJavascript(script, null));
            }
        };
        IntentFilter filter = new IntentFilter(PlaybackNotificationService.ACTION_MEDIA_COMMAND);
        filter.addAction(PlaybackNotificationService.ACTION_PLAYBACK_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mediaCommandReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mediaCommandReceiver, filter);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        webView.saveState(state);
        super.onSaveInstanceState(state);
    }

    @Override
    public void onBackPressed() {
        String script = "(function(){"
                + "var p=document.getElementById('expandedPlayer');"
                + "if(p&&!p.hidden){var c=document.getElementById('closeExpanded');if(c)c.click();return 'handled';}"
                + "if(location.hash&&location.hash!=='#home'){var h=document.getElementById('homeBrand');if(h)h.click();return 'handled';}"
                + "return 'exit';})()";
        webView.evaluateJavascript(script, result -> {
            if ("\"exit\"".equals(result)) {
                if (webView.canGoBack()) webView.goBack();
                else finish();
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (mediaCommandReceiver != null) unregisterReceiver(mediaCommandReceiver);
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
        }
        super.onDestroy();
    }
}
