/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.nfc.handover;

import static com.android.nfc.handover.BluetoothPeripheralHandover.ACTION_ALLOW_CONNECT;
import static com.android.nfc.handover.BluetoothPeripheralHandover.ACTION_CONNECT;
import static com.android.nfc.handover.BluetoothPeripheralHandover.ACTION_DENY_CONNECT;
import static com.android.nfc.handover.BluetoothPeripheralHandover.ACTION_DISCONNECT;
import static com.android.nfc.handover.BluetoothPeripheralHandover.ACTION_INIT;
import static com.android.nfc.handover.BluetoothPeripheralHandover.RESULT_CONNECTED;
import static com.android.nfc.handover.BluetoothPeripheralHandover.RESULT_DISCONNECTED;
import static com.android.nfc.handover.BluetoothPeripheralHandover.RESULT_PENDING;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_BONDING;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_COMPLETE;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_CONNECTING;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_DISCONNECTING;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_INIT;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_INIT_COMPLETE;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_WAITING_FOR_BOND_CONFIRMATION;
import static com.android.nfc.handover.BluetoothPeripheralHandover.STATE_WAITING_FOR_PROXIES;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothHidHost;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothUuid;
import android.bluetooth.OobData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.media.AudioManager;
import android.nfc.INfcOemExtensionCallback;
import android.os.ParcelUuid;
import android.os.RemoteException;
import android.platform.test.annotations.RequiresFlagsDisabled;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.platform.test.flag.junit.CheckFlagsRule;
import android.platform.test.flag.junit.DeviceFlagsValueProvider;
import android.provider.Settings;
import android.widget.Toast;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.nfc.DeviceConfigFacade;
import com.android.nfc.NfcInjector;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;

import java.util.Collections;

@RunWith(AndroidJUnit4.class)
public class BluetoothPeripheralHandoverTest {

    @Rule
    public final CheckFlagsRule mCheckFlagsRule = DeviceFlagsValueProvider.createCheckFlagsRule();

    @Mock BluetoothPeripheralHandover mMockBluetoothPeripheralHandover;
    @Mock private Context mMockContext;
    @Mock private BluetoothDevice mMockDevice;
    @Mock private BluetoothAdapter mMockBluetoothAdapter;
    @Mock private AudioManager mMockAudioManager;
    @Mock private ContentResolver mMockContentResolver;
    @Mock private BluetoothClass mMockBtClass;
    @Mock private BluetoothPeripheralHandover.Callback mMockCallback;
    @Mock private INfcOemExtensionCallback mMockOemCallback;
    @Mock private BluetoothHidHost mMockInput;
    @Mock private Toast mMockToast;
    @Mock private OobData mMockOobData;
    @Mock private Resources mMockResources;
    @Mock private BluetoothHeadset mMockHeadset;
    @Mock private Intent mMockIntent;
    @Mock private BluetoothA2dp mMockA2dp;
    @Mock private DeviceConfigFacade mDeviceConfigFacade;
    private MockitoSession mStaticMockSession;
    BluetoothPeripheralHandover mBluetoothPeripheralHandover;

    @Before
    public void setUp() {
        mStaticMockSession =
                ExtendedMockito.mockitoSession()
                        .mockStatic(Settings.Global.class)
                        .mockStatic(Toast.class)
                        .mockStatic(NfcInjector.class)
                        .mockStatic(DeviceConfigFacade.class)
                        .mockStatic(com.android.nfc.module.flags.Flags.class)
                        .strictness(Strictness.LENIENT)
                        .startMocking();
        MockitoAnnotations.initMocks(this);
        when(mMockContext.getSystemService(AudioManager.class)).thenReturn(mMockAudioManager);
        when(mMockContext.getContentResolver()).thenReturn(mMockContentResolver);
        when(mMockContext.getResources()).thenReturn(mMockResources);
        NfcInjector nfcInjector = mock(NfcInjector.class);
        when(NfcInjector.getInstance()).thenReturn(nfcInjector);
        when(DeviceConfigFacade.getInstance(any(), any())).thenReturn(mDeviceConfigFacade);
        when(Toast.makeText(any(), anyString(), anyInt())).thenReturn(mMockToast);
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_LE);
    }

    private BluetoothPeripheralHandover createBluetoothPerHandOvrInstance(int transport) {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            ParcelUuid[] testUuids = new ParcelUuid[] {};
                            boolean testHasHeadsetCapability = true;
                            boolean testHasA2dpCapability = true;

                            when(mMockBluetoothPeripheralHandover.hasHeadsetCapability(
                                            testUuids, mMockBtClass))
                                    .thenReturn(testHasHeadsetCapability);
                            when(mMockBluetoothPeripheralHandover.hasA2dpCapability(
                                            testUuids, mMockBtClass))
                                    .thenReturn(testHasA2dpCapability);
                            when(Settings.Global.getInt(
                                            mMockContentResolver,
                                            Settings.Global.DEVICE_PROVISIONED,
                                            0))
                                    .thenReturn(0);

                            mBluetoothPeripheralHandover =
                                    new BluetoothPeripheralHandover(
                                            mMockContext,
                                            mMockDevice,
                                            "Test Device",
                                            transport,
                                            mMockOobData,
                                            new ParcelUuid[] {},
                                            mMockBtClass,
                                            mMockCallback,
                                            mMockBluetoothAdapter,
                                            mMockOemCallback);
                            mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
                            mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
                            mBluetoothPeripheralHandover.mInput = mMockInput;
                        });
        return mBluetoothPeripheralHandover;
    }

    @After
    public void tearDown() {
        mStaticMockSession.finishMocking();
    }

    @Test
    public void testComplete() {
        mBluetoothPeripheralHandover.complete(true);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(true);
    }

    @Test
    public void testComplete_mA2dp() {
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.complete(true);

        assertNull(mBluetoothPeripheralHandover.mA2dp);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(true);
    }

    @Test
    public void testComplete_mInput() {
        mBluetoothPeripheralHandover.mInput = mMockInput;
        mBluetoothPeripheralHandover.complete(true);

        assertNull(mBluetoothPeripheralHandover.mInput);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(true);
    }

    @Test
    public void testComplete_mHeadset() {
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.complete(true);

        assertNull(mBluetoothPeripheralHandover.mHeadset);
    }

    @Test
    public void testNextStepConnect_STATE_INIT_COMPLETE() {
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDING);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(STATE_WAITING_FOR_BOND_CONFIRMATION, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_INIT_COMPLETE_TRANSPORT_LE() {
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDED);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(STATE_WAITING_FOR_BOND_CONFIRMATION, mBluetoothPeripheralHandover.mState);
        verify(mMockDevice).removeBond();
    }

    @Test
    public void testNextStepConnect_STATE_WAITING_FOR_BOND_CONFIRMATION() {
        mBluetoothPeripheralHandover.mState = STATE_WAITING_FOR_BOND_CONFIRMATION;
        mBluetoothPeripheralHandover.mRetryCount = 1;
        mBluetoothPeripheralHandover.mOobData = null;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDING);
        when(mMockDevice.createBond(anyInt())).thenReturn(true);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(STATE_BONDING, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_BONDING_RETRY_CONNECT_WAIT_TIME_MS() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        mBluetoothPeripheralHandover.mIsHeadsetAvailable = true;
        mBluetoothPeripheralHandover.mIsA2dpAvailable = true;
        mBluetoothPeripheralHandover.mRetryCount = 1;
        when(mMockHeadset.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);
        when(mMockA2dp.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mHfpResult);
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mA2dpResult);
        assertEquals(STATE_CONNECTING, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_BONDING_mRetryCount_Zero() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        mBluetoothPeripheralHandover.mIsHeadsetAvailable = true;
        mBluetoothPeripheralHandover.mIsA2dpAvailable = true;
        mBluetoothPeripheralHandover.mRetryCount = 0;
        when(mMockHeadset.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);
        when(mMockA2dp.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mHfpResult);
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mA2dpResult);
        assertEquals(STATE_CONNECTING, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_BONDING_TRANSPORT_LE_STATE_CONNECTING() {
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mHidResult);
        assertEquals(STATE_CONNECTING, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_BONDING_TRANSPORT_LE_STATE_CONNECTED() {
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(RESULT_CONNECTED, mBluetoothPeripheralHandover.mHidResult);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(anyBoolean());
    }

    @Test
    public void testNextStepConnect_STATE_BONDING_notTRANSPORT_LE_HeadsetNotAvailable() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        mBluetoothPeripheralHandover.mIsHeadsetAvailable = false;
        mBluetoothPeripheralHandover.mIsA2dpAvailable = false;
        when(mMockHeadset.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);
        when(mMockA2dp.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTING);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mHfpResult);
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mA2dpResult);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_BONDING_notTRANSPORT_LE_STATE_CONNECTED() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        when(mMockHeadset.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        when(mMockA2dp.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(RESULT_CONNECTED, mBluetoothPeripheralHandover.mHfpResult);
        assertEquals(RESULT_CONNECTED, mBluetoothPeripheralHandover.mA2dpResult);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepConnect_STATE_CONNECTING_TRANSPORT_LE_RESULT_DISCONNECTED() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        mBluetoothPeripheralHandover.mHidResult = RESULT_DISCONNECTED;
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepConnect();
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(anyBoolean());
    }

    @Test
    public void testHasA2dpCapability_withUuidsContainingA2dpSink() {
        ParcelUuid[] uuids = new ParcelUuid[] {BluetoothUuid.A2DP_SINK};
        boolean result = mBluetoothPeripheralHandover.hasA2dpCapability(uuids, null);
        assertTrue(result);
    }

    @Test
    public void testHasA2dpCapability_withUuidsContainingAdvAudioDist() {
        ParcelUuid[] uuids = new ParcelUuid[] {BluetoothUuid.ADV_AUDIO_DIST};

        boolean result = mBluetoothPeripheralHandover.hasA2dpCapability(uuids, null);
        assertTrue(result);
    }

    @Test
    public void testHasA2dpCapability_withBluetoothClassMatchingA2dp() {
        BluetoothClass mMockBtClass = mock(BluetoothClass.class);
        when(mMockBtClass.doesClassMatch(BluetoothClass.PROFILE_A2DP)).thenReturn(true);

        boolean result = mBluetoothPeripheralHandover.hasA2dpCapability(null, mMockBtClass);
        assertTrue(result);
    }

    @Test
    public void testHasA2dpCapability_withNoUuidsAndNonMatchingBluetoothClass() {
        BluetoothClass mMockBtClass = mock(BluetoothClass.class);
        when(mMockBtClass.doesClassMatch(BluetoothClass.PROFILE_A2DP)).thenReturn(false);

        boolean result = mBluetoothPeripheralHandover.hasA2dpCapability(null, mMockBtClass);
        assertFalse(result);
    }

    @Test
    public void testHasHeadsetCapability_withUuidsContainingHfp() {
        ParcelUuid[] uuids = new ParcelUuid[] {BluetoothUuid.HFP};

        boolean result = mBluetoothPeripheralHandover.hasHeadsetCapability(uuids, null);
        assertTrue(result);
    }

    @Test
    public void testHasHeadsetCapability_withUuidsContainingHsp() {
        ParcelUuid[] uuids = new ParcelUuid[] {BluetoothUuid.HSP};

        boolean result = mBluetoothPeripheralHandover.hasHeadsetCapability(uuids, null);
        assertTrue(result);
    }

    @Test
    public void testHasHeadsetCapability_withNoMatchingUuids() {
        ParcelUuid[] uuids =
                new ParcelUuid[] {
                    ParcelUuid.fromString("0000110D-0000-1000-8000-00805F9B34FB")
                }; // Some other UUID

        boolean result = mBluetoothPeripheralHandover.hasHeadsetCapability(uuids, null);
        assertFalse(result);
    }

    @Test
    public void testHasHeadsetCapability_withBluetoothClassMatchingHeadset() {
        BluetoothClass mMockBtClass = mock(BluetoothClass.class);
        when(mMockBtClass.doesClassMatch(BluetoothClass.PROFILE_HEADSET)).thenReturn(true);

        boolean result = mBluetoothPeripheralHandover.hasHeadsetCapability(null, mMockBtClass);
        assertTrue(result);
    }

    @Test
    public void testHasHeadsetCapability_withNoUuidsAndNonMatchingBluetoothClass() {
        BluetoothClass mMockBtClass = mock(BluetoothClass.class);
        when(mMockBtClass.doesClassMatch(BluetoothClass.PROFILE_HEADSET)).thenReturn(false);

        boolean result = mBluetoothPeripheralHandover.hasHeadsetCapability(null, mMockBtClass);
        assertFalse(result);
    }

    @Test
    public void testGetProfileProxys_withTransportLE_success() {
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HID_HOST)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HEADSET)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.A2DP)))
                .thenReturn(true);

        boolean result = mBluetoothPeripheralHandover.getProfileProxys();
        assertTrue(result);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HID_HOST);
    }

    @Test
    public void testGetProfileProxys_withTransportLE_failure() {
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HID_HOST)))
                .thenReturn(false);

        boolean result = mBluetoothPeripheralHandover.getProfileProxys();
        assertFalse(result);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HID_HOST);
    }

    @Test
    public void testGetProfileProxys_withClassicTransport_success() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HID_HOST)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HEADSET)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.A2DP)))
                .thenReturn(true);

        boolean result = mBluetoothPeripheralHandover.getProfileProxys();
        assertTrue(result);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HID_HOST);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HEADSET);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.A2DP);
    }

    @Test
    public void testGetProfileProxys_withClassicTransport_failureInHeadset() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HID_HOST)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HEADSET)))
                .thenReturn(false);

        boolean result = mBluetoothPeripheralHandover.getProfileProxys();
        assertFalse(result);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HID_HOST);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HEADSET);
        verify(mMockBluetoothAdapter, never())
                .getProfileProxy(mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.A2DP);
    }

    @Test
    public void testGetProfileProxys_withClassicTransport_failureInA2dp() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HID_HOST)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.HEADSET)))
                .thenReturn(true);
        when(mMockBluetoothAdapter.getProfileProxy(
                        eq(mMockContext),
                        eq(mBluetoothPeripheralHandover),
                        eq(BluetoothProfile.A2DP)))
                .thenReturn(false);
        boolean result = mBluetoothPeripheralHandover.getProfileProxys();

        assertFalse(result);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HID_HOST);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(
                        mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.HEADSET);
        verify(mMockBluetoothAdapter)
                .getProfileProxy(mMockContext, mBluetoothPeripheralHandover, BluetoothProfile.A2DP);
    }

    @Test
    public void testNextStep_NextStepInit() {
        mBluetoothPeripheralHandover.mAction = ACTION_INIT;
        mBluetoothPeripheralHandover.mA2dp = null;
        mBluetoothPeripheralHandover.mState = STATE_INIT;

        mBluetoothPeripheralHandover.nextStep();
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStep_ACTION_CONNECT() {
        mBluetoothPeripheralHandover.mAction = ACTION_CONNECT;
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDING);

        mBluetoothPeripheralHandover.nextStep();
        assertEquals(STATE_WAITING_FOR_BOND_CONFIRMATION, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStep_NextStepDisconnect() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mAction = ACTION_DISCONNECT;
        mBluetoothPeripheralHandover.mState = STATE_DISCONNECTING;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        mBluetoothPeripheralHandover.mHidResult = RESULT_CONNECTED;
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);

        mBluetoothPeripheralHandover.nextStep();
        assertEquals(STATE_DISCONNECTING, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testHandleIntent_ACTION_PAIRING_REQUEST() {
        when(mMockIntent.getAction()).thenReturn(BluetoothDevice.ACTION_PAIRING_REQUEST);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);

        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        verify(mMockDevice).setPairingConfirmation(true);
        assertTrue(mBluetoothPeripheralHandover.mShouldAbortBroadcast);
    }

    @Test
    public void testHandleIntent_ACTION_ALLOW_CONNECT() {
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDING);
        when(mMockIntent.getAction()).thenReturn(ACTION_ALLOW_CONNECT);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(STATE_WAITING_FOR_BOND_CONFIRMATION, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testHandleIntent_ACTION_DENY_CONNECT() {
        when(mMockIntent.getAction()).thenReturn(ACTION_DENY_CONNECT);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(false);
    }

    @Test
    public void testHandleIntentHidHostStateChangedToBluetoothConnected() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        when(mMockIntent.getAction()).thenReturn(BluetoothHidHost.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(RESULT_CONNECTED, mBluetoothPeripheralHandover.mHidResult);
    }

    @Test
    public void testHandleIntentHidHostStateChangedToBluetoothDisconnected() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        when(mMockIntent.getAction()).thenReturn(BluetoothHidHost.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mHidResult);
    }

    @Test
    public void testHandleIntent_A2dpACTION_CONNECTION_STATE_CHANGED_BLUETOOTH_STATE_CONNECTED() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        when(mMockIntent.getAction()).thenReturn(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(RESULT_CONNECTED, mBluetoothPeripheralHandover.mA2dpResult);
    }

    // STATE_DISCONNECTED
    @Test
    public void testHandleIntentA2dpStateChangedToBluetoothDisconnected() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        when(mMockIntent.getAction()).thenReturn(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mA2dpResult);
    }

    @Test
    public void testHandleIntentHeadsetStateChangedToBluetoothConnected() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        when(mMockIntent.getAction()).thenReturn(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(RESULT_CONNECTED, mBluetoothPeripheralHandover.mHfpResult);
    }

    @Test
    public void testHandleIntentHeadsetStateChangedToBluetoothDisconnected() {
        mBluetoothPeripheralHandover.mState = STATE_CONNECTING;
        when(mMockIntent.getAction()).thenReturn(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mHfpResult);
    }

    @Test
    public void testHandleIntent_BluetoothDevice_ACTION_BOND_STATE_CHANGED_STATE_BONDING() {
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        when(mMockIntent.getAction()).thenReturn(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.BOND_BONDED);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(0, mBluetoothPeripheralHandover.mRetryCount);
    }

    @Test
    public void testHandleBondStateChangedToBondingAndBondNone() {
        mBluetoothPeripheralHandover.mState = STATE_BONDING;
        when(mMockIntent.getAction()).thenReturn(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        when(mMockIntent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class))
                .thenReturn(mMockDevice);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.PAIRING_VARIANT_CONSENT);
        when(mMockIntent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR))
                .thenReturn(BluetoothDevice.BOND_NONE);

        mBluetoothPeripheralHandover.handleIntent(mMockIntent);
        assertEquals(0, mBluetoothPeripheralHandover.mRetryCount);
    }

    @Test
    public void testNextStepInit_STATE_WAITING_FOR_PROXIES_ACTION_DISCONNECT() {
        mBluetoothPeripheralHandover.mState = STATE_WAITING_FOR_PROXIES;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDING);
        when(mMockA2dp.getConnectionPolicy(mMockDevice))
                .thenReturn(BluetoothProfile.CONNECTION_POLICY_ALLOWED);

        mBluetoothPeripheralHandover.nextStepInit();
        assertEquals(ACTION_CONNECT, mBluetoothPeripheralHandover.mAction);
    }

    @Test
    public void testNextStepInit_STATE_WAITING_FOR_PROXIES_BlDeviceNonTRANSPORT_LE_COMPLETE() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mState = STATE_WAITING_FOR_PROXIES;
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.mInput = mMockInput;

        when(mMockHeadset.getConnectionPolicy(mMockDevice))
                .thenReturn(BluetoothProfile.CONNECTION_POLICY_FORBIDDEN);
        when(mMockA2dp.getConnectionPolicy(mMockDevice))
                .thenReturn(BluetoothProfile.CONNECTION_POLICY_FORBIDDEN);

        mBluetoothPeripheralHandover.nextStepInit();
        assertNull(mBluetoothPeripheralHandover.mA2dp);
        assertNull(mBluetoothPeripheralHandover.mHeadset);
        assertNull(mBluetoothPeripheralHandover.mInput);
        verify(mMockCallback).onBluetoothPeripheralHandoverComplete(false);
    }

    @Test
    public void
            testNextStepInit_STATE_WAITING_FOR_PROXIES_BlDeviceNonTRANSPORT_LE_ACTION_CONNECT() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mState = STATE_WAITING_FOR_PROXIES;
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockHeadset.getConnectionPolicy(mMockDevice))
                .thenReturn(BluetoothProfile.CONNECTION_POLICY_FORBIDDEN);
        when(mMockA2dp.getConnectionPolicy(mMockDevice))
                .thenReturn(BluetoothProfile.CONNECTION_POLICY_ALLOWED);

        mBluetoothPeripheralHandover.nextStepInit();
        assertEquals(ACTION_CONNECT, mBluetoothPeripheralHandover.mAction);
    }

    @Test
    public void testNextStepInitWaitingForProxiesTransportLeDisconnect() {
        mBluetoothPeripheralHandover.mState = STATE_WAITING_FOR_PROXIES;
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockInput.getConnectedDevices()).thenReturn(Collections.singletonList(mMockDevice));
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepInit();
        assertEquals(ACTION_DISCONNECT, mBluetoothPeripheralHandover.mAction);
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mHidResult);
        verify(mMockDevice).disconnect();
    }

    @Test
    public void testNextStepInit_STATE_WAITING_FOR_PROXIES_BlDeviceTRANSPORT_LE_ACTION_CONNECT() {
        mBluetoothPeripheralHandover.mState = STATE_WAITING_FOR_PROXIES;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockDevice.getBondState()).thenReturn(BluetoothDevice.BOND_BONDING);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);
        when(mMockA2dp.getConnectionPolicy(mMockDevice))
                .thenReturn(BluetoothProfile.CONNECTION_POLICY_ALLOWED);

        mBluetoothPeripheralHandover.nextStepInit();
        assertEquals(ACTION_CONNECT, mBluetoothPeripheralHandover.mAction);
        assertEquals(STATE_WAITING_FOR_BOND_CONFIRMATION, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testHasStarted() {
        mBluetoothPeripheralHandover.mState = STATE_INIT;

        assertFalse(mBluetoothPeripheralHandover.hasStarted());
    }

    @Test
    public void testStartBonding_STATE_BONDING() {
        mBluetoothPeripheralHandover.mOobData = mMockOobData;
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);
        when(mMockDevice.createBondOutOfBand(
                        mBluetoothPeripheralHandover.mTransport, null, mMockOobData))
                .thenReturn(false);

        mBluetoothPeripheralHandover.startBonding();
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testStartBonding_STATE_BONDING_oobDataNull() {
        mBluetoothPeripheralHandover.mOobData = null;
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);
        when(mMockDevice.createBond(mBluetoothPeripheralHandover.mTransport)).thenReturn(false);

        mBluetoothPeripheralHandover.startBonding();
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepDisconnect_STATE_INIT_COMPLETE_TRANSPORT_LE_STATE_CONNECTED() {
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepDisconnect();
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mHidResult);
    }

    @Test
    public void testNextStepDisconnect_STATE_INIT_COMPLETE_TRANSPORT_LE_STATE_DISCONNECTED() {
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        mBluetoothPeripheralHandover.mInput = mMockInput;
        when(mMockInput.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepDisconnect();
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mHidResult);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepDisconnect_STATE_INIT_COMPLETE_Not_TRANSPORT_LE_STATE_CONNECTED() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        when(mMockHeadset.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(mMockA2dp.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_CONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepDisconnect();
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mA2dpResult);
        assertEquals(RESULT_PENDING, mBluetoothPeripheralHandover.mHfpResult);
        assertEquals(STATE_DISCONNECTING, mBluetoothPeripheralHandover.mState);
    }

    @Test
    public void testNextStepDisconnect_STATE_INIT_COMPLETE_Not_TRANSPORT_LE_STATE_DISCONNECTED() {
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);
        mBluetoothPeripheralHandover.mState = STATE_INIT_COMPLETE;
        mBluetoothPeripheralHandover.mHeadset = mMockHeadset;
        mBluetoothPeripheralHandover.mA2dp = mMockA2dp;
        when(mMockHeadset.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);
        when(mMockA2dp.getConnectionState(mMockDevice))
                .thenReturn(BluetoothProfile.STATE_DISCONNECTED);
        when(Toast.makeText(mMockContext, eq(any()), anyInt())).thenReturn(mMockToast);

        mBluetoothPeripheralHandover.nextStepDisconnect();
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mA2dpResult);
        assertEquals(RESULT_DISCONNECTED, mBluetoothPeripheralHandover.mHfpResult);
        assertEquals(STATE_COMPLETE, mBluetoothPeripheralHandover.mState);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testRequestPairConfirmation_triggerOemCallback() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);

        mBluetoothPeripheralHandover.requestPairConfirmation();

        verify(mMockOemCallback).onLaunchConfirmConnectActivity(any(Intent.class));
        verify(mMockContext, never()).startActivity(any());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testRequestPairConfirmation_oemCallbackThrows_fallback() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);

        doThrow(new RemoteException()).when(mMockOemCallback).onLaunchConfirmConnectActivity(any());

        mBluetoothPeripheralHandover.requestPairConfirmation();

        verify(mMockOemCallback).onLaunchConfirmConnectActivity(any(Intent.class));
        verify(mMockContext).startActivity(any(Intent.class));
    }

    @Test
    @RequiresFlagsDisabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testRequestPairConfirmation_flagDisabled_fallback() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(false);
        mBluetoothPeripheralHandover =
                createBluetoothPerHandOvrInstance(BluetoothDevice.TRANSPORT_AUTO);

        mBluetoothPeripheralHandover.requestPairConfirmation();

        verify(mMockOemCallback, never()).onLaunchConfirmConnectActivity(any());
        verify(mMockContext).startActivity(any(Intent.class));
    }
}
