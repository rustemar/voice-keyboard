package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupStepTest {
    private val primary = EndpointProfile(
        "home", "Server", "", "https://home.test", "", AudioUploadFormat.AUTO, SpeechAuthMode.NONE
    )
    private val second = EndpointProfile("cloud", "Server", "key", "https://remote.test", "", AudioUploadFormat.AUTO)
    private val pending = second.copy(apiKey = "")

    @Test fun `a saved primary can start setup without a second profile`() {
        assertEquals(BackupStep.SAVE_PRIMARY, EndpointProfiles(listOf(pending), pending.id).backupStep())
        assertEquals(BackupStep.ADD_PROFILE, EndpointProfiles(listOf(primary), primary.id).backupStep())
    }

    @Test fun `a second profile can be completed from either side without creating a third`() {
        val profiles = EndpointProfiles(listOf(primary, pending), pending.id)
        assertEquals(BackupStep.SAVE_PRIMARY, profiles.backupStep())
        assertEquals(BackupStep.SET_UP_PROFILE, profiles.copy(activeId = primary.id).backupStep())
    }

    @Test fun `only configured alternatives are offered and switching direction never grants consent`() {
        val profiles = EndpointProfiles(listOf(primary, second, pending.copy(id = "third")), primary.id)
        assertEquals(BackupStep.CHOOSE_BACKUP, profiles.backupStep())
        assertEquals(listOf(second), profiles.backupChoices())
        val switched = profiles.withBackup(primary, second).copy(activeId = second.id)
        assertEquals(BackupStep.CHOOSE_BACKUP, switched.backupStep())
        assertEquals(listOf(switched.profiles.first()), switched.backupChoices())
        assertNull(switched.backupFor(second.id))
        assertEquals(second, switched.backupFor(primary.id))
    }

    @Test fun aFailedCheckIsNotAnAvailableBackupAndDoesNotEraseConsent() {
        val profiles = EndpointProfiles(listOf(primary, second), primary.id).withBackup(primary, second)
        assertEquals(BackupStep.SAVE_PRIMARY, profiles.backupStep { it == primary.id })
        assertEquals(BackupStep.SET_UP_PROFILE, profiles.backupStep { it == second.id })
        assertEquals(emptyList<EndpointProfile>(), profiles.backupChoices { it == second.id })
        assertNull(profiles.checkedBackup { it == primary.id })
        assertNull(profiles.checkedBackup { it == second.id })
        assertEquals(second, profiles.checkedBackup { false })
    }
}
