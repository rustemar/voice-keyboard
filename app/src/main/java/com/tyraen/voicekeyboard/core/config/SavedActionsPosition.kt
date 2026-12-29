package com.tyraen.voicekeyboard.core.config

/** An absent override follows the interface. Both values stored by older versions are physical sides. */
enum class SavedActionsPosition(val leftOverride: Boolean?) {
    AUTO(null), LEFT(true), RIGHT(false);

    companion object {
        fun fromOverride(left: Boolean?) = when (left) {
            null -> AUTO
            true -> LEFT
            false -> RIGHT
        }
    }
}
