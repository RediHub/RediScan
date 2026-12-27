package com.redisense.rediscan.sync.gdrive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSessionUriValidationTest {

    @Test
    fun acceptsHttpsGoogleApisHosts() {
        assertTrue(isValidDriveSessionUri("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=abc"))
        assertTrue(isValidDriveSessionUri("https://googleapis.com/upload/drive/v3/files"))
        assertTrue(isValidDriveSessionUri("https://SUB.GOOGLEAPIS.COM/path"))
    }

    @Test
    fun rejectsNonHttpsAndNonGoogleApisHosts() {
        assertFalse(isValidDriveSessionUri("http://www.googleapis.com/upload/drive/v3/files"))
        assertFalse(isValidDriveSessionUri("https://evil.example/upload"))
        assertFalse(isValidDriveSessionUri("https://notgoogleapis.com/upload"))
        assertFalse(isValidDriveSessionUri("https://www.googleapis.com.evil.example/upload"))
        assertFalse(isValidDriveSessionUri("file:///etc/passwd"))
        assertFalse(isValidDriveSessionUri(""))
        assertFalse(isValidDriveSessionUri("not a uri"))
    }
}
