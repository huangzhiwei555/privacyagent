package com.privacy.agent.cloud

/**
 * 云端Agent返回的动作指令
 * @param actionType 动作类型: tap/input/swipe/scroll/back/home/launch/finish/wait
 * @param targetCoords 点击/滑动的目标坐标 (x, y)
 * @param coordinateSpace 坐标空间: sent_image/normalized_1000/screen
 * @param inputText 需要输入的文本（仅input动作）
 * @param appName 需要启动的应用名（仅launch动作）
 * @param swipeDirection 滑动方向: up/down/left/right（仅swipe动作）
 * @param reasoning 模型的推理过程说明
 * @param parsedAction Open-AutoGLM answer/do(...)动作正文
 * @param isTaskComplete 任务是否已完成
 * @param rawResponse 原始响应文本
 * @param promptTokens 本次请求消耗的prompt token数
 * @param completionTokens 本次请求消耗的completion token数
 */
data class AgentResponse(
    val actionType: String,
    val targetCoords: Pair<Int, Int>? = null,
    val coordinateSpace: String = "sent_image",
    val inputText: String? = null,
    val appName: String? = null,
    val swipeDirection: String? = null,
    val reasoning: String? = null,
    val parsedAction: String = "",
    val isTaskComplete: Boolean = false,
    val rawResponse: String = "",
    val promptTokens: Int = 0,
    val completionTokens: Int = 0
)
