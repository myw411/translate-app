package app.fieldtranslate

import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.*
import java.io.OutputStream

internal fun writeReport(output: OutputStream, title: String, sections: Sequence<Pair<String,ByteArray?>>, font: Typeface) {
    val pdf = PdfDocument()
    try {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font }
        var number = 0
        fun next() = pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++number).create())
        var page = next()
        var y = 44
        fun advance() {
            pdf.finishPage(page)
            page = next()
            y = 44
        }
        fun paragraph(text: String, size: Float) {
            paint.textSize = size
            paint.color = if (size > 13) Color.rgb(25,71,171) else Color.BLACK
            val layout = StaticLayout.Builder.obtain(text,0,text.length,paint,507)
                .setLineSpacing(4f,1f).build()
            for (i in 0 until layout.lineCount) {
                val height = layout.getLineBottom(i) - layout.getLineTop(i)
                if (y + height > 798) advance()
                val line = text.substring(layout.getLineStart(i),layout.getLineEnd(i)).trimEnd()
                page.canvas.drawText(line,44f,(y + layout.getLineBaseline(i) - layout.getLineTop(i)).toFloat(),paint)
                y += height
            }
            y += 14
        }
        try {
            paragraph(title,20f)
            for ((section,photo) in sections) {
                if (photo != null) {
                    requireNotNull(BitmapFactory.decodeByteArray(photo,0,photo.size)).let { bitmap ->
                        val scale = minOf(507f/bitmap.width,220f/bitmap.height)
                        val height = bitmap.height * scale
                        if (y + height + 50 > 798) advance()
                        page.canvas.drawBitmap(bitmap,null,RectF(44f,y.toFloat(),44f+bitmap.width*scale,y+height),null)
                        y += height.toInt()+8
                    }
                }
                paragraph(section,12f)
            }
        } finally { pdf.finishPage(page) }
        pdf.writeTo(output)
    } finally { pdf.close() }
}
