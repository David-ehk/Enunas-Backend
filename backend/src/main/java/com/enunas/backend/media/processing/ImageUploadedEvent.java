package com.enunas.backend.media.processing;

import com.enunas.backend.media.storage.MediaPurpose;

public record ImageUploadedEvent(String key, MediaPurpose purpose) {}
