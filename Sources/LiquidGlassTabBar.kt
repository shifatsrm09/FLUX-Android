package app.flux

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.*
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * High-craft iOS 26 Liquid Glass floating bottom navigation bar for Android.
 *
 * Follows AvdLee/SwiftUI-Agent-Skill `liquid-glass.md` principles (shared glass container sampling,
 * clean monochrome inactive icons, semantic accent tint on active/refracted items, smooth spring
 * morphing, and graceful API fallbacks):
 * - Android 13+ (API 33+): Real GPU AGSL RuntimeShader optical glass refraction (SDF rounded-capsule
 *   bevel distortion, subtle RGB chromatic dispersion along the curved rim, convex lens magnification,
 *   and Fresnel specular edge sheen) + GPU backdrop blur on the outer capsule.
 * - Android 12 (API 31-32): Live GPU RenderEffect backdrop blur + specular glass rim.
 * - Android 8-11 (API 26-30): Ultra-thin dark glass material fallback.
 */
class LiquidGlassTabBar(
    context: Context,
    private val onTabSelected: (Int) -> Unit,
) : View(context) {

    companion object {
        // Real-time AGSL optical Liquid Glass lens shader (API 33+)
        private const val LENS_AGSL = """
            uniform shader content;
            uniform float4 rect;       // left, top, right, bottom in px
            uniform float radius;      // corner radius in px
            uniform float expand;      // 0..1 expansion strength
            uniform float density;

            float sdRoundBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half4 main(float2 fragCoord) {
                float2 center = 0.5 * (rect.xy + rect.zw);
                float2 halfSize = 0.5 * (rect.zw - rect.xy);
                float2 p = fragCoord - center;
                float d = sdRoundBox(p, halfSize, radius);

                if (d > 0.0) {
                    return half4(0.0);
                }

                // Distance inward from curved capsule edge
                float edgeBand = 15.0 * density;
                float edgeFactor = clamp(1.0 - (-d / edgeBand), 0.0, 1.0);
                float bevel = edgeFactor * edgeFactor;

                // Outward surface normal via finite differences
                float eps = 1.5;
                float nx = sdRoundBox(p + float2(eps, 0.0), halfSize, radius) - sdRoundBox(p - float2(eps, 0.0), halfSize, radius);
                float ny = sdRoundBox(p + float2(0.0, eps), halfSize, radius) - sdRoundBox(p - float2(0.0, eps), halfSize, radius);
                float2 n = normalize(float2(nx, ny) + float2(0.0001));

                // Subtle convex center magnification + strong curved rim refraction
                float mag = 1.0 - (0.045 * expand);
                float2 baseUv = center + p * mag;
                float refractStrength = bevel * 14.0 * density * expand;
                float chroma = bevel * 3.2 * density * expand;

                half rCh = content.eval(baseUv - n * (refractStrength + chroma)).r;
                half gCh = content.eval(baseUv - n * refractStrength).g;
                half bCh = content.eval(baseUv - n * (refractStrength - chroma)).b;
                half4 col = half4(rCh, gCh, bCh, 1.0);

                // Subtle glass brightening + top/bottom Fresnel specular highlight
                float topRim = pow(clamp(1.0 - abs(n.x), 0.0, 1.0), 1.6) * pow(edgeFactor, 3.0);
                float topSpec = topRim * (n.y < 0.0 ? 0.55 : 0.34) * expand;
                float rimGlow = pow(edgeFactor, 5.0) * 0.28 * expand;

                col.rgb += half3(topSpec + rimGlow);
                // Slight cool glass clarity boost
                col.rgb = mix(col.rgb, col.rgb * half3(1.03, 1.04, 1.08) + half3(0.03), half(0.35 * expand));
                return half4(clamp(col.rgb, 0.0, 1.0), 1.0);
            }
        """
    }

    private val d = resources.displayMetrics.density
    private val labels = arrayOf("Browse", "Bookmarks", "Library", "Settings")
    private val icons: Array<Drawable?> =
        arrayOf(
            ContextCompat.getDrawable(context, R.drawable.browse)?.mutate(),
            ContextCompat.getDrawable(context, R.drawable.bookmark)?.mutate(),
            ContextCompat.getDrawable(context, R.drawable.library)?.mutate(),
            ContextCompat.getDrawable(context, R.drawable.gear)?.mutate(),
        )

    private val accentColor = blue // #5865F2
    private val pillHeightPx = 62f * d
    private val overflowPx = 10f * d
    private val innerPadPx = 4f * d

    var selectedTab: Int = 0
        private set

    private var lensPos = 0f
    private var targetPos = 0f
    private var posVelocity = 0f

    private var lensExpand = 0f
    private var targetExpand = 0f
    private var expandVelocity = 0f

    private var dragging = false
    private var downX = 0f
    private var downTab = 0
    private var lastHoverTab = 0
    private var lastFrameNanos = 0L
    private var animating = false

    // Live backdrop reference for real GPU glass sampling
    var backdropSource: View? = null
    private var outerBlurNode: RenderNode? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) RenderNode("LiquidGlassOuter") else null
    private var lensShaderNode: RenderNode? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) RenderNode("LiquidGlassLens") else null
    private var lensRuntimeShader: RuntimeShader? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) RuntimeShader(LENS_AGSL) else null
    private var isCapturingBackdrop = false
    private val selfLoc = IntArray(2)
    private val sourceLoc = IntArray(2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.8f * resources.displayMetrics.density
            typeface =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    Typeface.create(Typeface.SANS_SERIF, 600, false)
                else Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    private val outerRect = RectF()
    private val lensRect = RectF()
    private val outerPath = Path()
    private val lensPath = Path()

    // Track scroll changes so backdrop refreshes smoothly without spinning when idle
    private val scrollListener =
        ViewTreeObserver.OnScrollChangedListener {
            if (isShown && backdropSource != null && !isCapturingBackdrop) {
                invalidate()
            }
        }

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            outerBlurNode?.setRenderEffect(
                RenderEffect.createBlurEffect(18f * d, 18f * d, Shader.TileMode.CLAMP)
            )
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                lensShaderNode?.setRenderEffect(
                    RenderEffect.createBlurEffect(5f * d, 5f * d, Shader.TileMode.CLAMP)
                )
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollListener)
        stopAnimation()
        super.onDetachedFromWindow()
    }

    fun setActiveTab(index: Int, animate: Boolean = true) {
        val clamped = index.coerceIn(0, 3)
        selectedTab = clamped
        targetPos = clamped.toFloat()
        if (!animate) {
            lensPos = targetPos
            posVelocity = 0f
            lensExpand = 0f
            targetExpand = 0f
            expandVelocity = 0f
            invalidate()
        } else {
            if (!dragging && abs(targetPos - lensPos) > 0.1f) {
                expandVelocity = 8.2f
            }
            targetExpand = 0f
            startAnimation()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (pillHeightPx + overflowPx * 2f).toInt()
        setMeasuredDimension(w, h)
    }

    private val frameCallback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!animating) return
                val dt =
                    if (lastFrameNanos == 0L) 0.016f
                    else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.033f)
                lastFrameNanos = frameTimeNanos

                val stiffnessPos = if (dragging) 520f else 310f
                val dampingPos = if (dragging) 36f else 25f
                posVelocity += ((targetPos - lensPos) * stiffnessPos - posVelocity * dampingPos) * dt
                lensPos += posVelocity * dt

                val stiffnessExp = 380f
                val dampingExp = 24f
                expandVelocity += ((targetExpand - lensExpand) * stiffnessExp - expandVelocity * dampingExp) * dt
                lensExpand = (lensExpand + expandVelocity * dt).coerceIn(0f, 1.25f)

                invalidate()

                val settled =
                    !dragging &&
                        abs(targetPos - lensPos) < 0.002f &&
                        abs(posVelocity) < 0.01f &&
                        abs(targetExpand - lensExpand) < 0.003f &&
                        abs(expandVelocity) < 0.01f
                if (settled) {
                    lensPos = targetPos
                    posVelocity = 0f
                    lensExpand = targetExpand
                    expandVelocity = 0f
                    animating = false
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }

    private fun startAnimation() {
        if (!animating) {
            animating = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopAnimation() {
        if (animating) {
            animating = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val slotW = (w - innerPadPx * 2f) / 4f
        val rawIdx = ((event.x - innerPadPx) / slotW - 0.5f).coerceIn(-0.14f, 3.14f)
        val nearest = rawIdx.roundToInt().coerceIn(0, 3)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                downX = event.x
                downTab = nearest
                lastHoverTab = nearest
                targetExpand = 1f
                if (nearest == selectedTab) {
                    targetPos = rawIdx.coerceIn(0f, 3f)
                }
                startAnimation()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    val moved = abs(event.x - downX) > 6f * d
                    if (moved || downTab == selectedTab) {
                        targetPos = rawIdx.coerceIn(-0.08f, 3.08f)
                        if (nearest != lastHoverTab) {
                            lastHoverTab = nearest
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                    targetExpand = 1f
                    startAnimation()
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    val finalTab =
                        if (event.actionMasked == MotionEvent.ACTION_CANCEL) selectedTab
                        else nearest
                    targetPos = finalTab.toFloat()
                    targetExpand = 0f
                    if (finalTab != selectedTab) {
                        selectedTab = finalTab
                        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        onTabSelected(finalTab)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && abs(event.x - downX) < 10f * d) {
                        onTabSelected(finalTab)
                    }
                    startAnimation()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun recordBackdrop(node: RenderNode): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val src = backdropSource ?: return false
        if (isCapturingBackdrop || src.width <= 0 || src.height <= 0) return false
        isCapturingBackdrop = true
        return try {
            getLocationInWindow(selfLoc)
            src.getLocationInWindow(sourceLoc)
            val dx = (selfLoc[0] - sourceLoc[0]).toFloat()
            val dy = (selfLoc[1] - sourceLoc[1]).toFloat()
            node.setPosition(0, 0, width, height)
            val rec = node.beginRecording(width, height)
            rec.translate(-dx, -dy)
            src.draw(rec)
            node.endRecording()
            true
        } catch (_: Throwable) {
            false
        } finally {
            isCapturingBackdrop = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun updateLensShader(rect: RectF, radius: Float, expand: Float) {
        val shader = lensRuntimeShader ?: return
        val node = lensShaderNode ?: return
        shader.setFloatUniform("rect", rect.left, rect.top, rect.right, rect.bottom)
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("expand", expand)
        shader.setFloatUniform("density", d)
        val optical = RenderEffect.createRuntimeShaderEffect(shader, "content")
        val lightBlur = RenderEffect.createBlurEffect(2.5f * d, 2.5f * d, Shader.TileMode.CLAMP)
        node.setRenderEffect(RenderEffect.createChainEffect(optical, lightBlur))
    }

    private fun drawTabItems(canvas: Canvas, color: Int, scale: Float, cx: Float, cy: Float) {
        val innerLeft = innerPadPx
        val slotW = (width - innerPadPx * 2f) / 4f
        val barTop = overflowPx
        val iconSize = (23f * d).toInt()
        val iconTop = barTop + 10.5f * d
        val textBaseline = barTop + 49f * d

        canvas.save()
        if (scale != 1f) canvas.scale(scale, scale, cx, cy)
        textPaint.color = color
        for (i in 0 until 4) {
            val itemCx = innerLeft + slotW * (i + 0.5f)
            icons[i]?.let { drawable ->
                val l = (itemCx - iconSize / 2f).toInt()
                val t = iconTop.toInt()
                drawable.setBounds(l, t, l + iconSize, t + iconSize)
                drawable.setTint(color)
                drawable.draw(canvas)
            }
            canvas.drawText(labels[i], itemCx, textBaseline, textPaint)
        }
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        if (w <= 0f) return
        val barTop = overflowPx
        val barBottom = overflowPx + pillHeightPx
        val outerR = pillHeightPx / 2f

        outerRect.set(0f, barTop, w, barBottom)
        outerPath.reset()
        outerPath.addRoundRect(outerRect, outerR, outerR, Path.Direction.CW)

        // 1. Outer Liquid Glass Capsule: live GPU frosted blur + ultra-thin dark glass tint
        val hasGpuBlur =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                canvas.isHardwareAccelerated &&
                outerBlurNode != null &&
                recordBackdrop(outerBlurNode!!)
        if (hasGpuBlur) {
            canvas.save()
            canvas.clipPath(outerPath)
            canvas.drawRenderNode(outerBlurNode!!)
            canvas.restore()
        }

        paint.style = Paint.Style.FILL
        paint.shader =
            LinearGradient(
                0f,
                barTop,
                0f,
                barBottom,
                if (hasGpuBlur)
                    intArrayOf(
                        Color.argb(104, 42, 42, 46), // lets posters & text glow warmly through glass
                        Color.argb(122, 20, 20, 24),
                    )
                else
                    intArrayOf(Color.argb(215, 34, 34, 38), Color.argb(228, 18, 18, 22)),
                null,
                Shader.TileMode.CLAMP,
            )
        canvas.drawPath(outerPath, paint)
        paint.shader = null

        // Delicate 0.8dp specular glass rim on outer capsule
        strokePaint.strokeWidth = 0.85f * d
        strokePaint.shader =
            LinearGradient(
                0f,
                barTop,
                0f,
                barBottom,
                intArrayOf(
                    Color.argb(85, 255, 255, 255),
                    Color.argb(18, 255, 255, 255),
                    Color.argb(58, 255, 255, 255),
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        canvas.drawPath(outerPath, strokePaint)
        strokePaint.shader = null

        // 2. Compute Liquid Glass Lens geometry
        val slotW = (w - innerPadPx * 2f) / 4f
        val lensCx = innerPadPx + slotW * (lensPos + 0.5f)
        val lensCy = (barTop + barBottom) / 2f
        val exp = lensExpand.coerceIn(0f, 1.2f)
        val velStretch = (abs(posVelocity) * 2.0f * d).coerceAtMost(9f * d) * exp
        val baseW = slotW
        val baseH = pillHeightPx - innerPadPx * 2f
        val curW = baseW + exp * (14f * d) + velStretch
        val curH = baseH + exp * (13f * d) - velStretch * 0.2f
        val lensR = curH / 2f

        lensRect.set(lensCx - curW / 2f, lensCy - curH / 2f, lensCx + curW / 2f, lensCy + curH / 2f)
        lensPath.reset()
        lensPath.addRoundRect(lensRect, lensR, lensR, Path.Direction.CW)

        // 3. Draw crystal-clear refracted glass lens (expanded) OR subtle smoked resting pill
        if (exp > 0.02f) {
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    canvas.isHardwareAccelerated &&
                    lensShaderNode != null &&
                    recordBackdrop(lensShaderNode!!)
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    updateLensShader(lensRect, lensR, exp)
                }
                canvas.save()
                canvas.clipPath(lensPath)
                canvas.drawRenderNode(lensShaderNode!!)
                canvas.restore()
            } else {
                // Fallback glass tint on older APIs
                paint.color = Color.argb((34 * exp).toInt(), 255, 255, 255)
                canvas.drawPath(lensPath, paint)
            }
            // Ultra-light top/bottom glass reflection (NO dark muddy fill!)
            paint.shader =
                LinearGradient(
                    lensRect.left,
                    lensRect.top,
                    lensRect.left,
                    lensRect.bottom,
                    intArrayOf(
                        Color.argb((36 * exp).toInt(), 255, 255, 255),
                        Color.argb(0, 255, 255, 255),
                        Color.argb((22 * exp).toInt(), 190, 210, 255),
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            canvas.drawPath(lensPath, paint)
            paint.shader = null
        } else {
            // Resting active pill: clean translucent dark glass pocket matching iOS video 00:01 / 00:02
            paint.color = Color.argb(92, 0, 0, 0)
            canvas.drawPath(lensPath, paint)
        }

        // 4. Pass 1: Draw crisp white tabs ONLY OUTSIDE lensPath (clipOutPath = zero bleed-through!)
        canvas.save()
        canvas.clipOutPath(lensPath)
        drawTabItems(canvas, Color.WHITE, scale = 1f, cx = lensCx, cy = lensCy)
        canvas.restore()

        // 5. Pass 2: Draw magnified #5865F2 tabs ONLY INSIDE crystal-clear lensPath!
        canvas.save()
        canvas.clipPath(lensPath)
        val mag = 1f + 0.07f * exp
        drawTabItems(canvas, accentColor, scale = mag, cx = lensCx, cy = lensCy)
        canvas.restore()

        // 6. Pass 3: Subtle crisp specular rim on expanded Liquid Glass lens
        if (exp > 0.02f) {
            strokePaint.strokeWidth = 1.15f * d
            strokePaint.shader =
                LinearGradient(
                    lensRect.left,
                    lensRect.top,
                    lensRect.left,
                    lensRect.bottom,
                    intArrayOf(
                        Color.argb((185 * exp).toInt(), 255, 255, 255),
                        Color.argb((24 * exp).toInt(), 255, 255, 255),
                        Color.argb((135 * exp).toInt(), 210, 225, 255),
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            canvas.drawPath(lensPath, strokePaint)
            strokePaint.shader = null
        }
    }
}
