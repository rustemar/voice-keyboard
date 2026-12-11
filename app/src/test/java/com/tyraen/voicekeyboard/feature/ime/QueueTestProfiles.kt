package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.EndpointProfiles

internal fun queueTestProfile(
    apiKey: String,
    id: String = EndpointProfile.DEFAULT_ID,
    endpoint: String = "https://test.invalid"
) = EndpointProfile(id, id, apiKey, endpoint, "test", AudioUploadFormat.AUTO)

internal fun queueTestProfiles(apiKey: String) =
    EndpointProfiles(listOf(queueTestProfile(apiKey)), EndpointProfile.DEFAULT_ID)
