package app.flux

import android.app.Dialog
import android.content.*
import android.graphics.Color
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.widget.*

fun FLUXApp.teleparty() {
    val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
    val content =
        column().apply {
            pad(20, 20)
            setBackgroundColor(Color.BLACK)
        }
    val top = row()
    top.addView(label("Teleparty", 23, true), LinearLayout.LayoutParams(0, WRAP, 1f))
    top.addView(button("×") { dialog.dismiss() })
    content.addView(top)
    val form = column()
    content.addView(form)
    fun caption(text: String) {
        form.addView(label(text, 15, false, Color.LTGRAY).apply { pad(0, 12) })
    }
    fun action(text: String, fn: () -> Unit) {
        val b = button(text, fn)
        b.textSize = 16f
        b.background = round(panel, 7)
        form.addView(b, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
    }
    var last = ""
    val original = player
    fun update(): Unit {
        if (!dialog.isShowing || isDestroyed) return
        if (player !== original) {
            dialog.dismiss()
            return
        }
        val session = party
        val state = "${session?.code}/${session?.status}/${session?.count}/${session?.shared?.url}"
        if (state != last) {
            last = state
            form.removeAllViews()
            caption(session?.status ?: "Not connected")
            if (session == null) {
                caption("Create a room")
                action("Create room") {
                    TelepartySession(this, (10000..99999).random().toString(), true).connect()
                }
                caption("Join a room")
                val code =
                    EditText(this).apply {
                        inputType = InputType.TYPE_CLASS_NUMBER
                        filters = arrayOf(InputFilter.LengthFilter(5))
                        hint = "Five-digit room code"
                        pad(12, 10)
                        background = round(panel, 7)
                    }
                form.addView(code)
                action("Join") {
                    val value = code.text.toString()
                    if (value.matches(Regex("[0-9]{5}")))
                        TelepartySession(this, value, false).connect()
                    else code.error = "Enter a five-digit code"
                }
                val recent = pref("rooms").split(",").filter { it.isNotEmpty() }
                if (recent.isNotEmpty()) {
                    caption("Recent rooms")
                    recent.forEach { room -> action(room) { code.setText(room) } }
                }
            } else {
                form.addView(label(session.code, 32, true))
                caption("${session.count} members • " + if (session.host) "Host" else "Guest")
                action("Copy room code") {
                    getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Teleparty", session.code))
                }
                session.shared?.let { item ->
                    action("Watch together") {
                        dialog.dismiss()
                        if (player?.item?.url != item.url) {
                            playlist = listOf(item)
                            play(item, true)
                        }
                        player?.expand()
                        session.sync()
                    }
                }
                action(if (session.active) "Leave room" else "Cancel") { session.leave() }
            }
        }
        main.postDelayed({ update() }, 250)
    }
    dialog.setContentView(
        ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(content)
        }
    )
    dialog.setCanceledOnTouchOutside(true)
    dialog.show()
    val metrics = resources.displayMetrics
    val fraction = if (metrics.widthPixels < metrics.heightPixels) 0.85f else 0.5f
    dialog.window?.apply {
        setGravity(Gravity.END)
        setLayout(minOf(dp(380), (metrics.widthPixels * fraction).toInt()), MATCH)
        setDimAmount(.45f)
    }
    update()
}
