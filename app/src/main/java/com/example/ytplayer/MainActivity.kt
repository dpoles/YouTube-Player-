package com.example.ytplayer

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** WebView che si dichiara sempre visibile, cosi' continua a girare a piena velocita' in background. */
class BgWebView(context: Context) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(View.VISIBLE)
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, View.VISIBLE)
    }
}

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            web.loadUrl("about:blank")
            finishAndRemoveTask()
        }
    }

    // Comandi play/pausa dalla notifica / MediaSession.
    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val js = when (i?.getStringExtra(PlaybackService.EXTRA_CMD)) {
                PlaybackService.CMD_PLAY -> "v.play()"
                PlaybackService.CMD_PAUSE -> "v.pause()"
                PlaybackService.CMD_FWD -> "v.currentTime=Math.min(v.duration||1e9,v.currentTime+10)"
                PlaybackService.CMD_BACK -> "v.currentTime=Math.max(0,v.currentTime-10)"
                PlaybackService.CMD_NEXT ->
                    "var b=document.querySelector('.ytp-next-button,button[aria-label*=\"Next\" i],button[aria-label*=\"Successiv\" i]');" +
                    "if(b){b.click()}"
                PlaybackService.CMD_PREV ->
                    "var b=document.querySelector('.ytp-prev-button,button[aria-label*=\"Previous\" i],button[aria-label*=\"Precedente\" i]');" +
                    "if(b&&v.currentTime<3){b.click()}else{v.currentTime=0}"
                else -> return
            }
            web.evaluateJavascript(
                "(function(){var v=document.querySelector('video');if(!v)return;$js})();", null
            )
        }
    }

    // Chiamato dal JS della pagina quando il video parte/si ferma.
    inner class Bridge {
        @JavascriptInterface
        fun onState(playing: Boolean, title: String?) {
            sendBroadcast(
                Intent(PlaybackService.ACTION_STATE).setPackage(packageName)
                    .putExtra(PlaybackService.EXTRA_PLAYING, playing)
                    .putExtra(PlaybackService.EXTRA_TITLE, title)
            )
        }
    }

    // Rende la pagina "sempre visibile" cosi' YouTube non mette in pausa in background.
    private val keepAliveJs = """
        (function(){
          try {
            Object.defineProperty(document,'hidden',{get:function(){return false}});
            Object.defineProperty(document,'visibilityState',{get:function(){return 'visible'}});
            document.addEventListener('visibilitychange',function(e){e.stopImmediatePropagation()},true);
            window.addEventListener('blur',function(e){e.stopImmediatePropagation()},true);
          } catch(e) {}
          if (!window.__ytpHook) {
            window.__ytpHook = true;
            var ttl = function(){ var t = (navigator.mediaSession && navigator.mediaSession.metadata && navigator.mediaSession.metadata.title) || document.title || ''; return t.replace(/\s*-\s*YouTube\s*$/, ''); };
            var rep = function(e){ if (e.target && e.target.tagName === 'VIDEO') { var pl = e.type !== 'pause' && e.type !== 'ended'; Android.onState(pl, ttl()); setTimeout(function(){ Android.onState(pl, ttl()); }, 1500); } };
            document.addEventListener('loadedmetadata', rep, true);
            document.addEventListener('play', rep, true);
            document.addEventListener('playing', rep, true);
            document.addEventListener('pause', rep, true);
            document.addEventListener('ended', rep, true);
          }
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = BgWebView(this)
        setContentView(web)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, url: String?, f: android.graphics.Bitmap?) {
                v.evaluateJavascript(keepAliveJs, null)
            }
            override fun onPageFinished(v: WebView, url: String?) {
                v.evaluateJavascript(keepAliveJs, null)
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val host = r.url.host ?: return true
                return !(host.endsWith("youtube.com") || host == "youtu.be" ||
                        host.endsWith("google.com") || host.endsWith("gstatic.com"))
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                customView = view; customCallback = cb
                setContentView(view)
            }
            override fun onHideCustomView() {
                customCallback?.onCustomViewHidden()
                customView = null
                setContentView(web)
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        ContextCompat.registerReceiver(
            this, stopReceiver, IntentFilter(PlaybackService.ACTION_STOP),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this, commandReceiver, IntentFilter(PlaybackService.ACTION_COMMAND),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.startForegroundService(this, Intent(this, PlaybackService::class.java))

        if (savedInstanceState == null) load(intent) else web.restoreState(savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        load(intent)
    }

    private fun load(i: Intent?) {
        val url = when (i?.action) {
            Intent.ACTION_VIEW -> i.data?.toString()
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { Regex("https?://\\S+").find(it)?.value }
            else -> null
        }
        val target = url?.let { Uri.parse(it) }
            ?.takeIf { it.host?.let { h -> h.endsWith("youtube.com") || h == "youtu.be" } == true }
            ?.let { u ->
                if (u.host == "youtu.be") {
                    val t = u.getQueryParameter("t")?.let { "&t=$it" } ?: ""
                    "https://m.youtube.com/watch?v=${u.lastPathSegment}$t"
                } else {
                    u.buildUpon().authority("m.youtube.com").build().toString()
                }
            }
        web.loadUrl(target ?: "https://m.youtube.com")
    }

    // Niente PiP: con Home l'app si riduce a icona e resta solo l'audio.
    // Impedisce a Chromium di mettere la pagina in "background" (timer a 1 Hz => video a scatti).
    override fun onPause() { super.onPause(); keepRunning() }
    override fun onStop() { super.onStop(); keepRunning() }
    private fun keepRunning() { web.onResume(); web.resumeTimers() }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        web.saveState(out)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            customView != null -> web.webChromeClient?.onHideCustomView()
            web.canGoBack() -> web.goBack()
            else -> moveTaskToBack(true) // non chiude: resta in riproduzione
        }
    }

    // NOTA: volutamente niente web.onPause() qui, altrimenti l'audio si ferma.

    override fun onDestroy() {
        unregisterReceiver(stopReceiver)
        unregisterReceiver(commandReceiver)
        stopService(Intent(this, PlaybackService::class.java))
        web.destroy()
        super.onDestroy()
    }
}
