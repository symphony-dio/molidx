package com.molidx.overlay

import androidx.compose.runtime.Stable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

private fun frames(count: Int) = count * 1000L / 30

/** 前五项也用于初代位图、露铃和导入皮肤；其余名称与小茉莉原生动作一一对应。 */
enum class PetMotion(
    val label: String,
    val holdMs: Long,
    val line: String = "",
    val sway: Float = 0f,
    val breath: Float = 0.06f,
    val sleepy: Boolean = false,
    val notes: Boolean = false,
    val blush: Boolean = false,
) {
    IDLE("待机", 0L),
    YAWN("打哈欠", 3400L, "哈啊…有点困了…", 0.6f, 0.02f, sleepy = true),
    RUB_EYES("揉眼睛", 3100L, "唔…眼睛痒痒的", 1.6f, 0.04f),
    HUMMING("哼歌", 5400L, "♪～ ♪～", 4.2f, 0.05f, notes = true),
    SHY("害羞遮脸", 3800L, "诶！被、被听到了…", 1.0f, 0.03f, blush = true),
    JUMP("开心小跳", frames(84)),
    OFFER("双手献花", frames(116)),
    WAVE("挥手", frames(105)),
    TILT("好奇歪头", frames(94)),
    LOOK("左右张望", frames(138)),
    SNIFF("低头闻花", frames(145)),
    SWAY("开心摇摆", frames(131)),
    PEEK("偷偷回眸", frames(125)),
    STARTLE("惊讶后仰", frames(80)),
    STUMBLE("拖动失衡", frames(90)),
    DOZE("打盹惊醒", frames(189)),
    FIX_FLOWER("整理头花", frames(134)),
}

/** 每轮只抽一次，跨轮也不连播同一动作。害羞和失衡只响应交互。 */
internal class JasmineRotation(private val random: Random = Random.Default) {
    private val motions = PetMotion.entries.filterNot {
        it == PetMotion.IDLE || it == PetMotion.SHY || it == PetMotion.STUMBLE
    }.toMutableList()
    private var index = 0

    init { motions.shuffle(random) }

    fun next(): PetMotion {
        if (index == motions.size) {
            val previous = motions.last()
            motions.shuffle(random)
            if (motions.first() == previous) java.util.Collections.swap(motions, 0, 1)
            index = 0
        }
        return motions[index++]
    }
}

@Stable
class PetIdleController {
    private val _motion = MutableStateFlow(PetMotion.IDLE)
    val motion: StateFlow<PetMotion> = _motion.asStateFlow()
    private val rotation = JasmineRotation()
    private var jasmine = false
    private var scope: CoroutineScope? = null
    private var job: Job? = null

    fun start(scope: CoroutineScope, jasmine: Boolean = false) {
        if (job?.isActive == true && this.jasmine == jasmine) return
        this.scope = scope
        this.jasmine = jasmine
        play(PetMotion.IDLE)
    }

    // Replace the pending timeout too: an interrupted clip must not end its successor.
    private fun play(first: PetMotion) {
        val owner = scope ?: return
        job?.cancel()
        _motion.value = first
        job = owner.launch {
            delay(first.holdMs)
            while (true) {
                _motion.value = PetMotion.IDLE
                delay(3200L + Random.nextLong(3200L))
                val next = if (jasmine) rotation.next() else when (Random.nextInt(10)) {
                    0, 1, 2 -> PetMotion.YAWN
                    3, 4, 5 -> PetMotion.RUB_EYES
                    else -> PetMotion.HUMMING
                }
                _motion.value = next
                delay(next.holdMs)
            }
        }
    }

    fun notice() {
        if (_motion.value == PetMotion.HUMMING) play(PetMotion.SHY)
    }

    fun stumble() {
        if (jasmine && _motion.value != PetMotion.STUMBLE) play(PetMotion.STUMBLE)
    }

    fun stop() {
        job?.cancel()
        job = null
        scope = null
        _motion.value = PetMotion.IDLE
    }
}
