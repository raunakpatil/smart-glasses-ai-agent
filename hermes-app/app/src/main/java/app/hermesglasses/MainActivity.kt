package app.hermesglasses

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The first test screen: address, sign in, talk. The real design comes later. */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var hermes: HermesClient
    private lateinit var address: EditText
    private lateinit var sign: Button
    private lateinit var talk: Button
    private lateinit var lines: TextView
    private var signingIn: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hermes = HermesClient(SecureStore(this), Status::log)
        val pad = (20 * resources.displayMetrics.density).toInt()
        address = EditText(this).apply {
            hint = "Your Hermes address (….agents.nousresearch.com)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setText(hermes.address)
        }
        sign = Button(this).apply { setOnClickListener { if (hermes.signedIn) signOut() else signIn() } }
        talk = Button(this).apply { setOnClickListener { if (Status.inCall.value) CallService.stop(this@MainActivity) else startCall() } }
        lines = TextView(this).apply { textSize = 15f; setTextColor(Color.LTGRAY); setTextIsSelectable(true) }
        val scroll = ScrollView(this).apply { addView(lines) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 20, 37))
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
                v.setPadding(pad, pad + bars.top, pad, pad + bars.bottom)
                insets
            }
            addView(TextView(context).apply { text = getString(R.string.app_name); textSize = 26f; setTextColor(Color.WHITE) })
            addView(address, MATCH_PARENT, WRAP_CONTENT)
            addView(sign, MATCH_PARENT, WRAP_CONTENT)
            addView(talk, MATCH_PARENT, WRAP_CONTENT)
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })
        scope.launch {
            combine(Status.lines, Status.inCall) { l, c -> l to c }.collect { (l, _) ->
                lines.text = l.joinToString("\n\n")
                scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val busy = signingIn?.isActive == true
        sign.text = if (busy) "Waiting for sign-in…" else if (hermes.signedIn) "Sign out" else "Sign in with Hermes"
        sign.isEnabled = !busy && !Status.inCall.value
        address.isEnabled = !hermes.signedIn && !busy
        talk.text = if (Status.inCall.value) "Hang up" else "Talk to Hermes"
        talk.isEnabled = hermes.signedIn
    }

    private fun signIn() {
        hermes.address = address.text.toString()
        address.setText(hermes.address)
        signingIn = scope.launch {
            try {
                hermes.signIn { startActivity(Intent(Intent.ACTION_VIEW, it)) }
            } catch (e: Exception) {
                Status.log("Sign-in didn't work: ${e.message ?: e.javaClass.simpleName}")
            }
        }.also { it.invokeOnCompletion { runOnUiThread { refresh() } } }
        refresh()
    }

    private fun signOut() {
        hermes.signOut()
        Status.log("Signed out on this phone")
        refresh()
    }

    private fun startCall() {
        val wanted = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (Manifest.permission.RECORD_AUDIO in wanted) requestPermissions(wanted.toTypedArray(), 1) else CallService.start(this)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) CallService.start(this)
        else Status.log("Hermes needs the microphone to hear you.")
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
