package app.flux

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.*
import android.widget.*
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Full-screen in-app QR pairing scanner matching FLUX-iOS PairingScanner.swift.
 * Uses native Android Camera2 + ZXing QRCodeReader (zero extra APK dependencies).
 */
fun FLUXApp.openPairingScanner(onFinish: (String?) -> Unit) {
    var finished = false
    var cameraDevice: CameraDevice? = null
    var captureSession: CameraCaptureSession? = null
    var imageReader: ImageReader? = null
    var bgThread: HandlerThread? = null
    var bgHandler: Handler? = null
    var lastDecodeMs = 0L

    val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    fun stopCamera() {
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { bgThread?.quitSafely() }
        bgThread = null
        bgHandler = null
    }

    fun close(code: String?) {
        if (finished) return
        finished = true
        stopCamera()
        runCatching { dialog.dismiss() }
        onFinish(code)
    }

    val root =
        column().apply {
            setBackgroundColor(Color.BLACK)
        }

    // Header matching PairingScanner.swift: #121212 bar, "Scan QR Code" 17sp bold left, "Cancel" right
    val header =
        row().apply {
            setBackgroundColor(Color.rgb(18, 18, 18))
            setPadding(dp(20), topInset, dp(20), 0)
            minimumHeight = dp(52) + topInset
            addView(
                label("Scan QR Code", 17, true, Color.WHITE),
                LinearLayout.LayoutParams(0, WRAP, 1f),
            )
            addView(
                label("Cancel", 16, false, Color.rgb(204, 204, 204)).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    minimumHeight = dp(52)
                    setPadding(dp(12), 0, 0, 0)
                    setOnClickListener { close(null) }
                }
            )
        }
    root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))

    val previewArea =
        FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
    val textureView = TextureView(this)
    val spinner = ProgressBar(this)
    val failureText =
        label("", 15, false, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
    previewArea.addView(textureView, FrameLayout.LayoutParams(MATCH, MATCH))
    previewArea.addView(spinner, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
    previewArea.addView(failureText, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
    root.addView(previewArea, LinearLayout.LayoutParams(MATCH, 0, 1f))

    val footerText =
        label(
                "Point the camera at the QR code on your other device.",
                15,
                false,
                Color.rgb(204, 204, 204),
            )
            .apply {
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(20), dp(20), dp(20) + bottomInset)
                setLineSpacing(dp(2).toFloat(), 1f)
            }
    root.addView(footerText, LinearLayout.LayoutParams(MATCH, WRAP))

    fun showFailure(message: String) {
        main.post {
            spinner.visibility = View.GONE
            textureView.visibility = View.GONE
            failureText.text = message
            failureText.visibility = View.VISIBLE
            footerText.visibility = View.GONE
        }
    }

    val qrReader = QRCodeReader()
    val decodeHints = mapOf(DecodeHintType.TRY_HARDER to true)

    fun tryDecode(yBytes: ByteArray, w: Int, h: Int): String? {
        return runCatching {
                val source = PlanarYUVLuminanceSource(yBytes, w, h, 0, 0, w, h, false)
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                qrReader.decode(bitmap, decodeHints).text
            }
            .getOrNull()
            .also { qrReader.reset() }
    }

    @SuppressLint("MissingPermission")
    fun startCamera() {
        val manager = getSystemService(CameraManager::class.java)
        val backId =
            runCatching {
                    manager.cameraIdList.firstOrNull { id ->
                        manager.getCameraCharacteristics(id)
                            .get(CameraCharacteristics.LENS_FACING) ==
                            CameraCharacteristics.LENS_FACING_BACK
                    } ?: manager.cameraIdList.firstOrNull()
                }
                .getOrNull()
        if (backId == null) {
            showFailure("Scanning isn’t supported on this device. Tap Cancel to enter the 10-digit code.")
            return
        }

        val thread = HandlerThread("FluxQrScanner").apply { start() }
        bgThread = thread
        val handler = Handler(thread.looper)
        bgHandler = handler

        val previewW = 1280
        val previewH = 720
        val reader =
            ImageReader.newInstance(previewW, previewH, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener(
                    { r ->
                        val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            val now = SystemClock.elapsedRealtime()
                            if (finished || now - lastDecodeMs < 180L) return@setOnImageAvailableListener
                            lastDecodeMs = now
                            val plane = img.planes[0]
                            val rowStride = plane.rowStride
                            val w = img.width
                            val h = img.height
                            val buf = plane.buffer
                            val yData = ByteArray(w * h)
                            if (rowStride == w) {
                                buf.get(yData, 0, yData.size)
                            } else {
                                val rowBuf = ByteArray(rowStride)
                                for (row in 0 until h) {
                                    buf.get(rowBuf, 0, minOf(rowStride, buf.remaining()))
                                    System.arraycopy(rowBuf, 0, yData, row * w, w)
                                }
                            }
                            val text = tryDecode(yData, w, h)
                            if (text != null) {
                                val code = DeviceSync.pairingCode(text)
                                main.post {
                                    if (finished) return@post
                                    if (code != null) {
                                        close(code)
                                    } else {
                                        footerText.text = "That QR code isn’t a FLUX pairing code."
                                    }
                                }
                            }
                        } finally {
                            img.close()
                        }
                    },
                    handler,
                )
            }
        imageReader = reader

        fun openDevice() {
            runCatching {
                    manager.openCamera(
                        backId,
                        object : CameraDevice.StateCallback() {
                            override fun onOpened(camera: CameraDevice) {
                                if (finished) {
                                    camera.close()
                                    return
                                }
                                cameraDevice = camera
                                val st = textureView.surfaceTexture ?: return
                                st.setDefaultBufferSize(previewW, previewH)
                                val previewSurface = Surface(st)
                                val readerSurface = reader.surface
                                runCatching {
                                        val builder =
                                            camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(previewSurface)
                                                addTarget(readerSurface)
                                                set(
                                                    CaptureRequest.CONTROL_AF_MODE,
                                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                                                )
                                            }
                                        @Suppress("DEPRECATION")
                                        camera.createCaptureSession(
                                            listOf(previewSurface, readerSurface),
                                            object : CameraCaptureSession.StateCallback() {
                                                override fun onConfigured(session: CameraCaptureSession) {
                                                    if (finished) return
                                                    captureSession = session
                                                    runCatching {
                                                        session.setRepeatingRequest(builder.build(), null, handler)
                                                    }
                                                    main.post { spinner.visibility = View.GONE }
                                                }

                                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                                    showFailure(
                                                        "Camera unavailable. Tap Cancel to enter the 10-digit code."
                                                    )
                                                }
                                            },
                                            handler,
                                        )
                                    }
                                    .onFailure {
                                        showFailure(
                                            "Camera unavailable. Tap Cancel to enter the 10-digit code."
                                        )
                                    }
                            }

                            override fun onDisconnected(camera: CameraDevice) {
                                camera.close()
                                if (!finished) {
                                    showFailure("Camera unavailable. Tap Cancel to enter the 10-digit code.")
                                }
                            }

                            override fun onError(camera: CameraDevice, error: Int) {
                                camera.close()
                                if (!finished) {
                                    showFailure("Camera unavailable. Tap Cancel to enter the 10-digit code.")
                                }
                            }
                        },
                        handler,
                    )
                }
                .onFailure {
                    showFailure("Camera unavailable. Tap Cancel to enter the 10-digit code.")
                }
        }

        if (textureView.isAvailable) {
            openDevice()
        } else {
            textureView.surfaceTextureListener =
                object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        openDevice()
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
        }
    }

    dialog.setContentView(root, ViewGroup.LayoutParams(MATCH, MATCH))
    dialog.setOnCancelListener { close(null) }
    dialog.setOnDismissListener {
        stopCamera()
        if (!finished) {
            finished = true
            onFinish(null)
        }
    }
    dialog.show()

    val hasCamera =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    if (hasCamera) {
        startCamera()
    } else {
        onCameraPermissionResult = { granted ->
            if (!finished) {
                if (granted) startCamera()
                else showFailure("Allow camera access in Settings or tap Cancel to enter the 10-digit code.")
            }
        }
        requestPermissions(arrayOf(Manifest.permission.CAMERA), 42)
    }
}
