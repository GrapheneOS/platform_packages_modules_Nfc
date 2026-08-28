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

package com.android.nfc.cardemulation;

import static com.android.nfc.cardemulation.HostNfcFEmulationManager.STATE_IDLE;
import static com.android.nfc.cardemulation.HostNfcFEmulationManager.STATE_W4_SERVICE;
import static com.android.nfc.cardemulation.HostNfcFEmulationManager.STATE_XFER;

import static com.google.common.truth.Truth.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.nfc.cardemulation.HostNfcFService;
import android.nfc.cardemulation.NfcFServiceInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.UserHandle;
import android.util.proto.ProtoOutputStream;

import androidx.test.runner.AndroidJUnit4;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.io.PrintWriter;

@RunWith(AndroidJUnit4.class)
public class HostNfcFEmulationManagerTest {

    private HostNfcFEmulationManager mManager;

    @Mock private RegisteredT3tIdentifiersCache mMockIdentifiersCache;
    @Mock private Messenger mMockActiveService;
    @Mock private Context mMockContext;
    @Mock private IBinder mMockIBinder;
    @Mock private PrintWriter mMockPrintWriter;
    @Mock private ProtoOutputStream mMockProto;
    @Mock private NfcFServiceInfo mMockResolvedService;

    @Captor ArgumentCaptor<Message> mMsgCaptor;
    @Captor ArgumentCaptor<Intent> mIntentCaptor;
    @Captor ArgumentCaptor<UserHandle> mUserHandleCaptor;
    @Captor ArgumentCaptor<ServiceConnection> mServiceConnectionCaptor;
    @Captor ArgumentCaptor<Integer> mFlagsCaptor;

    private static final ComponentName TEST_SERVICE =
            new ComponentName(
                    "com.android.test.walletroleholder",
                    "com.android.test.walletroleholder.WalletRoleHolderApduService");
    private static final byte[] DATA = new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
    private static final int USER_ID = 2;

    @Before
    public void setUp() {
        MockitoAnnotations.initMocks(this);
        when(mMockIdentifiersCache.resolveNfcid2(anyString())).thenReturn(null);
        when(mMockActiveService.getBinder()).thenReturn(mMockIBinder);
        when(mMockIdentifiersCache.resolveNfcid2(anyString())).thenReturn(mMockResolvedService);
        when(mMockResolvedService.getUid()).thenReturn(USER_ID);
        doNothing().when(mMockPrintWriter).println(anyString());
        doNothing().when(mMockProto).write(anyLong(), anyString());
        doNothing().when(mMockProto).end(anyLong());
    }

    @Test
    public void testConstructor() {
        Looper.prepare();

        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        assertThat(mManager.mContext).isEqualTo(mMockContext);
        assertThat(mManager.mLock).isNotNull();
        assertThat(mManager.mEnabledFgServiceName).isNull();
        assertThat(mManager.mT3tIdentifiersCache).isEqualTo(mMockIdentifiersCache);
        assertThat(mManager.mState).isEqualTo(STATE_IDLE);
    }

    @Test
    public void testOnEnabledForegroundNfcFServiceChangedWithNonNullService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        mManager.onEnabledForegroundNfcFServiceChanged(USER_ID, TEST_SERVICE);

        assertThat(mManager.mEnabledFgServiceUserId).isEqualTo(USER_ID);
        assertThat(mManager.mEnabledFgServiceName).isEqualTo(TEST_SERVICE);
    }

    @Test
    public void testOnEnabledForegroundNfcFServiceChangedWithNullService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;
        mManager.mServiceBound = true;

        mManager.onEnabledForegroundNfcFServiceChanged(USER_ID, /* service= */ null);

        verify(mMockActiveService).send(any(Message.class));
        verify(mMockContext).unbindService(any(ServiceConnection.class));
        assertThat(mManager.mEnabledFgServiceUserId).isEqualTo(USER_ID);
        assertThat(mManager.mEnabledFgServiceName).isNull();
        assertThat(mManager.mServiceBound).isFalse();
        assertThat(mManager.mService).isNull();
        assertThat(mManager.mServiceName).isNull();
        assertThat(mManager.mServiceUserId).isEqualTo(-1);
    }

    @Test
    public void testOnHostEmulationDataWithNullDataAndNoActiveService_ReturnsEarly()
            throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = null;

        mManager.onHostEmulationData(/* data= */ null);

        assertThat(mManager.mState).isEqualTo(STATE_IDLE);
    }

    @Test
    public void testOnHostEmulationDataWithDisabledResolvedServiceFromActiveService_ReturnsEarly()
            throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceName = null;

        mManager.onHostEmulationData(/* data= */ null);

        assertThat(mManager.mState).isEqualTo(STATE_IDLE);
    }

    @Test
    public void testOnHostEmulationDataWithEnabledResolvedServiceFromCache_BindToService()
            throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceName = TEST_SERVICE;
        mManager.mServiceBound = true;
        mManager.mServiceName = TEST_SERVICE;
        mManager.mServiceUserId = 0;
        mManager.mService = mMockActiveService;

        mManager.onHostEmulationData(DATA);

        verify(mMockActiveService).send(any(Message.class));
        assertThat(mManager.mState).isEqualTo(STATE_XFER);
    }

    @Test
    public void testOnHostEmulationDataWithValidExistingService_BindToService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceUserId = USER_ID;
        mManager.mServiceBound = true;
        mManager.mServiceName = TEST_SERVICE;
        mManager.mServiceUserId = USER_ID;
        mManager.mService = mMockActiveService;

        mManager.onHostEmulationData(/* data= */ null);

        verify(mMockActiveService).send(any(Message.class));
        assertThat(mManager.mState).isEqualTo(STATE_XFER);
    }

    @Test
    public void testOnHostEmulationDataWithInvalidExistingService_WaitingForNewService()
            throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceName = TEST_SERVICE;

        mManager.onHostEmulationData(DATA);

        assertThat(mManager.mState).isEqualTo(STATE_W4_SERVICE);
        assertThat(mManager.mPendingPacket).isEqualTo(DATA);
    }

    @Test
    public void testOnHostEmulationDataWithUnresolvedNfcid2AndEnabledFgService() throws Exception {
        Looper.prepare();
        when(mMockIdentifiersCache.resolveNfcid2(anyString())).thenReturn(null);
        when(mMockIdentifiersCache.getEnabledForegroundServiceInfo())
                .thenReturn(mMockResolvedService);
        when(mMockResolvedService.getComponent()).thenReturn(TEST_SERVICE);

        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mEnabledFgServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceUserId = USER_ID;
        when(mMockContext.bindServiceAsUser(
                        any(Intent.class),
                        any(ServiceConnection.class),
                        anyInt(),
                        any(UserHandle.class)))
                .thenReturn(true);

        mManager.onHostEmulationData(DATA);

        assertThat(mManager.mState).isEqualTo(STATE_W4_SERVICE);
        assertThat(mManager.mPendingPacket).isEqualTo(DATA);
        verify(mMockIdentifiersCache).getEnabledForegroundServiceInfo();
    }

    @Test
    public void testOnHostEmulationDataWithXFERState_SendRegularPacketData() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceName = TEST_SERVICE;
        mManager.mState = STATE_XFER;
        mManager.mActiveService = mMockActiveService;

        mManager.onHostEmulationData(DATA);

        verify(mMockActiveService).send(any(Message.class));
    }

    @Test
    public void testOnHostEmulationDataWithW4ServiceState_DoNothing() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveServiceName = TEST_SERVICE;
        mManager.mEnabledFgServiceName = TEST_SERVICE;
        mManager.mState = STATE_W4_SERVICE;

        mManager.onHostEmulationData(DATA);

        assertThat(mManager.mState).isEqualTo(STATE_W4_SERVICE);
    }

    @Test
    public void testOnHostEmulationDeactivated() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;

        mManager.onHostEmulationDeactivated();

        verify(mMockActiveService).send(any(Message.class));
        assertThat(mManager.mActiveService).isNull();
        assertThat(mManager.mActiveServiceName).isNull();
        assertThat(mManager.mState).isEqualTo(STATE_IDLE);
    }

    @Test
    public void testOnNfcDisabled() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;

        mManager.onNfcDisabled();

        verify(mMockActiveService).send(any(Message.class));
        assertThat(mManager.mEnabledFgServiceName).isNull();
        assertThat(mManager.mActiveService).isNull();
        assertThat(mManager.mActiveServiceName).isNull();
        assertThat(mManager.mState).isEqualTo(STATE_IDLE);
    }

    @Test
    public void testOnUserSwitched() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;

        mManager.onUserSwitched();

        verify(mMockActiveService).send(any(Message.class));
        assertThat(mManager.mEnabledFgServiceName).isNull();
        assertThat(mManager.mActiveService).isNull();
        assertThat(mManager.mActiveServiceName).isNull();
        assertThat(mManager.mState).isEqualTo(STATE_IDLE);
    }

    @Test
    public void testSendDataToServiceLockedWithNewService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        mManager.sendDataToServiceLocked(mMockActiveService, DATA);

        verify(mMockActiveService).send(mMsgCaptor.capture());
        Message msg = mMsgCaptor.getValue();
        assertThat(msg.getTarget()).isNull();
        assertThat(msg.what).isEqualTo(HostNfcFService.MSG_COMMAND_PACKET);
        assertThat(msg.getData().getByteArray("data")).isEqualTo(DATA);
    }

    @Test
    public void testSendDataToServiceLockedWithExistingService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;

        mManager.sendDataToServiceLocked(mMockActiveService, DATA);

        verify(mMockActiveService).send(mMsgCaptor.capture());
        Message msg = mMsgCaptor.getValue();
        assertThat(msg.getTarget()).isNull();
        assertThat(msg.what).isEqualTo(HostNfcFService.MSG_COMMAND_PACKET);
        assertThat(msg.getData().getByteArray("data")).isEqualTo(DATA);
    }

    @Test
    public void testDeactivateToActiveServiceLockedWithNullActiveService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        mManager.sendDeactivateToActiveServiceLocked(HostNfcFService.DEACTIVATION_LINK_LOSS);

        verify(mMockActiveService, times(0)).send(any(Message.class));
    }

    @Test
    public void testDeactivateToActiveServiceLockedWithNonNullActiveService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;

        mManager.sendDeactivateToActiveServiceLocked(HostNfcFService.DEACTIVATION_LINK_LOSS);

        verify(mMockActiveService).send(mMsgCaptor.capture());
        Message msg = mMsgCaptor.getValue();
        assertThat(msg.getTarget()).isNull();
        assertThat(msg.what).isEqualTo(HostNfcFService.MSG_DEACTIVATED);
        assertThat(msg.arg1).isEqualTo(HostNfcFService.DEACTIVATION_LINK_LOSS);
    }

    @Test
    public void testBindServiceWithNewService_SuccessfullyBindsToService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        when(mMockContext.bindServiceAsUser(
                        any(Intent.class),
                        any(ServiceConnection.class),
                        anyInt(),
                        any(UserHandle.class)))
                .thenReturn(true);

        Messenger result = mManager.bindServiceIfNeededLocked(USER_ID, TEST_SERVICE);

        verify(mMockContext)
                .bindServiceAsUser(
                        mIntentCaptor.capture(),
                        mServiceConnectionCaptor.capture(),
                        mFlagsCaptor.capture(),
                        mUserHandleCaptor.capture());
        Intent bindIntent = mIntentCaptor.getValue();
        assertThat(bindIntent.getAction()).isEqualTo(HostNfcFService.SERVICE_INTERFACE);
        assertThat(bindIntent.getComponent()).isEqualTo(TEST_SERVICE);
        assertThat(mServiceConnectionCaptor.getValue()).isNotNull();
        assertThat(mFlagsCaptor.getValue()).isEqualTo(Context.BIND_AUTO_CREATE);
        assertThat(mUserHandleCaptor.getValue()).isEqualTo(UserHandle.of(USER_ID));
        assertThat(mManager.mServiceUserId).isEqualTo(USER_ID);
        assertThat(result).isNull();
    }

    @Test
    public void testBindServiceWithNewService_FailsToBindToService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        when(mMockContext.bindServiceAsUser(
                        any(Intent.class),
                        any(ServiceConnection.class),
                        anyInt(),
                        any(UserHandle.class)))
                .thenReturn(false);

        Messenger result = mManager.bindServiceIfNeededLocked(USER_ID, TEST_SERVICE);

        assertThat(mManager.mServiceUserId).isEqualTo(0);
        assertThat(result).isNull();
    }

    @Test
    public void testBindServiceWithExistingService_ServiceAlreadyBound() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mService = mMockActiveService;
        mManager.mServiceBound = true;
        mManager.mServiceName = TEST_SERVICE;
        mManager.mServiceUserId = USER_ID;

        Messenger result = mManager.bindServiceIfNeededLocked(USER_ID, TEST_SERVICE);

        assertThat(result).isEqualTo(mMockActiveService);
    }

    @Test
    public void testUnbindService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mServiceBound = true;

        mManager.unbindServiceIfNeededLocked();

        verify(mMockContext).unbindService(any(ServiceConnection.class));
        assertThat(mManager.mServiceBound).isFalse();
        assertThat(mManager.mService).isNull();
        assertThat(mManager.mServiceName).isNull();
        assertThat(mManager.mServiceUserId).isEqualTo(-1);
    }

    @Test
    public void testFindNfcid2WithNullData() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        String result = mManager.findNfcid2(/* data= */ null);

        assertThat(result).isNull();
    }

    @Test
    public void testFindNfcid2WithNonNullData() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        String result = mManager.findNfcid2(DATA);

        assertThat(result).isEqualTo("0203040506070809");
    }

    @Test
    public void testServiceConnectionOnConnected() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mPendingPacket = DATA;
        mManager.bindServiceIfNeededLocked(USER_ID, TEST_SERVICE);
        verify(mMockContext)
                .bindServiceAsUser(
                        any(Intent.class),
                        mServiceConnectionCaptor.capture(),
                        anyInt(),
                        any(UserHandle.class));
        ServiceConnection connection = mServiceConnectionCaptor.getValue();

        connection.onServiceConnected(TEST_SERVICE, mMockIBinder);

        assertThat(mManager.mService).isNotNull();
        assertThat(mManager.mServiceBound).isTrue();
        assertThat(mManager.mServiceName).isEqualTo(TEST_SERVICE);
        assertThat(mManager.mState).isEqualTo(STATE_XFER);
        assertThat(mManager.mPendingPacket).isNull();
    }

    @Test
    public void testServiceConnectionOnDisconnected() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.bindServiceIfNeededLocked(USER_ID, TEST_SERVICE);
        verify(mMockContext)
                .bindServiceAsUser(
                        any(Intent.class),
                        mServiceConnectionCaptor.capture(),
                        anyInt(),
                        any(UserHandle.class));
        ServiceConnection connection = mServiceConnectionCaptor.getValue();

        connection.onServiceDisconnected(TEST_SERVICE);

        assertThat(mManager.mService).isNull();
        assertThat(mManager.mServiceBound).isFalse();
        assertThat(mManager.mServiceName).isNull();
    }

    @Test
    public void testMessageHandler() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mActiveService = mMockActiveService;
        Message msg = new Message();
        msg.replyTo = mMockActiveService;
        msg.what = HostNfcFService.MSG_RESPONSE_PACKET;
        Bundle dataBundle = new Bundle();
        dataBundle.putByteArray("data", new byte[] {});
        msg.setData(dataBundle);
        HostNfcFEmulationManager.MessageHandler messageHandler = mManager.new MessageHandler();

        messageHandler.handleMessage(msg);
    }

    @Test
    public void testBytesToString() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        String result = mManager.bytesToString(DATA, /* offset= */ 0, DATA.length);

        assertThat(result).isEqualTo("000102030405060708090A0B");
    }

    @Test
    public void testDumpWithBoundService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mServiceBound = true;

        mManager.dump(/* fd= */ null, mMockPrintWriter, /* args= */ null);

        verify(mMockPrintWriter, times(2)).println(anyString());
    }

    @Test
    public void testDumpWithoutBoundService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        mManager.dump(/* fd= */ null, mMockPrintWriter, /* args= */ null);

        verify(mMockPrintWriter).println(anyString());
    }

    @Test
    public void testDumpDebugWithBoundService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);
        mManager.mServiceBound = true;
        mManager.mServiceName = TEST_SERVICE;

        mManager.dumpDebug(mMockProto);

        verify(mMockProto, times(2)).write(anyLong(), anyString());
        verify(mMockProto, times(1)).end(anyLong());
    }

    @Test
    public void testDumpDebugWithoutBoundService() throws Exception {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        mManager.dumpDebug(mMockProto);

        verify(mMockProto, times(0)).write(anyLong(), anyString());
        verify(mMockProto, times(0)).end(anyLong());
    }

    @Test
    public void testIsHostCardEmulationActivated() {
        Looper.prepare();
        mManager = new HostNfcFEmulationManager(mMockContext, mMockIdentifiersCache);

        assertThat(mManager.isHostCardEmulationActivated()).isFalse();

        mManager.mState = STATE_W4_SERVICE;
        assertThat(mManager.isHostCardEmulationActivated()).isTrue();

        mManager.mState = STATE_XFER;
        assertThat(mManager.isHostCardEmulationActivated()).isTrue();

        mManager.mState = STATE_IDLE;
        assertThat(mManager.isHostCardEmulationActivated()).isFalse();
    }
}
