package io.manyu.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceUnlockModeTest {
    @Test fun existingLocksUseDeviceCredentialOnAndroid8And9EvenWithoutAnAppPin() {
        for (sdk in 26..28) {
            assertEquals(DeviceUnlockMode.Credential, deviceUnlockMode(sdk, secure = true))
        }
    }

    @Test fun modernDevicesCanRetryWithTheLockScreenAfterBiometricFailure() {
        for (sdk in listOf(29, 30, 36)) {
            assertEquals(DeviceUnlockMode.Biometric, deviceUnlockMode(sdk, secure = true))
            assertEquals(DeviceUnlockMode.Credential, deviceUnlockMode(sdk, secure = true, biometricFailed = true))
        }
    }

    @Test fun devicesWithoutSecureLockNeverOfferAnUnverifiedCredential() {
        for (sdk in listOf(26, 29, 36)) {
            assertEquals(DeviceUnlockMode.Unavailable, deviceUnlockMode(sdk, secure = false))
        }
    }
}
