package dev.remotepad.layout

import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Pad

/**
 * Starting points for new layouts. Sideways layouts assume a ~2.15:1 area,
 * upright ones a ~1:2.15 area.
 */
object Templates {
    private const val ASPECT = 2.15f

    val all: List<Pair<String, () -> Layout>> = listOf(
        "Blank" to ::blank,
        "Xbox controller" to ::xbox,
        "Shooter (WASD + mouse)" to ::shooter,
        "Media & slides" to ::media,
        "Blank (vertical)" to ::blankVertical,
        "Vertical remote" to ::verticalRemote,
    )

    /** What a fresh install starts with. */
    fun defaults(): List<Layout> = listOf(shooter(), xbox(), media())

    fun blank() = Layout(name = "New layout")

    fun blankVertical() = Layout(name = "New vertical layout", portrait = true)

    /** Upright: touchpad on top, arrows and common keys below, like a TV remote. */
    fun verticalRemote(): Layout {
        val dpad = 0.56f // of the width
        return Layout(
            name = "Vertical remote",
            portrait = true,
            controls = listOf(
                Control(type = ControlType.Touchpad, x = 0.03f, y = 0.02f, w = 0.94f, h = 0.38f, label = "Mouse"),
                button("Left click", mouse(MouseButton.Left), 0.03f, 0.41f, 0.46f, 0.07f),
                button("Right click", mouse(MouseButton.Right), 0.51f, 0.41f, 0.46f, 0.07f),
                Control(
                    type = ControlType.DPad, dpad = DPadMode.Arrows,
                    x = 0.5f - dpad / 2, y = 0.50f, w = dpad, h = dpad / ASPECT,
                ),
                button("Esc", keys(Keys.ESC), 0.02f, 0.51f, 0.19f, 0.08f, name = "Back"),
                button("Tab", keys(Keys.TAB), 0.02f, 0.61f, 0.19f, 0.08f),
                button("Enter", keys(Keys.ENTER), 0.79f, 0.51f, 0.19f, 0.08f, name = "Select"),
                button("Space", keys(Keys.SPACE), 0.79f, 0.61f, 0.19f, 0.08f, name = "Play / Pause"),
                button("Mute", keys(0x7F), 0.03f, 0.77f, 0.22f, 0.09f),
                button("Vol −", keys(0x81), 0.27f, 0.77f, 0.22f, 0.09f),
                button("Vol +", keys(0x80), 0.51f, 0.77f, 0.22f, 0.09f),
                button("⌨", ButtonAction.OpenKeyboard, 0.75f, 0.77f, 0.22f, 0.09f),
                button("Alt+Tab", keys(Keys.LEFT_ALT, Keys.TAB), 0.03f, 0.88f, 0.46f, 0.09f),
                button("Win", keys(Keys.LEFT_SUPER), 0.51f, 0.88f, 0.46f, 0.09f),
            ),
        )
    }

    private fun button(
        label: String,
        action: ButtonAction,
        x: Float, y: Float, w: Float, h: Float,
        round: Boolean = false,
        toggle: Boolean = false,
        name: String = "",
    ) = Control(type = ControlType.Button, x = x, y = y, w = w, h = h, label = label, action = action, round = round, toggle = toggle, name = name, vibration = Vibration.Off)

    /** A round button of diameter [size] (fraction of height) centered at ([cx], [cy]). */
    private fun roundButton(label: String, action: ButtonAction, cx: Float, cy: Float, size: Float): Control {
        val w = size / ASPECT
        return button(label, action, cx - w / 2, cy - size / 2, w, size, round = true)
    }

    private fun keys(vararg usages: Int) = ButtonAction.Keys(usages.toList())
    private fun pad(bit: Int) = ButtonAction.Pad(bit)
    private fun mouse(b: MouseButton) = ButtonAction.Mouse(b.wire)

    fun xbox(): Layout {
        val dpadSize = 0.34f
        val face = 0.17f
        val (cx, cy, dy) = Triple(0.85f, 0.34f, 0.14f)
        val dx = dy / ASPECT
        return Layout(
            name = "Xbox controller",
            controls = listOf(
                // Analog: slide outward to press harder.
                Control(type = ControlType.Trigger, leftTrigger = true, pull = PullDirection.Left, x = 0.02f, y = 0.03f, w = 0.12f, h = 0.12f),
                button("LB", pad(Pad.LB), 0.15f, 0.03f, 0.12f, 0.12f),
                button("RB", pad(Pad.RB), 0.73f, 0.03f, 0.12f, 0.12f),
                Control(type = ControlType.Trigger, leftTrigger = false, pull = PullDirection.Right, x = 0.86f, y = 0.03f, w = 0.12f, h = 0.12f),
                button("Back", pad(Pad.BACK), 0.40f, 0.03f, 0.07f, 0.11f),
                roundButton("⊙", pad(Pad.GUIDE), 0.5f, 0.085f, 0.11f),
                button("Start", pad(Pad.START), 0.53f, 0.03f, 0.07f, 0.11f),
                Control(type = ControlType.Stick, stick = StickMode.LeftStick, x = 0.02f, y = 0.18f, w = 0.30f, h = 0.44f, label = "Left stick"),
                Control(
                    type = ControlType.DPad, dpad = DPadMode.Gamepad,
                    x = 0.16f - dpadSize / ASPECT / 2, y = 0.80f - dpadSize / 2, w = dpadSize / ASPECT, h = dpadSize,
                ),
                button("L3", pad(Pad.LEFT_STICK), 0.26f, 0.66f, 0.07f, 0.10f),
                roundButton("Y", pad(Pad.Y), cx, cy - dy, face),
                roundButton("A", pad(Pad.A), cx, cy + dy, face),
                roundButton("X", pad(Pad.X), cx - dx, cy, face),
                roundButton("B", pad(Pad.B), cx + dx, cy, face),
                button("R3", pad(Pad.RIGHT_STICK), 0.50f, 0.66f, 0.07f, 0.10f),
                Control(type = ControlType.Stick, stick = StickMode.RightStick, x = 0.58f, y = 0.58f, w = 0.30f, h = 0.40f, label = "Right stick"),
            ),
        )
    }

    fun shooter(): Layout {
        val top = listOf(
            Triple("Esc", Keys.ESC, "Menu"), Triple("Tab", Keys.TAB, "Scoreboard"),
            Triple("1", Keys.DIGIT_1, "Weapon 1"), Triple("2", Keys.DIGIT_1 + 1, "Weapon 2"),
            Triple("3", Keys.DIGIT_1 + 2, "Weapon 3"), Triple("Q", Keys.A + ('Q' - 'A'), "Ability"),
            Triple("E", Keys.A + ('E' - 'A'), "Use"), Triple("R", Keys.A + ('R' - 'A'), "Reload"),
            Triple("F", Keys.A + ('F' - 'A'), "Melee"), Triple("G", Keys.A + ('G' - 'A'), "Grenade"),
        ).mapIndexed { i, (label, usage, name) ->
            button(label, keys(usage), 0.02f + i * 0.085f, 0.02f, 0.075f, 0.12f, name = name)
        }
        return Layout(
            name = "Shooter (WASD + mouse)",
            controls = top + listOf(
                button("⌨", ButtonAction.OpenKeyboard, 0.87f, 0.02f, 0.11f, 0.12f),
                button("Sprint", keys(Keys.LEFT_SHIFT), 0.02f, 0.18f, 0.14f, 0.14f, name = "Sprint"),
                button("Crouch", keys(Keys.LEFT_CTRL), 0.18f, 0.18f, 0.14f, 0.14f, toggle = true, name = "Crouch"),
                Control(type = ControlType.Stick, stick = StickMode.Wasd, x = 0.02f, y = 0.36f, w = 0.32f, h = 0.62f, label = "Move (WASD)"),
                Control(type = ControlType.Touchpad, x = 0.40f, y = 0.18f, w = 0.58f, h = 0.50f, label = "Look (mouse)"),
                button("Jump", keys(Keys.SPACE), 0.40f, 0.72f, 0.17f, 0.26f, name = "Jump"),
                button("Aim", mouse(MouseButton.Right), 0.60f, 0.72f, 0.17f, 0.26f),
                button("Fire", mouse(MouseButton.Left), 0.80f, 0.72f, 0.18f, 0.26f),
            ),
        )
    }

    fun media(): Layout = Layout(
        name = "Media & slides",
        controls = listOf(
            button("◀ Prev", keys(Keys.LEFT), 0.02f, 0.05f, 0.22f, 0.60f),
            button("Next ▶", keys(Keys.RIGHT), 0.76f, 0.05f, 0.22f, 0.60f),
            button("Play / Pause", keys(Keys.SPACE), 0.27f, 0.05f, 0.46f, 0.28f),
            button("Start show (F5)", keys(Keys.f(5)), 0.27f, 0.37f, 0.22f, 0.28f),
            button("Esc", keys(Keys.ESC), 0.51f, 0.37f, 0.22f, 0.28f),
            button("Mute", keys(0x7F), 0.02f, 0.72f, 0.18f, 0.26f),
            button("Vol −", keys(0x81), 0.22f, 0.72f, 0.18f, 0.26f),
            button("Vol +", keys(0x80), 0.42f, 0.72f, 0.18f, 0.26f),
            Control(type = ControlType.Touchpad, x = 0.62f, y = 0.72f, w = 0.36f, h = 0.26f, label = "Mouse"),
        ),
    )
}
