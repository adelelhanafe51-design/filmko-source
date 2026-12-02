package app.reelzkm.panel

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** غلاف رفيع: نفس الشاشة على نشاط مستقل. */
class MainActivity : Activity() {
    private var screen: ReelzkmScreen? = null
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val s = ReelzkmScreen(this)
        screen = s
        setContentView(s.build())
    }
    override fun onDestroy() {
        super.onDestroy()
        screen?.dispose()
    }
}
