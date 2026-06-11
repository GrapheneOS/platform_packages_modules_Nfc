/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.nfc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.app.KeyguardManager;
import android.platform.test.flag.junit.SetFlagsRule;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;

@RunWith(AndroidJUnit4.class)
public class NfcInjectorTest {

    @Rule
    public final SetFlagsRule mSetFlagsRule = new SetFlagsRule();

    private KeyguardManager mMockKeyguardManager;
    private NfcInjector mNfcInjector;
    private NfcInjector mOldInjector;

    @Before
    public void setUp() throws Exception {
        mMockKeyguardManager = mock(KeyguardManager.class);

        try {
            mOldInjector = NfcInjector.getInstance();
        } catch (IllegalStateException e) {
            mOldInjector = null;
        }
    }

    @After
    public void tearDown() {
        NfcInjector.setNfcInjector(mOldInjector);
    }

    private void createMockInjector() throws Exception {
        mNfcInjector = mock(NfcInjector.class);
        when(mNfcInjector.isDeviceLocked()).thenCallRealMethod();

        Field kgmField = NfcInjector.class.getDeclaredField("mKeyguardManager");
        kgmField.setAccessible(true);
        kgmField.set(mNfcInjector, mMockKeyguardManager);

        NfcInjector.setNfcInjector(mNfcInjector);
    }

    @Test
    public void testIsDeviceLocked_FlagsDisabled_Locked() throws Exception {
        mSetFlagsRule.disableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        when(mMockKeyguardManager.isKeyguardLocked()).thenReturn(true);

        assertTrue(mNfcInjector.isDeviceLocked());
    }

    @Test
    public void testIsDeviceLocked_FlagsDisabled_Unlocked() throws Exception {
        mSetFlagsRule.disableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        when(mMockKeyguardManager.isKeyguardLocked()).thenReturn(false);

        assertFalse(mNfcInjector.isDeviceLocked());
    }

    @Test
    public void testIsDeviceLocked_FlagsEnabled_DeviceLocked() throws Exception {
        mSetFlagsRule.enableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        // Case 1: isDeviceLocked() is true
        when(mMockKeyguardManager.isDeviceLocked()).thenReturn(true);

        assertTrue(mNfcInjector.isDeviceLocked());
    }

    @Test
    public void testIsDeviceLocked_FlagsEnabled_SwipeLock() throws Exception {
        mSetFlagsRule.enableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        // Case 2: Swipe lock (keyguard locked, not secure)
        when(mMockKeyguardManager.isDeviceLocked()).thenReturn(false);
        when(mMockKeyguardManager.isKeyguardLocked()).thenReturn(true);
        when(mMockKeyguardManager.isDeviceSecure()).thenReturn(false);

        assertTrue(mNfcInjector.isDeviceLocked());
    }

    @Test
    public void testIsDeviceLocked_FlagsEnabled_SimLock_NoDeviceLock() throws Exception {
        mSetFlagsRule.enableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        // Case 3: SIM lock, no device lock (keyguard locked, keyguard secure, device not secure)
        when(mMockKeyguardManager.isDeviceLocked()).thenReturn(false);
        when(mMockKeyguardManager.isKeyguardLocked()).thenReturn(true);
        when(mMockKeyguardManager.isKeyguardSecure()).thenReturn(true);
        when(mMockKeyguardManager.isDeviceSecure()).thenReturn(false);

        assertTrue(mNfcInjector.isDeviceLocked());
    }

    @Test
    public void testIsDeviceLocked_FlagsEnabled_TrustAgentUnlocked() throws Exception {
        mSetFlagsRule.enableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        // Case 4: Kept unlocked by Trust Agent (keyguard locked, keyguard secure, device secure,
        // but isDeviceLocked is false)
        when(mMockKeyguardManager.isDeviceLocked()).thenReturn(false);
        when(mMockKeyguardManager.isKeyguardLocked()).thenReturn(true);
        when(mMockKeyguardManager.isKeyguardSecure()).thenReturn(true);
        when(mMockKeyguardManager.isDeviceSecure()).thenReturn(true);

        assertFalse(mNfcInjector.isDeviceLocked());
    }

    @Test
    public void testIsDeviceLocked_FlagsEnabled_Unlocked() throws Exception {
        mSetFlagsRule.enableFlags(android.app.Flags.FLAG_DEVICE_UNLOCK_LISTENER);
        createMockInjector();
        doReturn(false).when(mNfcInjector).isInProvisionMode();

        // Case 5: Fully unlocked (keyguard not locked)
        when(mMockKeyguardManager.isKeyguardLocked()).thenReturn(false);

        assertFalse(mNfcInjector.isDeviceLocked());
    }
}
