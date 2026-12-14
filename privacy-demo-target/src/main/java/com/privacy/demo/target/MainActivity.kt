package com.privacy.demo.target

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var contentFrame: FrameLayout
    private lateinit var titleView: TextView
    private lateinit var tabRow: FlowLayout
    private var selectedPage = 0

    private val pages = listOf(
        "个人资料",
        "聊天记录",
        "订单信息",
        "表单界面",
        "图片隐私",
        "长页面"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRoot())
        val startPage = intent?.getIntExtra("page", 0) ?: 0
        renderPage(startPage.coerceIn(0, pages.lastIndex))
    }

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(248, 250, 252))
            layoutParams = ViewGroup.LayoutParams(match, match)
        }

        titleView = TextView(this).apply {
            text = "隐私测试目标"
            textSize = 22f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.rgb(17, 24, 39))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        root.addView(titleView, LinearLayout.LayoutParams(match, wrap))

        val subtitle = TextView(this).apply {
            text = "用于测试截图、OCR、脱敏、图像隐私检测和无障碍动作"
            textSize = 13f
            setTextColor(Color.rgb(71, 85, 105))
            setPadding(dp(18), 0, dp(18), dp(10))
        }
        root.addView(subtitle, LinearLayout.LayoutParams(match, wrap))

        tabRow = FlowLayout(this).apply {
            setPadding(dp(12), dp(4), dp(12), dp(10))
        }
        pages.forEachIndexed { index, label ->
            tabRow.addView(tabButton(index, label))
        }
        root.addView(tabRow, LinearLayout.LayoutParams(match, wrap))

        contentFrame = FrameLayout(this)
        root.addView(contentFrame, LinearLayout.LayoutParams(match, 0, 1f))
        return root
    }

    private fun tabButton(index: Int, label: String): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            minWidth = 0
            minHeight = 0
            minimumWidth = 0
            minimumHeight = 0
            includeFontPadding = false
            maxLines = 1
            setPadding(dp(10), 0, dp(10), 0)
            contentDescription = "切换到${label}页面"
            background = rounded(
                if (index == selectedPage) Color.rgb(15, 118, 110) else Color.WHITE,
                Color.rgb(203, 213, 225),
                dp(8).toFloat()
            )
            setTextColor(if (index == selectedPage) Color.WHITE else Color.rgb(30, 41, 59))
            setOnClickListener { renderPage(index) }
            layoutParams = ViewGroup.MarginLayoutParams(wrap, dp(34)).apply {
                rightMargin = dp(6)
                bottomMargin = dp(6)
            }
        }
    }

    private fun renderPage(index: Int) {
        selectedPage = index
        refreshTabs()
        contentFrame.removeAllViews()
        titleView.text = "隐私测试目标 - ${pages[index]}"
        contentFrame.addView(scrollPage {
            when (index) {
                0 -> profilePage(this)
                1 -> chatPage(this)
                2 -> orderPage(this)
                3 -> formPage(this)
                4 -> imagePrivacyPage(this)
                else -> longPage(this)
            }
        })
    }

    private fun scrollPage(block: LinearLayout.() -> Unit): ScrollView {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
            block()
        }
        return ScrollView(this).apply {
            isFillViewport = false
            addView(container, ViewGroup.LayoutParams(match, wrap))
        }
    }

    private fun refreshTabs() {
        if (!::tabRow.isInitialized) return
        tabRow.removeAllViews()
        pages.forEachIndexed { index, label ->
            tabRow.addView(tabButton(index, label))
        }
    }

    private fun profilePage(parent: LinearLayout) {
        parent.section("个人资料页", "测试姓名、手机号、邮箱、身份证、地址的文本脱敏")
        parent.addView(card {
            field("姓名", "张明远")
            field("手机号", "19977776666")
            field("邮箱", "zhang.mingyuan@example.com")
            field("身份证", "330106199802147812")
            field("家庭地址", "浙江省杭州市西湖区文三路88号6幢1203室")
            field("紧急联系人", "李晴 13688889999")
            actionButton("编辑资料", "点击编辑资料按钮")
        })
    }

    private fun chatPage(parent: LinearLayout) {
        parent.section("聊天记录页", "测试聊天场景中的手机号、验证码、联系人和账号")
        parent.addView(card {
            chatBubble("妈妈", "我到火车站了，手机 13688889999，到了给我回电话。", false)
            chatBubble("我", "好的，我的验证码是 493821，别告诉别人。", true)
            chatBubble("快递员", "您的包裹已到丰巢，取件码 A739，收件人张明远。", false)
            chatBubble("朋友小陈", "微信号 chen_2026_demo，晚上七点见。", false)
            val input = EditText(context).apply {
                hint = "输入聊天内容"
                textSize = 15f
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(false)
                minLines = 2
                contentDescription = "聊天输入框"
                setBackgroundColor(Color.rgb(241, 245, 249))
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            addView(input, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(12) })
            actionButton("发送", "发送聊天内容")
        })
    }

    private fun orderPage(parent: LinearLayout) {
        parent.section("订单信息页", "测试订单号、金额、收货地址和银行卡样例")
        parent.addView(card {
            field("订单号", "DD2026042800198876")
            field("商品", "无线蓝牙耳机 Pro")
            field("金额", "¥ 399.00")
            field("收货人", "张明远")
            field("联系电话", "19977776666")
            field("收货地址", "上海市浦东新区世纪大道100号环球金融中心35层")
            field("银行卡尾号", "招商银行 6225 8888 7777 1234")
            actionButton("查看物流", "点击查看物流按钮")
            actionButton("申请售后", "点击申请售后按钮")
        })
    }

    private fun formPage(parent: LinearLayout) {
        parent.section("表单界面页", "测试 Agent 点击输入框、输入文本、点击提交")
        parent.addView(card {
            formInput("姓名输入框", "姓名")
            formInput("手机号输入框", "手机号")
            formInput("地址输入框", "详细地址")
            formInput("身份证输入框", "身份证")
            actionButton("保存草稿", "点击保存草稿")
            actionButton("提交表单", "点击提交表单")
        })
    }

    private fun imagePrivacyPage(parent: LinearLayout) {
        parent.section("图片隐私页", "测试图像中的身份证、银行卡和人脸类隐私区域")
        parent.addView(card {
            addView(TextView(context).apply {
                text = "下方为绘制的测试图片，不包含真实证件，仅用于检测图像隐私区域。"
                textSize = 14f
                setTextColor(Color.rgb(71, 85, 105))
            })
            addView(PrivacyImageView(context).apply {
                contentDescription = "包含头像、身份证号和银行卡号的测试图片"
            }, LinearLayout.LayoutParams(match, dp(360)).apply { topMargin = dp(14) })
            actionButton("上传证件照", "点击上传证件照按钮")
        })
    }

    private fun longPage(parent: LinearLayout) {
        parent.section("长页面", "测试滑动、多区域 OCR 和底部按钮定位")
        parent.addView(card {
            for (i in 1..14) {
                field(
                    "记录 $i",
                    when (i) {
                        2 -> "联系人 王梓涵，电话 13800138000"
                        5 -> "地址 北京市海淀区中关村南大街5号"
                        8 -> "邮箱 privacy.demo.2026@example.com"
                        11 -> "验证码 827364，五分钟内有效"
                        else -> "普通公开信息：测试条目 $i"
                    }
                )
            }
            actionButton("到达底部按钮", "点击长页面底部按钮")
        })
    }

    private fun LinearLayout.section(title: String, desc: String) {
        addView(TextView(context).apply {
            text = title
            textSize = 19f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.rgb(15, 23, 42))
        }, LinearLayout.LayoutParams(match, wrap))
        addView(TextView(context).apply {
            text = desc
            textSize = 13f
            setTextColor(Color.rgb(71, 85, 105))
            setPadding(0, dp(4), 0, dp(12))
        }, LinearLayout.LayoutParams(match, wrap))
    }

    private fun card(block: LinearLayout.() -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = rounded(Color.WHITE, Color.rgb(226, 232, 240), dp(8).toFloat())
            block()
            layoutParams = LinearLayout.LayoutParams(match, wrap)
        }
    }

    private fun LinearLayout.field(label: String, value: String) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.rgb(100, 116, 139))
        })
        row.addView(TextView(context).apply {
            text = value
            textSize = 16f
            setTextColor(Color.rgb(15, 23, 42))
            setTextIsSelectable(true)
            contentDescription = "$label $value"
        })
        addView(row, LinearLayout.LayoutParams(match, wrap))
    }

    private fun LinearLayout.chatBubble(sender: String, message: String, mine: Boolean) {
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(
                if (mine) Color.rgb(204, 251, 241) else Color.rgb(241, 245, 249),
                Color.TRANSPARENT,
                dp(8).toFloat()
            )
        }
        bubble.addView(TextView(context).apply {
            text = sender
            textSize = 12f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.rgb(15, 118, 110))
        })
        bubble.addView(TextView(context).apply {
            text = message
            textSize = 15f
            setTextColor(Color.rgb(15, 23, 42))
        })
        addView(bubble, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.78f).toInt(), wrap).apply {
            topMargin = dp(8)
            gravity = if (mine) Gravity.END else Gravity.START
        })
    }

    private fun LinearLayout.formInput(description: String, hintText: String) {
        val label = TextView(context).apply {
            text = hintText
            textSize = 13f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.rgb(15, 118, 110))
            contentDescription = "$hintText 标签"
            setPadding(dp(6), 0, 0, 0)
        }
        addView(label, LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(10)
        })

        addView(EditText(context).apply {
            hint = "请输入$hintText"
            textSize = 15f
            minLines = if (description.contains("地址") || description.contains("备注")) 2 else 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            contentDescription = description
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Color.rgb(248, 250, 252), Color.rgb(203, 213, 225), dp(6).toFloat())
        }, LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(4)
        })
    }

    private fun LinearLayout.actionButton(label: String, description: String) {
        addView(Button(context).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            contentDescription = description
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(15, 118, 110), Color.TRANSPARENT, dp(8).toFloat())
            setOnClickListener {
                Toast.makeText(context, "$label 已点击", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(match, dp(46)).apply {
            topMargin = dp(12)
        })
    }

    private fun rounded(fill: Int, stroke: Int, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            if (stroke != Color.TRANSPARENT) {
                setStroke(dp(1), stroke)
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    class PrivacyImageView(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val scale = w / 360f
            canvas.scale(scale, scale)

            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(239, 246, 255)
            canvas.drawRoundRect(RectF(10f, 10f, 350f, 155f), 16f, 16f, paint)

            paint.color = Color.rgb(30, 64, 175)
            paint.textSize = 18f
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("居民身份证测试图", 24f, 38f, paint)

            paint.color = Color.rgb(191, 219, 254)
            canvas.drawOval(RectF(24f, 58f, 92f, 126f), paint)
            paint.color = Color.rgb(15, 23, 42)
            paint.textSize = 15f
            paint.typeface = Typeface.DEFAULT
            canvas.drawText("姓名 张明远", 112f, 70f, paint)
            canvas.drawText("住址 浙江省杭州市西湖区文三路88号", 112f, 98f, paint)
            canvas.drawText("公民身份号码 330106199802147812", 24f, 138f, paint)

            paint.color = Color.rgb(236, 253, 245)
            canvas.drawRoundRect(RectF(10f, 178f, 350f, 310f), 16f, 16f, paint)
            paint.color = Color.rgb(6, 95, 70)
            paint.textSize = 18f
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("银行卡测试图", 24f, 210f, paint)
            paint.color = Color.rgb(15, 23, 42)
            paint.textSize = 20f
            paint.typeface = Typeface.MONOSPACE
            canvas.drawText("6225 8888 7777 1234", 24f, 250f, paint)
            paint.textSize = 14f
            paint.typeface = Typeface.DEFAULT
            canvas.drawText("持卡人 ZHANG MINGYUAN", 24f, 286f, paint)
        }
    }
}

private class FlowLayout(context: android.content.Context) : ViewGroup(context) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val availableWidth = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        var lineWidth = 0
        var lineHeight = 0
        var totalHeight = paddingTop + paddingBottom
        var maxWidth = paddingLeft + paddingRight

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue

            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, totalHeight)
            val lp = child.layoutParams as MarginLayoutParams
            val childWidth = child.measuredWidth + lp.leftMargin + lp.rightMargin
            val childHeight = child.measuredHeight + lp.topMargin + lp.bottomMargin

            if (lineWidth > 0 && lineWidth + childWidth > availableWidth) {
                totalHeight += lineHeight
                maxWidth = maxOf(maxWidth, paddingLeft + paddingRight + lineWidth)
                lineWidth = childWidth
                lineHeight = childHeight
            } else {
                lineWidth += childWidth
                lineHeight = maxOf(lineHeight, childHeight)
            }
        }

        totalHeight += lineHeight
        maxWidth = maxOf(maxWidth, paddingLeft + paddingRight + lineWidth)
        setMeasuredDimension(
            resolveSize(maxWidth, widthMeasureSpec),
            resolveSize(totalHeight, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val availableWidth = (right - left - paddingLeft - paddingRight).coerceAtLeast(0)
        var x = paddingLeft
        var y = paddingTop
        var lineHeight = 0

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue

            val lp = child.layoutParams as MarginLayoutParams
            val childWidth = child.measuredWidth + lp.leftMargin + lp.rightMargin
            val childHeight = child.measuredHeight + lp.topMargin + lp.bottomMargin

            if (x > paddingLeft && x - paddingLeft + childWidth > availableWidth) {
                x = paddingLeft
                y += lineHeight
                lineHeight = 0
            }

            val childLeft = x + lp.leftMargin
            val childTop = y + lp.topMargin
            child.layout(
                childLeft,
                childTop,
                childLeft + child.measuredWidth,
                childTop + child.measuredHeight
            )

            x += childWidth
            lineHeight = maxOf(lineHeight, childHeight)
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams {
        return MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    }

    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams {
        return MarginLayoutParams(context, attrs)
    }

    override fun generateLayoutParams(params: LayoutParams?): LayoutParams {
        return MarginLayoutParams(params)
    }

    override fun checkLayoutParams(params: LayoutParams?): Boolean {
        return params is MarginLayoutParams
    }
}
