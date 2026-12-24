// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import de.darksoon.radiowave.core.data.repository.AppSettingsState

/** Buttons next to play/pause while the radio is shown (notification, lock screen, car). */
@UnstableApi
internal object MediaButtons {
    const val ACTION_PREVIOUS = "de.darksoon.radiowave.auto.action.PREVIOUS"
    const val ACTION_NEXT = "de.darksoon.radiowave.auto.action.NEXT"

    val COMMAND_PREVIOUS = SessionCommand(ACTION_PREVIOUS, Bundle.EMPTY)
    val COMMAND_NEXT = SessionCommand(ACTION_NEXT, Bundle.EMPTY)

    /**
     * The notification's switches count on the phone only. [inCar] shows everything: without
     * "next" Android Auto would put the heart in its place.
     */
    fun radio(
        context: Context,
        settings: AppSettingsState,
        inCar: Boolean,
        heart: SongHeart?,
    ): List<CommandButton> = radio(
        context = context,
        showPrevious = inCar || settings.notificationShowPrevious,
        showNext = inCar || settings.notificationShowNext,
        heart = heart?.takeIf { inCar || settings.notificationShowSaveSong },
    )

    /**
     * [heart] always comes last and only in the overflow slot: it never takes the place of
     * previous, play or next and never appears in the notification's compact view.
     */
    fun radio(
        context: Context,
        showPrevious: Boolean,
        showNext: Boolean,
        heart: SongHeart?,
    ): List<CommandButton> = buildList {
        if (showPrevious) {
            add(
                CommandButton.Builder(CommandButton.ICON_PREVIOUS)
                    .setSessionCommand(COMMAND_PREVIOUS)
                    .setDisplayName(context.getString(R.string.auto_previous))
                    .setEnabled(true)
                    .setSlots(CommandButton.SLOT_BACK)
                    .build(),
            )
        }
        if (showNext) {
            add(
                CommandButton.Builder(CommandButton.ICON_NEXT)
                    .setSessionCommand(COMMAND_NEXT)
                    .setDisplayName(context.getString(R.string.auto_next))
                    .setEnabled(true)
                    .setSlots(CommandButton.SLOT_FORWARD)
                    .build(),
            )
        }
        if (heart != null) add(SongHeartButton.build(context, heart))
    }
}
