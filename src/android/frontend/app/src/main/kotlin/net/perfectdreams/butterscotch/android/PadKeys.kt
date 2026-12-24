package net.perfectdreams.butterscotch.android

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.sqrt

/**
 * PortHub: a controller for games made for keyboard and mouse. The left stick holds the movement keys, the right
 * stick points the mouse, and buttons press keys or mouse buttons. The on-screen sticks and buttons come through
 * here too, so one layout serves both.
 *
 * @property move key codes for up, down, left and right
 * @property buttons a pad button counted from 0, as in layouts (0 is A) to a key code, or -1, -2 and -3 for the
 *   left, right and middle mouse button. Buttons that aren't named reach the game as pad buttons
 * @property reach how far from the middle of the picture the right stick points the mouse; 1 is the edge
 */
@Serializable
class PadKeys(val move: List<Int> = emptyList(), val buttons: Map<Int, Int> = emptyMap(), val reach: Float = 1f) {
    private val held = BooleanArray(4)
    private var aimX = 0f
    private var aimY = 0f

    fun button(button: Int, isDown: Boolean): Boolean {
        val target = buttons[button] ?: return false
        if (target < 0) ButterscotchNative.setMouseButtonState(-target, isDown) else key(target, isDown)
        return true
    }

    /** [point] gets where the mouse goes, both from 0 to 1 across the picture. */
    fun axis(axis: Int, value: Float, point: (Float, Float) -> Unit): Boolean {
        when (axis) {
            0 -> { hold(2, value < -THRESHOLD); hold(3, value > THRESHOLD) }
            1 -> { hold(0, value < -THRESHOLD); hold(1, value > THRESHOLD) }
            2, 3 -> {
                if (axis == 2) aimX = value else aimY = value
                // Let go, the mouse stays where it was
                if (sqrt(aimX * aimX + aimY * aimY) > AIM_DEADZONE)
                    point((0.5f + aimX * reach / 2).coerceIn(0f, 1f), (0.5f + aimY * reach / 2).coerceIn(0f, 1f))
            }
            else -> return false
        }
        return true
    }

    private fun hold(direction: Int, isDown: Boolean) {
        val key = move.getOrNull(direction) ?: return
        if (held[direction] == isDown) return
        held[direction] = isDown
        key(key, isDown)
    }

    private fun key(code: Int, isDown: Boolean) = if (isDown) ButterscotchNative.onKeyDown(code) else ButterscotchNative.onKeyUp(code)

    companion object {
        private const val THRESHOLD = 0.4f
        private const val AIM_DEADZONE = 0.3f
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): PadKeys? = text?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}
