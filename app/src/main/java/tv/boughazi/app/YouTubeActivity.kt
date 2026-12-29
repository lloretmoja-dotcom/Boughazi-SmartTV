package tv.boughazi.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity

/**
 * Directos de YouTube dentro de la app, con el reproductor oficial de
 * YouTube. OK pausa o sigue y "atrás" vuelve a BH.
 */
class YouTubeActivity : AppCompatActivity() {

    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = videoId(intent.getStringExtra(EXTRA_URL).orEmpty())
        if (id == null) {
            finish()
            return
        }
        val view = WebView(this)
        web = view
        view.setBackgroundColor(Color.BLACK)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = false
        view.webChromeClient = WebChromeClient()
        view.webViewClient = WebViewClient()
        setContentView(view)

        val html = """
            <!DOCTYPE html><html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body,#v{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden}</style>
            </head><body><div id="v"></div>
            <script src="https://www.youtube.com/iframe_api"></script>
            <script>
              var p;
              function onYouTubeIframeAPIReady() {
                p = new YT.Player('v', {
                  width: '100%', height: '100%', videoId: '$id',
                  playerVars: { autoplay: 1, playsinline: 1, rel: 0, origin: '$ORIGIN' }
                });
              }
              function toggle() {
                if (!p || !p.getPlayerState) return;
                if (p.getPlayerState() == 1) p.pauseVideo(); else p.playVideo();
              }
            </script></body></html>
        """.trimIndent()
        // YouTube exige saber desde qué aplicación se pide el vídeo.
        view.loadDataWithBaseURL(ORIGIN, html, "text/html", "utf-8", null)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val pause = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        if (pause) {
            if (event.action == KeyEvent.ACTION_UP) web?.evaluateJavascript("toggle()", null)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        super.onPause()
        web?.onPause()
    }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "youtube_url"
        private const val ORIGIN = "https://tv.boughazi.app"

        private val PATTERN = Regex(
            "^https?://(?:www\\.|m\\.)?(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:[^#]*&)?v=|live/|shorts/|embed/))([A-Za-z0-9_-]{11})"
        )

        /** El código del vídeo, o null si el enlace no es un vídeo de YouTube. */
        fun videoId(url: String): String? = PATTERN.find(url.trim())?.groupValues?.get(1)
    }
}
