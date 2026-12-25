package app.flux

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.*
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Pixel-faithful port of FLUX-iOS SyncDevicesScreen.swift (attached screenshots #2 & #3).
 */
fun FLUXApp.syncDevicesScreen() {
    body.setPadding(0, 0, 0, dp(24))
    val content = column()
    body.addView(content, LinearLayout.LayoutParams(MATCH, WRAP))
    val screenToken = generation
    val secondary = Color.argb(153, 235, 235, 245)
    val accentMuted = Color.argb(170, 88, 101, 242)

    fun rebuild() {
        if (generation != screenToken || isDestroyed) return
        content.removeAllViews()
        val prev = body
        body = content
        try {
            if (sync.pairing) {
                val pageTitle =
                    if (sync.hosting && sync.comparison.isEmpty()) "Create Pairing Code"
                    else "Pair Devices"
                iosSubHeader(pageTitle, chevronTint = blue) { sync.cancel() }

                val centerCol =
                    column().apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(dp(20), dp(36), dp(20), dp(16))
                    }

                when {
                    sync.comparison.isNotEmpty() -> {
                        centerCol.addView(
                            label(sync.comparison, 24, true, Color.WHITE).apply {
                                typeface = Typeface.MONOSPACE
                                gravity = Gravity.CENTER
                                setPadding(0, dp(40), 0, dp(12))
                            }
                        )
                        centerCol.addView(
                            label(sync.pairStatus, 14, false, secondary).apply {
                                gravity = Gravity.CENTER
                                setLineSpacing(dp(2).toFloat(), 1f)
                            },
                            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(16) },
                        )
                        if (sync.canApprove) {
                            centerCol.addView(
                                label("Codes match", 16, false, blue).apply {
                                    typeface = semibold()
                                    gravity = Gravity.CENTER
                                    minimumHeight = dp(46)
                                    setPadding(dp(20), dp(10), dp(20), dp(10))
                                    setOnClickListener { sync.approve() }
                                }
                            )
                        }
                    }
                    sync.code.isNotEmpty() -> {
                        val qrOuter = minOf(dp(250), resources.displayMetrics.widthPixels - dp(40))
                        val qrInner = qrOuter - dp(40)
                        qrBitmap("flux://sync/pair?code=" + sync.code, qrInner)?.let { bmp ->
                            val qrBox =
                                FrameLayout(this).apply {
                                    setBackgroundColor(Color.WHITE)
                                    setPadding(dp(20), dp(20), dp(20), dp(20))
                                    addView(
                                        ImageView(this@syncDevicesScreen).apply {
                                            setImageBitmap(bmp)
                                            scaleType = ImageView.ScaleType.FIT_CENTER
                                        },
                                        FrameLayout.LayoutParams(MATCH, MATCH),
                                    )
                                }
                            centerCol.addView(
                                qrBox,
                                LinearLayout.LayoutParams(qrOuter, qrOuter).apply {
                                    topMargin = dp(14)
                                    bottomMargin = dp(16)
                                },
                            )
                        }

                        // Centered 10-digit monospace bold code + copy button (balanced with 44dp left spacer)
                        val copyIcon =
                            ImageView(this).apply {
                                setImageResource(R.drawable.ic_copy)
                                setColorFilter(Color.rgb(204, 204, 204))
                                scaleType = ImageView.ScaleType.FIT_CENTER
                            }
                        val copyBtn =
                            FrameLayout(this).apply {
                                contentDescription = "Copy pairing code"
                                addView(copyIcon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                                setOnClickListener {
                                    getSystemService(ClipboardManager::class.java)
                                        .setPrimaryClip(ClipData.newPlainText("Pairing code", sync.code))
                                    copyIcon.setImageResource(R.drawable.ic_checkmark)
                                    main.postDelayed(
                                        {
                                            if (!isDestroyed) copyIcon.setImageResource(R.drawable.ic_copy)
                                        },
                                        1500,
                                    )
                                }
                            }
                        val codeRow =
                            row().apply {
                                gravity = Gravity.CENTER
                                addView(Space(this@syncDevicesScreen), LinearLayout.LayoutParams(dp(44), dp(44)))
                                addView(
                                    label(sync.code, 22, true, Color.WHITE).apply {
                                        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                                        maxLines = 1
                                    }
                                )
                                addView(copyBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
                            }
                        centerCol.addView(
                            codeRow,
                            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) },
                        )

                        centerCol.addView(
                            label(sync.pairStatus, 14, false, secondary).apply {
                                gravity = Gravity.CENTER
                                setLineSpacing(dp(2).toFloat(), 1f)
                            },
                            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                                setMargins(dp(12), 0, dp(12), dp(14))
                            },
                        )
                    }
                    else -> {
                        centerCol.addView(
                            ProgressBar(this),
                            LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                                topMargin = dp(60)
                                bottomMargin = dp(14)
                            },
                        )
                        centerCol.addView(
                            label(sync.pairStatus, 14, false, secondary).apply {
                                gravity = Gravity.CENTER
                            },
                            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(16) },
                        )
                    }
                }

                centerCol.addView(
                    label("Cancel", 16, false, blue).apply {
                        gravity = Gravity.CENTER
                        minimumHeight = dp(46)
                        setPadding(dp(24), dp(10), dp(24), dp(10))
                        setOnClickListener { sync.cancel() }
                    }
                )
                body.addView(centerCol, LinearLayout.LayoutParams(MATCH, WRAP))
            } else {
                iosSubHeader("Sync Devices")

                val topCard = iosCard(topMarginDp = 4)
                val linkRow =
                    row().apply {
                        setPadding(dp(18), dp(15), dp(18), dp(15))
                        minimumHeight = dp(52)
                        addView(
                            ImageView(this@syncDevicesScreen).apply {
                                setImageResource(R.drawable.ic_qrcode)
                                setColorFilter(blue)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                            },
                            LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(14) },
                        )
                        addView(
                            label(
                                if (sync.link == null) "Create pairing code" else "Link another device",
                                16,
                                false,
                                Color.WHITE,
                            )
                        )
                        setOnClickListener { sync.start() }
                    }
                topCard.addView(linkRow, LinearLayout.LayoutParams(MATCH, WRAP))

                if (sync.link != null) {
                    iosCardDivider(topCard, 52)
                    val syncNowRow =
                        row().apply {
                            setPadding(dp(18), dp(15), dp(18), dp(15))
                            minimumHeight = dp(52)
                            addView(label("Sync now", 16, false, blue))
                            setOnClickListener { sync.exchange() }
                        }
                    topCard.addView(syncNowRow, LinearLayout.LayoutParams(MATCH, WRAP))
                }

                if (sync.status.isNotEmpty()) {
                    iosCardDivider(topCard, 18)
                    val statusRow =
                        row().apply {
                            setPadding(dp(18), dp(14), dp(18), dp(14))
                            minimumHeight = dp(48)
                            addView(label(sync.status, 15, false, secondary))
                        }
                    topCard.addView(statusRow, LinearLayout.LayoutParams(MATCH, WRAP))
                }
                iosSectionFooter("Share bookmarks, watch history and playback progress with trusted devices. Downloads stay here.")

                val group = sync.link
                if (group != null) {
                    iosSectionHeader("Linked devices", topDp = 18, bold = true)
                    val membersCard = iosCard()
                    val list = sync.members.ifEmpty { listOf(SyncMember(group.id)) }
                    for (member in list) {
                        iosCardDivider(membersCard, 18)
                        val labelName = if (member.id == group.id) "This device" else "Device"
                        val shortId = member.id.take(8).uppercase()
                        val mRow =
                            row().apply {
                                setPadding(dp(18), dp(15), dp(18), dp(15))
                                minimumHeight = dp(52)
                                addView(
                                    label(labelName, 16, false, blue),
                                    LinearLayout.LayoutParams(0, WRAP, 1f),
                                )
                                addView(
                                    label(shortId, 15, false, accentMuted).apply {
                                        typeface = Typeface.MONOSPACE
                                    },
                                    LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) },
                                )
                                addView(
                                    ImageView(this@syncDevicesScreen).apply {
                                        setImageResource(R.drawable.ic_minus_circle)
                                        setColorFilter(accentMuted)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                    },
                                    LinearLayout.LayoutParams(dp(18), dp(18)),
                                )
                                setOnClickListener {
                                    choose(
                                        title = "Disconnect device?",
                                        items = listOf("Disconnect", "Cancel"),
                                        subtitle =
                                            "Local copies stay. Disconnecting the last device deletes the group’s cloud data.",
                                    ) { idx ->
                                        if (idx == 0) sync.remove(member.id)
                                    }
                                }
                            }
                        membersCard.addView(mRow, LinearLayout.LayoutParams(MATCH, WRAP))
                    }
                } else {
                    iosSectionHeader("Join with a code", topDp = 18)
                    val joinCard = iosCard()
                    val field =
                        EditText(this).apply {
                            setSingleLine()
                            background = null
                            hint = "10-digit code"
                            inputType = InputType.TYPE_CLASS_NUMBER
                            textSize = 16f
                            setTextColor(Color.WHITE)
                            setHintTextColor(Color.argb(128, 235, 235, 245))
                            setPadding(dp(18), dp(15), dp(18), dp(15))
                        }
                    joinCard.addView(field, LinearLayout.LayoutParams(MATCH, WRAP))
                    iosCardDivider(joinCard, 18)
                    val joinLabel = label("Join", 16, false, secondary)
                    val joinRow =
                        row().apply {
                            setPadding(dp(18), dp(15), dp(18), dp(15))
                            minimumHeight = dp(52)
                            addView(joinLabel)
                            setOnClickListener {
                                val entered = field.text.toString().trim()
                                if (DeviceSync.valid(entered)) {
                                    field.setText("")
                                    sync.start(entered)
                                }
                            }
                        }
                    field.doAfterTextChanged {
                        val ok = DeviceSync.valid(it?.toString()?.trim().orEmpty())
                        joinLabel.setTextColor(if (ok) blue else secondary)
                    }
                    joinCard.addView(joinRow, LinearLayout.LayoutParams(MATCH, WRAP))

                    // Scan QR Code card matching iOS SyncDevicesScreen.swift
                    val scanCard = iosCard(topMarginDp = 16)
                    val scanRow =
                        row().apply {
                            setPadding(dp(18), dp(15), dp(18), dp(15))
                            minimumHeight = dp(52)
                            addView(
                                ImageView(this@syncDevicesScreen).apply {
                                    setImageResource(R.drawable.ic_qr_viewfinder)
                                    setColorFilter(Color.rgb(204, 204, 204))
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                },
                                LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(14) },
                            )
                            addView(label("Scan QR Code", 16, false, Color.rgb(204, 204, 204)))
                            setOnClickListener {
                                openPairingScanner { pin ->
                                    if (pin != null) {
                                        field.setText("")
                                        sync.start(pin)
                                    }
                                }
                            }
                        }
                    scanCard.addView(scanRow, LinearLayout.LayoutParams(MATCH, WRAP))
                    iosSectionFooter("Confirm only when the codes on both devices match.")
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
            val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0)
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
