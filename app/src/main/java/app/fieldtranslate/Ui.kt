package app.fieldtranslate

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.graphics.PathParser
import androidx.core.graphics.withTranslation
import androidx.core.view.isNotEmpty
import androidx.core.widget.doAfterTextChanged

internal object Ink {
    val blue = Color.rgb(22, 87, 205)
    val pale = Color.rgb(235, 243, 255)
    val dark = Color.rgb(22, 34, 55)
    val soft = Color.rgb(84, 101, 127)
    val rule = Color.rgb(218, 226, 239)
    val red = Color.rgb(176, 38, 46)
    val white = Color.WHITE
}

internal enum class Icon(val path: String) {
    CLEAR("M6,6 L18,18 M18,6 L6,18"),
    MIC("M9,6 a3,3 0 0,1 6,0 v6 a3,3 0 0,1 -6,0 Z M5,11 v1 a7,7 0 0,0 14,0 v-1 M12,19 v3 M9,22 h6"),
    KEY("M2,5 H22 V19 H2 Z M5,9 h1 M9,9 h1 M13,9 h1 M17,9 h1 M5,12 h1 M9,12 h1 M13,12 h1 M17,12 h1 M8,15.5 h8"),
    CAMERA("M2,7 h5 L9,4 h6 l2,3 h5 v13 H2 Z M16,13 a4,4 0 1,0 -8,0 a4,4 0 1,0 8,0"),
    BOOK("M5,3 H20 V21 H5 Q3,21 3,19 V5 Q3,3 5,3 M7,3 V21 M10,8 H17 M10,12 H17 M10,16 H14"),
    PHOTO("M3,4 H21 V20 H3 Z M3,17 L9,11 L13,15 L16,12 L21,17 M17,8 a1.5,1.5 0 1,0 -3,0 a1.5,1.5 0 1,0 3,0"),
    CHAT("M4,4 H16 V14 H9 L5,17 V14 H2 V4 Z M19,8 H22 V18 H19 V21 L15,18 H11"),
    EDIT("M4,16 L17,3 L21,7 L8,20 L3,21 Z M14,6 L18,10 M13,21 H21"),
    TRASH("M3,6 H21 M9,6 V3 H15 V6 M5,6 L6,21 H18 L19,6 M10,10 V17 M14,10 V17"),
    SEND("M4,12 V21 H20 V12 M12,15 V3 M7,8 L12,3 L17,8"),
    LEFT("M15,5 L8,12 L15,19"), RIGHT("M9,5 L16,12 L9,19"),
    OFF("M2,2 L22,22 M5,7 H2 V20 H16 M10,4 H15 L17,7 H22 V17 M8,11 Q6,18 14,17"),
    COPY("M8,8 H21 V21 H8 Z M4,16 H3 V3 H16 V4")
}

internal class LineIcon(icon: Icon, color: Int, private val px: Int) : Drawable() {
    private val path = PathParser.createPathFromPathData(icon.path)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.85f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        canvas.withTranslation(bounds.left.toFloat(),bounds.top.toFloat()) {
            scale(bounds.width()/24f,bounds.height()/24f)
            drawPath(path,pen)
        }
    }
    override fun getIntrinsicHeight() = px
    override fun getIntrinsicWidth() = px
    override fun setAlpha(alpha: Int) { pen.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { pen.colorFilter = colorFilter }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal open class Ui(val ctx: Context) {
    val normal: Typeface by lazy { ctx.resources.getFont(R.font.pretendard) }
    val bold: Typeface by lazy { Typeface.create(normal,700,false) }
    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density + .5f).toInt()
    fun weight() = LinearLayout.LayoutParams(0,-2,1f)
    fun stretch() = LinearLayout.LayoutParams(-1,0,1f)
    fun box(bg: Int, line: Int = 0, radius: Int = 11) = GradientDrawable().apply {
        setColor(bg)
        if (line != 0) setStroke(dp(1),line)
        cornerRadius = dp(radius).toFloat()
    }
    fun column(parent: LinearLayout? = null) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        parent?.addView(this,LinearLayout.LayoutParams(-1,-2))
    }
    fun row(parent: LinearLayout) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        parent.addView(this,LinearLayout.LayoutParams(-1,-2))
    }
    fun scroller(parent: LinearLayout, height: Int = 0): LinearLayout {
        val scroll = ScrollView(ctx).apply { isFillViewport = true }
        parent.addView(scroll,if (height == 0) stretch() else LinearLayout.LayoutParams(-1,dp(height)))
        return column().also { scroll.addView(it,FrameLayout.LayoutParams(-1,-2)) }
    }
    fun gap(parent: LinearLayout, n: Int = 10) = parent.addView(Space(ctx),LinearLayout.LayoutParams(-1,dp(n)))
    fun rule(parent: LinearLayout) = parent.addView(View(ctx).apply { setBackgroundColor(Ink.rule) },LinearLayout.LayoutParams(-1,dp(1)))
    fun label(p: LinearLayout, s: String, sp: Int = 16, strong: Boolean = false, color: Int = Ink.dark) =
        TextView(ctx).apply {
            typeface = if (strong) bold else normal
            textSize = sp.toFloat()
            setTextColor(color)
            text = s
            setLineSpacing(dp(2).toFloat(),1f)
            setPadding(0,dp(3),0,dp(3))
            p.addView(this,if (p.orientation == LinearLayout.HORIZONTAL) weight() else LinearLayout.LayoutParams(-1,-2))
        }

    fun heading(p: LinearLayout, s: String) = label(p,s,24,true)
    fun field(p: LinearLayout, prompt: String, value: String = "", one: Boolean = false): EditText {
        val wrap = FrameLayout(ctx)
        p.addView(wrap,if (p.orientation == LinearLayout.HORIZONTAL) weight() else LinearLayout.LayoutParams(-1,-2))
        val input = EditText(ctx).apply {
            typeface = normal
            textSize = 16f
            setTextColor(Ink.dark)
            setHintTextColor(Ink.soft)
            hint = prompt
            setOnFocusChangeListener { _, focused -> hint = if (focused) "" else prompt }
            isSaveEnabled = false
            setSingleLine(one)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                (if (one) 0 else InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            setText(value)
            minHeight = dp(48)
            background = box(Ink.white,Ink.rule)
            setPaddingRelative(dp(12),dp(10),dp(48),dp(10))
            wrap.addView(this,FrameLayout.LayoutParams(-1,-2))
        }
        val clear = ImageButton(ctx).apply {
            setImageDrawable(LineIcon(Icon.CLEAR,Ink.soft,dp(20)))
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "$prompt 전체 지우기"
            visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener {
                if (input.isEnabled) {
                    input.requestFocus()
                    input.text.clear()
                }
            }
            wrap.addView(this,FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP or Gravity.END))
        }
        input.doAfterTextChanged { clear.visibility = if (it.isNullOrEmpty()) View.GONE else View.VISIBLE }
        return input
    }

    fun button(p: LinearLayout, s: String, primary: Boolean = false, icon: Icon? = null,
               compact: Boolean = false, danger: Boolean = false, click: () -> Unit) =
        Button(ctx).apply {
            stateListAnimator = null
            elevation = 0f
            val fg = when { danger -> Ink.red; primary -> Ink.white; else -> Ink.blue }
            val bg = when { primary -> Ink.blue; compact -> Ink.white; else -> Ink.pale }
            typeface = bold
            isAllCaps = false
            textSize = if (compact) 14f else 15f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(7),dp(6),dp(7),dp(6))
            background = RippleDrawable(ColorStateList.valueOf(0x210047B0),box(bg),null)
            setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),
                intArrayOf(if (primary) 0xAAFFFFFF.toInt() else Ink.soft,fg)))
            if (icon != null) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(LineIcon(icon,fg,dp(18)),null,null,null)
                compoundDrawablePadding = dp(5)
            }
            text = s
            setOnClickListener { click() }
            val horizontal = p.orientation == LinearLayout.HORIZONTAL
            val params = if (horizontal && !compact) weight() else LinearLayout.LayoutParams(if (horizontal) -2 else -1,-2)
            if (horizontal && p.isNotEmpty()) params.marginStart = dp(6)
            p.addView(this,params)
        }

    fun fit(view: TextView, max: Int = 20, min: Int = 18) {
        fun measure() {
            val area = view.width - view.paddingLeft - view.paddingRight
            if (area <= 0) return
            val paint = android.text.TextPaint(view.paint)
            val size = (max downTo min).firstOrNull {
                paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,it.toFloat(),ctx.resources.displayMetrics)
                android.text.StaticLayout.Builder.obtain(view.text,0,view.length(),paint,area).build().lineCount <= 3
            } ?: min
            view.textSize = size.toFloat()
        }
        view.doAfterTextChanged { measure() }
        view.addOnLayoutChangeListener { _,l,_,r,_,oldL,_,oldR,_ -> if (r-l != oldR-oldL) measure() }
    }
    fun toast(msg: String) = Toast.makeText(ctx,msg,Toast.LENGTH_SHORT).show()
}
