package app.flux

import android.app.AlertDialog
import android.graphics.*
import android.text.InputType
import android.view.*
import android.widget.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

fun FLUXApp.syncDevicesScreen() {
    val content = column()
    body.addView(content)
    val screenToken = generation

    fun rebuild() {
        if (generation != screenToken || isDestroyed) return
        content.removeAllViews()
        val prev = body
        body = content
        try {
            if (sync.pairing) {
                section("Pair devices")
                when {
                    sync.comparison.isNotEmpty() -> {
                        val card =
                            column().apply {
                                background = round(panel, 16)
                                pad(18, 18)
                                gravity = Gravity.CENTER_HORIZONTAL
                            }
                        card.addView(
                            label(sync.comparison, 24, true, Color.WHITE).apply {
                                typeface = Typeface.MONOSPACE
                                gravity = Gravity.CENTER
                                pad(0, 6)
                            }
                        )
                        card.addView(
                            label(sync.pairStatus, 14, false, Color.LTGRAY).apply {
                                gravity = Gravity.CENTER
                                pad(0, 8)
                            }
                        )
                        val approveBtn =
                            button("Codes match") { sync.approve() }.apply {
                                isEnabled = sync.canApprove
                                alpha = if (sync.canApprove) 1f else 0.4f
                                background = round(blue, 12)
                                setTextColor(Color.WHITE)
                                textSize = 15f
                            }
                        card.addView(
                            approveBtn,
                            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) },
                        )
                        body.addView(card)
                    }
                    sync.code.isNotEmpty() -> {
                        val card =
                            column().apply {
                                background = round(panel, 16)
                                pad(18, 20)
                                gravity = Gravity.CENTER_HORIZONTAL
                            }
                        qrBitmap("flux://sync/pair?code=" + sync.code, dp(190))?.let { bmp ->
                            val qrWrap =
                                FrameLayout(this).apply {
                                    setBackgroundColor(Color.WHITE)
                                    pad(12, 12)
                                    addView(
                                        ImageView(this@syncDevicesScreen).apply {
                                            setImageBitmap(bmp)
                                            scaleType = ImageView.ScaleType.FIT_CENTER
                                        },
                                        FrameLayout.LayoutParams(dp(190), dp(190)),
                                    )
                                }
                            card.addView(qrWrap)
                        }
                        card.addView(
                            label(sync.code, 24, true, Color.WHITE).apply {
                                typeface = Typeface.MONOSPACE
                                setTextIsSelectable(true)
                                gravity = Gravity.CENTER
                                pad(0, 14)
                            }
                        )
                        card.addView(
                            label(sync.pairStatus, 14, false, Color.LTGRAY).apply {
                                gravity = Gravity.CENTER
                            }
                        )
                        body.addView(card)
                    }
                    else -> {
                        val row =
                            row().apply {
                                background = round(panel, 14)
                                pad(16, 16)
                                addView(ProgressBar(this@syncDevicesScreen), LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                                    rightMargin = dp(12)
                                })
                                addView(label(sync.pairStatus, 15))
                            }
                        body.addView(row)
                    }
                }
                option("Cancel", "") { sync.cancel() }
            } else {
                option(if (sync.link == null) "Create pairing code" else "Link another device", "›") {
                    sync.start()
                }
                if (sync.link != null) {
                    option("Sync now", "") { sync.exchange() }
                }
                if (sync.status.isNotEmpty()) {
                    body.addView(
                        label(sync.status, 14, false, Color.LTGRAY).apply { pad(6, 10) }
                    )
                }
                body.addView(
                    label(
                            "Share bookmarks, watch history and playback progress with trusted devices. Downloads stay here.",
                            13,
                            false,
                            Color.GRAY,
                        )
                        .apply { pad(6, 6) }
                )

                val group = sync.link
                if (group != null) {
                    section("Linked devices")
                    val list = sync.members.ifEmpty { listOf(SyncMember(group.id)) }
                    for (member in list) {
                        val labelName = if (member.id == group.id) "This device" else "Device"
                        val shortId = member.id.take(8).uppercase()
                        option(labelName, "$shortId   ⊖") {
                            AlertDialog.Builder(this)
                                .setTitle("Disconnect device?")
                                .setMessage(
                                    "Local copies stay. Disconnecting the last device deletes the group’s cloud data."
                                )
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Disconnect") { _, _ -> sync.remove(member.id) }
                                .show()
                        }
                    }
                } else {
                    section("Join with a code")
                    val field =
                        EditText(this).apply {
                            setSingleLine()
                            hint = "10-digit code"
                            inputType = InputType.TYPE_CLASS_NUMBER
                            setTextColor(Color.WHITE)
                            setHintTextColor(Color.GRAY)
                            background = round(panel, 12)
                            pad(14, 12)
                        }
                    body.addView(
                        field,
                        LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) },
                    )
                    val joinBtn =
                        button("Join") {
                                val entered = field.text.toString().trim()
                                if (DeviceSync.valid(entered)) {
                                    field.setText("")
                                    sync.start(entered)
                                } else {
                                    toast("Enter a 10-digit pairing code")
                                }
                            }
                            .apply {
                                background = round(blue, 12)
                                setTextColor(Color.WHITE)
                                textSize = 15f
                            }
                    body.addView(joinBtn, LinearLayout.LayoutParams(MATCH, WRAP))
                    body.addView(
                        label(
                                "Or scan a FLUX pairing QR with Camera and tap the prompt. Confirm only when both screens match.",
                                13,
                                false,
                                Color.GRAY,
                            )
                            .apply { pad(6, 10) }
                    )
                }
            }
        } finally {
            body = prev
        }
    }

    sync.onChange = { rebuild() }
    rebuild()
}

private fun qrBitmap(text: String, size: Int): Bitmap? =
    runCatching {
            val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1)
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            val bmp = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565)
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            bmp
        }
        .getOrNull()
