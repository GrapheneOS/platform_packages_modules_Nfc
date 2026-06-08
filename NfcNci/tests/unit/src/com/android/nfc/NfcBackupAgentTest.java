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

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;

import com.android.dx.mockito.inline.extended.ExtendedMockito;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;

public class NfcBackupAgentTest {

    private MockitoSession mStaticMockSession;

    @Mock private NfcAdapter mNfcAdapter;
    @Mock private SharedPreferences mSharedPreferences;
    @Mock private DeviceConfigFacade mDeviceConfigFacade;
    @Mock private NfcInjector mNfcInjector;

    @Captor private ArgumentCaptor<BroadcastReceiver> mReceiverCaptor;
    @Captor private ArgumentCaptor<IntentFilter> mFilterCaptor;

    private NfcBackupAgent mNfcBackupAgent;

    @Before
    public void setUp() {
        mStaticMockSession = ExtendedMockito.mockitoSession()
                .mockStatic(NfcAdapter.class)
                .mockStatic(NfcInjector.class)
                .strictness(Strictness.LENIENT)
                .startMocking();

        MockitoAnnotations.initMocks(this);

        // Mock NfcInjector.getInstance()
        when(NfcInjector.getInstance()).thenReturn(mNfcInjector);
        when(mNfcInjector.getDeviceConfigFacade()).thenReturn(mDeviceConfigFacade);

        // Mock NfcAdapter.getDefaultAdapter()
        when(NfcAdapter.getDefaultAdapter(any(Context.class))).thenReturn(mNfcAdapter);

        // Default behavior for SharedPreferences: return the default value passed to getBoolean
        when(mSharedPreferences.getBoolean(anyString(), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(1));

        // Create a spy of the agent to mock Context methods
        mNfcBackupAgent = spy(new NfcBackupAgent());
        doReturn(mSharedPreferences).when(mNfcBackupAgent)
                .getSharedPreferences(anyString(), anyInt());
        doNothing().when(mNfcBackupAgent).unregisterReceiver(any(BroadcastReceiver.class));
    }

    @After
    public void tearDown() {
        if (mStaticMockSession != null) {
            mStaticMockSession.finishMocking();
        }
    }

    @Test
    public void testOnRestoreFinished_NfcEnabled_SecureNfcEnabled() {
        // Setup: NFC is enabled, Secure NFC supported, restored state is true (enabled)
        when(mNfcAdapter.isEnabled()).thenReturn(true);
        when(mNfcAdapter.isSecureNfcSupported()).thenReturn(true);
        when(mSharedPreferences.getBoolean(contains(NfcService.PREF_SECURE_NFC_ON), anyBoolean()))
                .thenReturn(true);

        mNfcBackupAgent.onRestoreFinished();

        // Verify: enableSecureNfc(true) called immediately, no receiver registered
        verify(mNfcAdapter).enableSecureNfc(true);
        verify(mNfcBackupAgent, never()).registerReceiver(any(), any());
    }

    @Test
    public void testOnRestoreFinished_NfcEnabled_SecureNfcDisabled() {
        // Setup: NFC is enabled, Secure NFC supported, restored state is false (disabled)
        when(mNfcAdapter.isEnabled()).thenReturn(true);
        when(mNfcAdapter.isSecureNfcSupported()).thenReturn(true);
        when(mSharedPreferences.getBoolean(contains(NfcService.PREF_SECURE_NFC_ON), anyBoolean()))
                .thenReturn(false);

        mNfcBackupAgent.onRestoreFinished();

        // Verify: enableSecureNfc(false) called immediately
        verify(mNfcAdapter).enableSecureNfc(false);
        verify(mNfcBackupAgent, never()).registerReceiver(any(), any());
    }

    @Test
    public void testOnRestoreFinished_NfcDisabled_NfcExpectedOn_SecureNfcEnabled() {
        // Setup: NFC is disabled, but expected to be turned on. Secure NFC restored to true.
        when(mNfcAdapter.isEnabled()).thenReturn(false);
        when(mNfcAdapter.isSecureNfcSupported()).thenReturn(true);
        // PREF_NFC_ON is true (NFC expected to turn on)
        when(mSharedPreferences.getBoolean(eq(NfcService.PREF_NFC_ON), anyBoolean()))
                .thenReturn(true);
        when(mSharedPreferences.getBoolean(contains(NfcService.PREF_SECURE_NFC_ON), anyBoolean()))
                .thenReturn(true);

        // Mock registerReceiver on spy
        doReturn(null).when(mNfcBackupAgent).registerReceiver(
                mReceiverCaptor.capture(), mFilterCaptor.capture());

        mNfcBackupAgent.onRestoreFinished();

        // Verify: immediate enableSecureNfc NOT called with true
        verify(mNfcAdapter, never()).enableSecureNfc(true);

        // Verify: BroadcastReceiver registered for ACTION_ADAPTER_STATE_CHANGED
        verify(mNfcBackupAgent).registerReceiver(any(), any());
        IntentFilter filter = mFilterCaptor.getValue();
        assertTrue(filter.hasAction(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED));

        // Trigger the receiver with STATE_ON
        BroadcastReceiver receiver = mReceiverCaptor.getValue();
        Intent intent = new Intent(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED);
        intent.putExtra(NfcAdapter.EXTRA_ADAPTER_STATE, NfcAdapter.STATE_ON);
        receiver.onReceive(mNfcBackupAgent, intent);

        // Verify: Secure NFC enabled after STATE_ON
        verify(mNfcAdapter).enableSecureNfc(true);
        verify(mNfcBackupAgent).unregisterReceiver(receiver);
    }

    @Test
    public void testOnRestoreFinished_NfcDisabled_NfcExpectedOn_SecureNfcEnabled_StateOff() {
        // Setup: NFC is disabled, but expected to be turned on. Secure NFC restored to true.
        when(mNfcAdapter.isEnabled()).thenReturn(false);
        when(mNfcAdapter.isSecureNfcSupported()).thenReturn(true);
        when(mSharedPreferences.getBoolean(eq(NfcService.PREF_NFC_ON), anyBoolean()))
                .thenReturn(true);
        when(mSharedPreferences.getBoolean(contains(NfcService.PREF_SECURE_NFC_ON), anyBoolean()))
                .thenReturn(true);

        doReturn(null).when(mNfcBackupAgent).registerReceiver(
                mReceiverCaptor.capture(), mFilterCaptor.capture());

        mNfcBackupAgent.onRestoreFinished();

        // Trigger the receiver with STATE_OFF
        BroadcastReceiver receiver = mReceiverCaptor.getValue();
        Intent intent = new Intent(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED);
        intent.putExtra(NfcAdapter.EXTRA_ADAPTER_STATE, NfcAdapter.STATE_OFF);
        receiver.onReceive(mNfcBackupAgent, intent);

        // Verify: Secure NFC disabled, receiver unregistered
        verify(mNfcAdapter).enableSecureNfc(false);
        verify(mNfcBackupAgent).unregisterReceiver(receiver);
    }

    @Test
    public void testOnRestoreFinished_NfcDisabled_NfcExpectedOff() {
        // Setup: NFC is disabled, and expected to stay off. Secure NFC restored to true.
        when(mNfcAdapter.isEnabled()).thenReturn(false);
        when(mNfcAdapter.isSecureNfcSupported()).thenReturn(true);
        // PREF_NFC_ON is false
        when(mSharedPreferences.getBoolean(eq(NfcService.PREF_NFC_ON), anyBoolean()))
                .thenReturn(false);
        when(mSharedPreferences.getBoolean(contains(NfcService.PREF_SECURE_NFC_ON), anyBoolean()))
                .thenReturn(true);

        mNfcBackupAgent.onRestoreFinished();

        // Verify: enableSecureNfc(false) called immediately, no receiver registered
        verify(mNfcAdapter).enableSecureNfc(false);
        verify(mNfcBackupAgent, never()).registerReceiver(any(), any());
    }
}
