/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.nfc.cardemulation;

import static org.junit.Assert.assertNotNull;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.Resources;
import android.nfc.cardemulation.ApduServiceInfo;
import android.os.UserHandle;
import android.os.test.TestLooper;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.platform.test.flag.junit.CheckFlagsRule;
import android.platform.test.flag.junit.DeviceFlagsValueProvider;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.nfc.DeviceConfigFacade;
import com.android.nfc.NfcInjector;
import com.android.nfc.NfcStatsLog;
import com.android.nfc.cardemulation.RegisteredAidCache.AidResolveInfo;
import com.android.nfc.flags.Flags;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;

import java.util.ArrayList;

@RunWith(AndroidJUnit4.class)
public final class NfcAidConflictOccurredTest {

    private static final String TAG = NfcAidConflictOccurredTest.class.getSimpleName();
    private static final int APDU_SERVICE_UID = 12345;
    private MockitoSession mStaticMockSession;
    private HostEmulationManager mHostEmulation;
    private HostEmulationManager.NfcAidRoutingListener mMockNfcAidRoutingListener;

    private Resources mMockResources;

    @Rule
    public final CheckFlagsRule mCheckFlagsRule = DeviceFlagsValueProvider.createCheckFlagsRule();

    private final TestLooper mTestLooper = new TestLooper();

    @Before
    public void setUp() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mStaticMockSession =
                ExtendedMockito.mockitoSession()
                        .mockStatic(NfcStatsLog.class)
                        .mockStatic(NfcInjector.class)
                        .strictness(Strictness.LENIENT)
                        .startMocking();
        RegisteredAidCache mockAidCache = Mockito.mock(RegisteredAidCache.class);
        ApduServiceInfo apduServiceInfo = Mockito.mock(ApduServiceInfo.class);
        AidResolveInfo aidResolveInfo = mockAidCache.new AidResolveInfo();
        NfcInjector mockNfcInjector = Mockito.mock(NfcInjector.class);

        mMockResources = Mockito.mock(Resources.class);

        // no defaultService and no activeService
        aidResolveInfo.services = new ArrayList<ApduServiceInfo>();
        aidResolveInfo.services.add(apduServiceInfo);
        when(apduServiceInfo.getUid()).thenReturn(APDU_SERVICE_UID);
        when(mockAidCache.resolveAid(anyString())).thenReturn(aidResolveInfo);
        when(NfcInjector.getInstance()).thenReturn(Mockito.mock(NfcInjector.class));
        when(mockNfcInjector.getDeviceConfigFacade())
                .thenReturn(Mockito.mock(DeviceConfigFacade.class));

        Context mockContext =
                new ContextWrapper(context) {
                    @Override
                    public void startActivityAsUser(Intent intent, UserHandle user) {
                        Log.i(TAG, "[Mock] startActivityAsUser");
                    }

                    @Override
                    public void sendBroadcastAsUser(Intent intent, UserHandle user) {
                        Log.i(TAG, "[Mock] sendBroadcastAsUser");
                    }

                    @Override
                    public Resources getResources() {
                        return mMockResources;
                    }
                };

        when(mMockResources.getBoolean(anyInt())).thenReturn(false);

        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () ->
                                mHostEmulation =
                                        new HostEmulationManager(
                                                mockContext,
                                                mTestLooper.getLooper(),
                                                mockAidCache,
                                                mockNfcInjector));
        assertNotNull(mHostEmulation);

        if (android.nfc.Flags.nfcEventListener()) {
            mMockNfcAidRoutingListener =
                    Mockito.mock(HostEmulationManager.NfcAidRoutingListener.class);
            mHostEmulation.setAidRoutingListener(mMockNfcAidRoutingListener);
        }
        mHostEmulation.onHostEmulationActivated();
    }

    @After
    public void tearDown() {
        mHostEmulation.onHostEmulationDeactivated();
        mStaticMockSession.finishMocking();
    }

    @Test
    public void testHCEOther() {
        byte[] aidBytes =
                new byte[] {
                    0x00,
                    (byte) 0xA4,
                    0x04,
                    0x00, // command
                    0x08, // data length
                    (byte) 0xA0,
                    0x00,
                    0x00,
                    0x00,
                    0x03,
                    0x00,
                    0x00,
                    0x00, // card manager AID
                    0x00 // trailer
                };
        mHostEmulation.onHostEmulationData(aidBytes);
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_AID_CONFLICT_OCCURRED,
                                "A000000003000000",
                                new int[] {APDU_SERVICE_UID}));
    }

    @Test
    @RequiresFlagsEnabled(android.nfc.Flags.FLAG_NFC_EVENT_LISTENER)
    public void testHCEOther_eventListener() {
        byte[] aidBytes =
                new byte[] {
                    0x00,
                    (byte) 0xA4,
                    0x04,
                    0x00, // command
                    0x08, // data length
                    (byte) 0xA0,
                    0x00,
                    0x00,
                    0x00,
                    0x03,
                    0x00,
                    0x00,
                    0x00, // card manager AID
                    0x00 // trailer
                };
        mHostEmulation.onHostEmulationData(aidBytes);
        verify(mMockNfcAidRoutingListener).onAidConflict("A000000003000000");
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_TEST_FLAG)
    public void testHCEOtherWithTestFlagEnabled() {
        byte[] aidBytes =
                new byte[] {
                    0x00,
                    (byte) 0xA4,
                    0x04,
                    0x00, // command
                    0x08, // data length
                    (byte) 0xA0,
                    0x00,
                    0x00,
                    0x00,
                    0x03,
                    0x00,
                    0x00,
                    0x00, // card manager AID
                    0x00 // trailer
                };
        mHostEmulation.onHostEmulationData(aidBytes);
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_AID_CONFLICT_OCCURRED,
                                "A000000003000000",
                                new int[] {APDU_SERVICE_UID}));
    }
}
