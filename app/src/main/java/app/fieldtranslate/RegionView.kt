package app.fieldtranslate

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import androidx.core.graphics.withSave

/** Bounds use the displayed bitmap rectangle, excluding any letterboxing in the view. */
@android.annotation.SuppressLint("ViewConstructor") // Created only with a runtime image, never inflated from XML.
internal class RegionView(context: Context, private val source: Bitmap) : View(context) {
    private val image = RectF()
    private val area = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val density = resources.displayMetrics.density
    private var lastX = 0f
    private var lastY = 0f
    private var move = false
    private var leftEdge = false
    private var upperEdge = false
    private var adjustX = false
    private var adjustY = false

    init {
        contentDescription = "모서리나 테두리를 끌어 영어 영역을 선택하세요"
        setBackgroundColor(Color.rgb(16,25,38))
    }

    override fun onSizeChanged(w: Int,h: Int,oldw: Int,oldh: Int) {
        val scale = minOf(w.toFloat()/source.width,h.toFloat()/source.height)
        image.set(0f,0f,source.width*scale,source.height*scale)
        image.offset((w-image.width())/2,(h-image.height())/2)
        area.set(image)
        area.inset(image.width()*.08f,image.height()*.08f)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawBitmap(source,null,image,paint)
        canvas.withSave {
            clipOutRect(area)
            drawColor(0x84000000.toInt())
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density * 2
        paint.color = Color.WHITE
        canvas.drawRect(area,paint)
        paint.style = Paint.Style.FILL
        for (x in listOf(area.left,area.right)) for (y in listOf(area.top,area.bottom)) {
            canvas.drawCircle(x,y,density * 6,paint)
        }
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                leftEdge = x < area.centerX()
                upperEdge = y < area.centerY()
                adjustX = abs(x-(if (leftEdge) area.left else area.right)) < 26*density
                adjustY = abs(y-(if (upperEdge) area.top else area.bottom)) < 26*density
                move = area.contains(x,y) && !adjustX && !adjustY
                if (!move && !adjustX && !adjustY) {
                    adjustX = true
                    adjustY = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (move) {
                    area.offset((x-lastX).coerceIn(image.left-area.left,maxOf(image.left-area.left,image.right-area.right)),
                        (y-lastY).coerceIn(image.top-area.top,maxOf(image.top-area.top,image.bottom-area.bottom)))
                } else {
                    val min = minOf(density*32,image.width()*.3f,image.height()*.3f)
                    if (adjustX) {
                        if (leftEdge) area.left = x.coerceIn(image.left,maxOf(image.left,area.right-min))
                        else area.right = x.coerceIn(minOf(image.right,area.left+min),image.right)
                    }
                    if (adjustY) {
                        if (upperEdge) area.top = y.coerceIn(image.top,maxOf(image.top,area.bottom-min))
                        else area.bottom = y.coerceIn(minOf(image.bottom,area.top+min),image.bottom)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        lastX = x
        lastY = y
        return true
    }

    fun selected(): Rect {
        if (image.isEmpty) return Rect(0,0,source.width,source.height)
        val scale = source.width / image.width()
        val left = ((area.left-image.left)*scale).toInt().coerceIn(0,source.width-1)
        val top = ((area.top-image.top)*scale).toInt().coerceIn(0,source.height-1)
        val right = ((area.right-image.left)*scale).toInt().coerceIn(left+1,source.width)
        val bottom = ((area.bottom-image.top)*scale).toInt().coerceIn(top+1,source.height)
        return Rect(left,top,right,bottom)
    }
}
