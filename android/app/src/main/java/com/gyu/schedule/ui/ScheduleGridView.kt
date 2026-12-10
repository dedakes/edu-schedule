package com.gyu.schedule.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.gyu.schedule.data.Course
import com.gyu.schedule.data.Schedule
import java.util.Calendar

/**
 * 课表网格：左侧节次、顶部星期 + 日期，中间按「第几周」显示课程块。
 *
 * 排版规则：
 * - 7 天平分宽度；课程块是实色卡片 + 白字，块之间留 2.5dp 白缝；
 * - 一门课跟两节就画成一整个块（解析层已把相邻节次合并）；
 * - 同一格里有多门课时竖向切分，保证每门课都有整列宽度；
 * - 表头第二行是本周日期，今天用主色胶囊标出来。
 */
class ScheduleGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onCourseClick: ((Course) -> Unit)? = null

    var week: Int = 1
        set(value) {
            field = value
            invalidate()
        }

    var schedule: Schedule? = null
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }

    /** 今天星期几（1-7），0 表示不高亮。 */
    var today: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    /** 当前显示的周是不是"本周"，只有本周才点亮今天的日期。 */
    var isCurrentWeek: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    /** 本周 7 天的日期文本（如 "12/7"），空着就只显示星期。 */
    var weekDates: List<String> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity

    // 一格的高度给足，宁可整体超出屏幕交给外层页面滚动，也不要把课名压成省略号
    private val rowHeight = 66f * density
    private val leftWidth = 22f * density
    private val gap = 2.5f * density
    private val corner = 7f * density

    private val headerHeight: Float
        get() = if (weekDates.isEmpty()) 32f * density else 46f * density

    private val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val blockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3B6FF6.toInt() }

    private val dayPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7A8194.toInt()
        textSize = 11f * scaled
        textAlign = Paint.Align.CENTER
    }
    private val todayDayPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3B6FF6.toInt()
        textSize = 11f * scaled
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFA8AEBD.toInt()
        textSize = 9.5f * scaled
        textAlign = Paint.Align.CENTER
    }
    private val todayDatePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 9.5f * scaled
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val sectionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF9AA1B2.toInt()
        textSize = 9.5f * scaled
        textAlign = Paint.Align.CENTER
    }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        isFakeBoldText = true
    }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
    }

    /** 参考教务系统的配色：实色底 + 白字，色相差开，相邻课一眼能分。 */
    private val palette = intArrayOf(
        0xFF5B8DEF.toInt(), 0xFFE4726E.toInt(), 0xFF52B788.toInt(), 0xFFE0A33E.toInt(),
        0xFF8E7CC3.toInt(), 0xFF4FB3C4.toInt(), 0xFFE07A9B.toInt(), 0xFF9BBF5B.toInt(),
        0xFFEF9A5A.toInt(), 0xFF6C8EBF.toInt()
    )

    private val hits = mutableListOf<Pair<RectF, Course>>()
    private var downX = 0f
    private var downY = 0f

    private val rows: Int
        get() = ((schedule?.maxSection ?: 10).coerceAtLeast(10)).coerceAtMost(14)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (headerHeight + rows * rowHeight).toInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val header = headerHeight
        val colWidth = (width - leftWidth) / 7f

        // 没课的地方就是白的：不画格子线、不铺底色，只在有课的位置画课程块
        canvas.drawRect(0f, 0f, width.toFloat(), header, headerBgPaint)
        drawHeader(canvas, header, colWidth)

        hits.clear()
        blocks(colWidth, header).forEach { block ->
            blockPaint.color = colorOf(block.course.name)
            canvas.drawRoundRect(block.rect, corner, corner, blockPaint)
            drawCourseText(canvas, block.course, block.rect)
        }
    }

    /** 画面上真实落位的课程块（测试里也直接用它验算几何，避免"看起来合并了其实没有"）。 */
    internal data class Block(val rect: RectF, val course: Course)

    internal fun blocksForTest(): List<Block> {
        if (width == 0) return emptyList()
        return blocks((width - leftWidth) / 7f, headerHeight)
    }

    internal val rowHeightPx: Float get() = rowHeight
    internal val headerHeightPx: Float get() = headerHeight

    private fun blocks(colWidth: Float, header: Float): List<Block> {
        val result = ArrayList<Block>()
        val courses = (schedule?.coursesOf(if (week <= 0) 1 else week) ?: emptyList())
            .filter { it.day in 1..7 && it.start >= 1 && it.end >= it.start }

        // 同一格（同一天、同一起止节次）有多门课时竖向切分，保证每门课都占满整列宽度
        courses.groupBy { Triple(it.day, it.start, it.end) }.forEach { (key, group) ->
            val cellLeft = leftWidth + (key.first - 1) * colWidth
            val cellRight = cellLeft + colWidth
            val cellTop = header + (key.second - 1) * rowHeight
            val cellBottom = header + key.third * rowHeight

            val slotHeight = (cellBottom - cellTop - gap * (group.size + 1)) / group.size
            group.forEachIndexed { index, course ->
                val slotTop = cellTop + gap + index * (slotHeight + gap)
                val rect = RectF(cellLeft + gap, slotTop, cellRight - gap, slotTop + slotHeight)
                if (rect.height() < 8f || rect.width() < 8f) return@forEachIndexed
                result.add(Block(rect, course))
                hits.add(rect to course)
            }
        }
        return result
    }

    private fun drawHeader(canvas: Canvas, header: Float, colWidth: Float) {
        val days = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val hasDates = weekDates.size == 7

        days.forEachIndexed { index, label ->
            val centerX = leftWidth + colWidth * (index + 0.5f)
            val isToday = today == index + 1 && isCurrentWeek
            val paint = if (isToday) todayDayPaint else dayPaint

            if (hasDates) {
                val dayBaseline = header * 0.42f - (paint.descent() + paint.ascent()) / 2f
                canvas.drawText(label, centerX, dayBaseline, paint)

                val date = weekDates[index]
                if (isToday) {
                    val textWidth = todayDatePaint.measureText(date)
                    val pillWidth = textWidth + 10f * density
                    val pillHeight = 15f * density
                    val pillTop = header * 0.58f
                    val pill = RectF(
                        centerX - pillWidth / 2f, pillTop,
                        centerX + pillWidth / 2f, pillTop + pillHeight
                    )
                    canvas.drawRoundRect(pill, pillHeight / 2f, pillHeight / 2f, pillPaint)
                    val baseline = pill.centerY() - (todayDatePaint.descent() + todayDatePaint.ascent()) / 2f
                    canvas.drawText(date, centerX, baseline, todayDatePaint)
                } else {
                    val dateBaseline = header * 0.82f
                    canvas.drawText(date, centerX, dateBaseline, datePaint)
                }
            } else {
                val baseline = header / 2f - (paint.descent() + paint.ascent()) / 2f
                canvas.drawText(label, centerX, baseline, paint)
            }
        }

        // 左侧节次
        for (row in 0 until rows) {
            val centerY = header + rowHeight * (row + 0.5f)
            val baseline = centerY - (sectionPaint.descent() + sectionPaint.ascent()) / 2f
            canvas.drawText((row + 1).toString(), leftWidth / 2f, baseline, sectionPaint)
        }
    }

    private fun drawCourseText(canvas: Canvas, course: Course, rect: RectF) {
        val padding = 3.5f * density
        val textWidth = (rect.width() - padding * 2).toInt().coerceAtLeast(6)
        val textHeight = rect.height() - padding * 2
        if (textHeight < 6f) return

        // 课名字号跟着格子宽度走：一行大约 4 个字
        val nameSp = ((rect.width() / density) / 4.4f).coerceIn(9f, 12f)
        namePaint.textSize = nameSp * scaled
        val lineHeight = namePaint.textSize * 1.14f
        val maxLines = (textHeight / lineHeight).toInt().coerceIn(1, 3)

        val layout = StaticLayout.Builder
            .obtain(course.name, 0, course.name.length, namePaint, textWidth)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.0f)
            .setIncludePad(false)
            .build()

        canvas.save()
        canvas.translate(rect.left + padding, rect.top + padding)
        layout.draw(canvas)
        var used = layout.height.toFloat()

        // 空间够就再显示 @地点、以及单双周之类的周次说明
        val subSize = 8.5f * scaled
        subPaint.textSize = subSize
        val lineGap = 1f * density
        val lines = mutableListOf<String>()
        if (course.location.isNotBlank()) lines.add("@${course.location}")
        if (course.weekText.isNotBlank()) lines.add(course.weekText)

        lines.forEach { text ->
            if (used + subSize > textHeight) return@forEach
            val line = TextUtils.ellipsize(
                text, subPaint, textWidth.toFloat(), TextUtils.TruncateAt.END
            ).toString()
            used += subSize + lineGap
            canvas.drawText(line, 0f, used, subPaint)
        }
        canvas.restore()
    }

    private fun colorOf(name: String): Int {
        if (name.isEmpty()) return palette[0]
        val index = (name.hashCode() and 0x7FFFFFFF) % palette.size
        return palette[index]
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (Math.abs(event.x - downX) < 12f * density &&
                    Math.abs(event.y - downY) < 12f * density
                ) {
                    hits.lastOrNull { it.first.contains(event.x, event.y) }?.let {
                        performClick()
                        onCourseClick?.invoke(it.second)
                        return true
                    }
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    companion object {
        fun todayWeekday(): Int {
            val dayOfWeek = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
            return if (dayOfWeek == Calendar.SUNDAY) 7 else dayOfWeek - 1
        }
    }
}
