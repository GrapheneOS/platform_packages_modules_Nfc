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
package com.android.nfc;

import static android.nfc.tech.Ndef.EXTRA_NDEF_MSG;

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.PendingIntent.CanceledException;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProtoEnums;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.verify.domain.DomainVerificationManager;
import android.content.pm.verify.domain.DomainVerificationUserState;
import android.content.res.Resources;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.nfc.INfcOemExtensionCallback;
import android.nfc.INfcUnlockHandler;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.IsoDep;
import android.nfc.tech.Ndef;
import android.nfc.tech.NfcA;
import android.nfc.tech.NfcB;
import android.nfc.tech.NfcBarcode;
import android.nfc.tech.TagTechnology;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.os.UserHandle;
import android.os.UserManager;
import android.os.test.TestLooper;
import android.platform.test.annotations.RequiresFlagsDisabled;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.platform.test.flag.junit.CheckFlagsRule;
import android.platform.test.flag.junit.DeviceFlagsValueProvider;
import android.util.proto.ProtoOutputStream;
import android.view.Display;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.nfc.handover.HandoverDataParser;
import com.android.nfc.handover.PeripheralHandoverService;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(AndroidJUnit4.class)
public final class NfcDispatcherTest {

    @Rule
    public final CheckFlagsRule mCheckFlagsRule = DeviceFlagsValueProvider.createCheckFlagsRule();

    private static final String TAG = NfcDispatcherTest.class.getSimpleName();
    private static final NdefMessage WEB_LINK_MESSAGE =
            new NdefMessage(NdefRecord.createUri("https://www.example.com"));
    @Mock private NfcInjector mNfcInjector;
    private MockitoSession mStaticMockSession;
    private NfcDispatcher mNfcDispatcher;
    TestLooper mLooper;

    @Mock private Context mMockContext;
    @Mock private Resources mResources;
    @Mock private PackageManager mPackageManager;
    @Mock private PackageManager mUserPackageManager;
    @Mock private PowerManager mPowerManager;
    @Mock KeyguardManager mKeyguardManager;
    @Mock DisplayManager mDisplayManager;
    @Mock UserManager mUserManager;
    @Mock BluetoothManager mBluetoothManager;
    @Mock BluetoothAdapter mBluetoothAdapter;
    @Mock ActivityManager mActivityManager;
    @Mock NfcAdapter mNfcAdapter;
    @Mock ForegroundUtils mForegroundUtils;
    @Mock AtomicBoolean mAtomicBoolean;
    @Mock DeviceConfigFacade mDeviceConfigFacade;
    @Mock NfcTagAllowNotification mNfcTagAllowNotification;
    @Mock NfcWeblinkNotification mNfcWeblinkNotification;

    @Before
    public void setUp() throws PackageManager.NameNotFoundException {
        mLooper = new TestLooper();
        mStaticMockSession =
                ExtendedMockito.mockitoSession()
                        .mockStatic(ActivityManager.class)
                        .mockStatic(NfcStatsLog.class)
                        .mockStatic(android.nfc.Flags.class)
                        .mockStatic(com.android.nfc.module.flags.Flags.class)
                        .mockStatic(com.android.nfc.module.nonexported.flags.Flags.class)
                        .mockStatic(NfcAdapter.class)
                        .mockStatic(Ndef.class)
                        .mockStatic(PendingIntent.class)
                        .mockStatic(ForegroundUtils.class)
                        .mockStatic(NfcWifiProtectedSetup.class)
                        .mockStatic(NfcInjector.class)
                        .strictness(Strictness.LENIENT)
                        .startMocking();

        MockitoAnnotations.initMocks(this);
        when(NfcInjector.getInstance()).thenReturn(mNfcInjector);

        when(mMockContext.getSystemService(PowerManager.class)).thenReturn(mPowerManager);
        when(mMockContext.getSystemService(KeyguardManager.class)).thenReturn(mKeyguardManager);
        when(mMockContext.getSystemService(DisplayManager.class)).thenReturn(mDisplayManager);
        Display display = mock(Display.class);
        when(display.getState()).thenReturn(Display.STATE_OFF);
        when(mDisplayManager.getDisplay(anyInt())).thenReturn(display);
        when(mDisplayManager.getDisplays()).thenReturn(new Display[] {display});
        when(mDisplayManager.getDisplays(any())).thenReturn(new Display[] {display});
        when(mMockContext.getSystemService(UserManager.class)).thenReturn(mUserManager);
        when(mMockContext.getSystemService(BluetoothManager.class)).thenReturn(mBluetoothManager);
        when(mBluetoothManager.getAdapter()).thenReturn(mBluetoothAdapter);
        when(mMockContext.getSystemService(ActivityManager.class)).thenReturn(mActivityManager);
        when(ForegroundUtils.getInstance(mActivityManager)).thenReturn(mForegroundUtils);
        when(mMockContext.createPackageContextAsUser(anyString(), anyInt(), any()))
                .thenReturn(mMockContext);
        when(mMockContext.createContextAsUser(any(), anyInt())).thenReturn(mMockContext);
        when(mMockContext.getPackageManager()).thenReturn(mPackageManager);
        when(mPackageManager.getApplicationLabel(any())).thenReturn("");
        when(mMockContext.getApplicationContext()).thenReturn(mMockContext);
        when(mResources.getBoolean(R.bool.tag_intent_app_pref_supported)).thenReturn(true);
        when(mMockContext.getResources()).thenReturn(mResources);
        when(NfcAdapter.getDefaultAdapter(mMockContext)).thenReturn(mNfcAdapter);
        when(mNfcInjector.createAtomicBoolean()).thenReturn(mAtomicBoolean);
        when(mNfcInjector.createNfcTagAllowNotification(any(), any(), anyBoolean()))
                .thenReturn(mNfcTagAllowNotification);
        when(mNfcInjector.createNfcWeblinkNotification(any(), any(), any()))
                .thenReturn(mNfcWeblinkNotification);
        NfcInjector.setNfcInjector(mNfcInjector);

        mNfcDispatcher =
                new NfcDispatcher(
                        mMockContext,
                        new HandoverDataParser(),
                        mNfcInjector,
                        true,
                        mDeviceConfigFacade);
        mLooper.dispatchAll();
    }

    @After
    public void tearDown() {
        NfcInjector.setNfcInjector(null);
        mStaticMockSession.finishMocking();
    }

    @Test
    public void testLogOthers() {
        Tag tag = Tag.createMockTag(null, new int[0], new Bundle[0], 0L);
        mNfcDispatcher.dispatchTag(tag);
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_TAG_OCCURRED,
                                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__PROVISION,
                                -1,
                                tag.getTechCodeList(),
                                BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                                ""));
    }

    @Test
    public void testSetForegroundDispatchForWifiConnect() {
        PendingIntent pendingIntent = mock(PendingIntent.class);
        mNfcDispatcher.setForegroundDispatch(
                pendingIntent, new IntentFilter[] {}, new String[][] {});
        Bundle bundle = mock(Bundle.class);
        when(bundle.getParcelable(EXTRA_NDEF_MSG, android.nfc.NdefMessage.class))
                .thenReturn(mock(NdefMessage.class));
        Tag tag = Tag.createMockTag(null, new int[] {1}, new Bundle[] {bundle}, 0L);
        Ndef ndef = mock(Ndef.class);
        when(Ndef.get(tag)).thenReturn(ndef);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(ndef.getCachedNdefMessage()).thenReturn(ndefMessage);
        NdefRecord ndefRecord = mock(NdefRecord.class);
        NdefRecord[] records = {ndefRecord};
        when(ndefMessage.getRecords()).thenReturn(records);
        when(NfcWifiProtectedSetup.tryNfcWifiSetup(eq(ndef), eq(mMockContext), any()))
                .thenReturn(true);
        mNfcDispatcher.dispatchTag(tag);
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_TAG_OCCURRED,
                                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__WIFI_CONNECT,
                                -1,
                                tag.getTechCodeList(),
                                BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                                ""));
    }

    @Test
    public void testPeripheralHandoverBTParing() {
        String btOobPayload = "00060E4C00520100000000000000000000000000000000000000000001";
        Bundle bundle = mock(Bundle.class);
        when(bundle.getParcelable(EXTRA_NDEF_MSG, android.nfc.NdefMessage.class))
                .thenReturn(mock(NdefMessage.class));
        Tag tag = Tag.createMockTag(null, new int[] {1}, new Bundle[] {bundle}, 0L);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = mock(NdefRecord.class);
        when(ndefRecord.getType())
                .thenReturn("application/vnd.bluetooth.ep.oob".getBytes(StandardCharsets.US_ASCII));
        when(ndefRecord.getTnf()).thenReturn(NdefRecord.TNF_MIME_MEDIA);
        when(ndefRecord.getPayload()).thenReturn(btOobPayload.getBytes(StandardCharsets.US_ASCII));
        NdefRecord[] records = {ndefRecord};
        when(ndefMessage.getRecords()).thenReturn(records);
        mNfcDispatcher.tryPeripheralHandover(ndefMessage, tag);
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_TAG_OCCURRED,
                                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__BT_PAIRING,
                                -1,
                                tag.getTechCodeList(),
                                BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                                ""));
    }

    @Test
    public void testCheckForAar() {
        NdefRecord ndefRecord = mock(NdefRecord.class);
        when(ndefRecord.getTnf()).thenReturn(NdefRecord.TNF_EXTERNAL_TYPE);
        when(ndefRecord.getType()).thenReturn(NdefRecord.RTD_ANDROID_APP);
        when(ndefRecord.getPayload()).thenReturn("test".getBytes(StandardCharsets.US_ASCII));
        String result = NfcDispatcher.checkForAar(ndefRecord);
        assertThat(result).isEqualTo("test");
    }

    @Test
    public void testCreateNfcResolverIntent() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        ResolveInfo activity = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        activityInfo.packageName = "com.android.nfc";
        activityInfo.name = "test";
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 0;
        activityInfo.applicationInfo = applicationInfo;
        activity.activityInfo = activityInfo;

        ResolveInfo activity2 = mock(ResolveInfo.class);
        ActivityInfo activityInfo2 = mock(ActivityInfo.class);
        activityInfo2.packageName = "com.android.nfc2";
        activityInfo2.name = "test2";
        ApplicationInfo applicationInfo2 = mock(ApplicationInfo.class);
        applicationInfo2.uid = 1;
        activityInfo2.applicationInfo = applicationInfo2;
        activity2.activityInfo = activityInfo2;

        List<ResolveInfo> activities = new ArrayList<>();
        activities.add(activity);
        activities.add(activity2);
        Map<String, Boolean> prefList = new HashMap<>();
        prefList.put("com.android.nfc", false);
        prefList.put("com.android.nfc2", true);
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(0)).thenReturn(prefList);
        Assert.assertNotNull(dispatchInfo.intent);
        dispatchInfo.intent.setAction(NfcAdapter.ACTION_TECH_DISCOVERED);
        when(android.nfc.Flags.enableNfcMainline()).thenReturn(true);
        dispatchInfo.checkPrefList(activities, 0);

        assertThat(dispatchInfo.rootIntent).isNotNull();
        assertThat(dispatchInfo.rootIntent.getAction()).isNotNull();
        assertThat(dispatchInfo.rootIntent.getAction())
                .isEqualTo(NfcAdapter.ACTION_SHOW_NFC_RESOLVER);
    }

    @Test
    public void testDecodeNfcBarcodeUri() {
        PendingIntent pendingIntent = mock(PendingIntent.class);
        IntentFilter[] intentFilters = {};
        String[][] techLists = {{"Ndef"}};
        mNfcDispatcher.setForegroundDispatch(pendingIntent, intentFilters, techLists);
        ArgumentCaptor<Integer> callingUid = ArgumentCaptor.forClass(Integer.class);
        verify(mForegroundUtils).registerUidToBackgroundCallback(any(), callingUid.capture());
        Tag tag = mock(Tag.class);
        Bundle bundle = new Bundle();
        bundle.putInt(NfcBarcode.EXTRA_BARCODE_TYPE, NfcBarcode.TYPE_KOVIO);
        when(tag.getTechExtras(TagTechnology.NFC_BARCODE)).thenReturn(bundle);
        when(tag.hasTech(TagTechnology.NFC_BARCODE)).thenReturn(true);
        when(tag.getId()).thenReturn(new byte[] {0x04, 0x01, 0x64, 0x0C});
        when(tag.getTechList()).thenReturn(new String[] {"Ndef"});
        mNfcDispatcher.dispatchTag(tag);
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_TAG_OCCURRED,
                                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__FOREGROUND_DISPATCH,
                                callingUid.getValue(),
                                tag.getTechCodeList(),
                                BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                                ""));
    }

    @Test
    public void testExtractAarPackages() {
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = mock(NdefRecord.class);
        when(ndefRecord.getTnf()).thenReturn(NdefRecord.TNF_EXTERNAL_TYPE);
        when(ndefRecord.getType()).thenReturn(NdefRecord.RTD_ANDROID_APP);
        when(ndefRecord.getPayload())
                .thenReturn("com.android.test".getBytes(StandardCharsets.US_ASCII));
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        List<String> aarPackages = NfcDispatcher.extractAarPackages(ndefMessage);
        assertThat(aarPackages).isNotNull();
        assertThat(aarPackages.size()).isGreaterThan(0);
        assertThat(aarPackages.get(0)).isEqualTo("com.android.test");
    }

    @Test
    public void testFinalize() throws Throwable {
        mNfcDispatcher.finalize();
        ArgumentCaptor<BroadcastReceiver> receiverArgumentCaptor =
                ArgumentCaptor.forClass(BroadcastReceiver.class);
        verify(mMockContext).unregisterReceiver(receiverArgumentCaptor.capture());
        BroadcastReceiver broadcastReceiver = receiverArgumentCaptor.getValue();
        assertThat(broadcastReceiver).isNotNull();
    }

    @Test
    public void testGetAppSearchIntent() {
        Intent intent = NfcDispatcher.getAppSearchIntent("com.android.test");
        assertThat(intent).isNotNull();
        assertThat(intent.getAction()).isEqualTo(Intent.ACTION_VIEW);
    }

    @Test
    public void testGetOemAppSearchIntent() throws RemoteException {
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);
        mNfcDispatcher.setOemExtension(nfcOemExtensionCallback);
        Intent intent = mNfcDispatcher.getOemAppSearchIntent("com.android.test");
        ArgumentCaptor<NfcCallbackResultReceiver> argumentCaptor =
                ArgumentCaptor.forClass(NfcCallbackResultReceiver.class);
        verify(nfcOemExtensionCallback).onGetOemAppSearchIntent(any(), argumentCaptor.capture());
        NfcCallbackResultReceiver nfcCallbackResultReceiver = argumentCaptor.getValue();
        assertThat(nfcCallbackResultReceiver).isNotNull();
    }

    @Test
    public void testIsComponentEnabled() throws PackageManager.NameNotFoundException {
        PackageManager packageManager = mock(PackageManager.class);
        ResolveInfo resolveInfo = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        activityInfo.packageName = "com.android.test";
        activityInfo.name = "test";
        resolveInfo.activityInfo = activityInfo;
        when(packageManager.getActivityInfo(any(), anyInt())).thenReturn(activityInfo);
        boolean result = NfcDispatcher.isComponentEnabled(packageManager, resolveInfo);
        assertThat(result).isTrue();
    }

    @Test
    public void testQueryNfcIntentActivitiesAsUser() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        UserHandle userHandle = mock(UserHandle.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(true);
        dispatchInfo.hasIntentReceiver();
        verify(mPackageManager).queryIntentActivitiesAsUser(any(), any(), any());
    }

    @Test
    public void testReceiveOemCallbackResult() throws RemoteException {
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);
        mNfcDispatcher.setOemExtension(nfcOemExtensionCallback);
        mNfcDispatcher.receiveOemCallbackResult(tag, ndefMessage);
        verify(nfcOemExtensionCallback).onNdefMessage(any(), any(), any());
    }

    @Test
    public void testDispatchTag_tryOemPackageCalledBeforePeripheralHandoverAndNdef()
            throws RemoteException {
        when(mPowerManager.isInteractive()).thenReturn(true);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(false);

        Tag tag = Tag.createMockTag(null, new int[] {1}, new Bundle[0], 0L);
        Ndef ndef = mock(Ndef.class);
        when(Ndef.get(tag)).thenReturn(ndef);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(ndef.getCachedNdefMessage()).thenReturn(ndefMessage);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);
        mNfcDispatcher.setOemExtension(nfcOemExtensionCallback);

        org.mockito.stubbing.Answer<Void> answer =
                invocation -> {
                    ResultReceiver receiver = invocation.getArgument(2);
                    receiver.send(1, null);
                    return null;
                };
        org.mockito.Mockito.doAnswer(answer)
                .when(nfcOemExtensionCallback)
                .onNdefMessage(any(), any(), any());

        int result = mNfcDispatcher.dispatchTag(tag);
        assertThat(result).isEqualTo(NfcDispatcher.DISPATCH_SUCCESS_OEM);
        verify(nfcOemExtensionCallback).onNdefMessage(eq(tag), eq(ndefMessage), any());
    }

    @Test
    public void testDispatchTag_tryOemPackage_whenScreenUnlocked_returnsDispatchUnlock()
            throws RemoteException {
        when(mPowerManager.isInteractive()).thenReturn(false);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        when(mNfcInjector.isDeviceLocked()).thenReturn(true);
        INfcUnlockHandler unlockHandler = mock(INfcUnlockHandler.class);
        when(unlockHandler.onUnlockAttempted(any())).thenReturn(true);
        IBinder binder = mock(IBinder.class);
        when(unlockHandler.asBinder()).thenReturn(binder);
        NfcUnlockManager.getInstance().addUnlockHandler(unlockHandler, 1);
        if (Looper.myLooper() == null) {
            Looper.prepare();
        }
        mNfcDispatcher =
                new NfcDispatcher(
                        mMockContext,
                        new HandoverDataParser(),
                        mNfcInjector,
                        false,
                        mDeviceConfigFacade);

        try {
            Tag tag = Tag.createMockTag(null, new int[] {1}, new Bundle[0], 0L);
            Ndef ndef = mock(Ndef.class);
            when(Ndef.get(tag)).thenReturn(ndef);
            NdefMessage ndefMessage = mock(NdefMessage.class);
            when(ndef.getCachedNdefMessage()).thenReturn(ndefMessage);
            NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
            when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

            INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);
            mNfcDispatcher.setOemExtension(nfcOemExtensionCallback);

            org.mockito.stubbing.Answer<Void> answer =
                    invocation -> {
                        ResultReceiver receiver = invocation.getArgument(2);
                        receiver.send(1, null);
                        return null;
                    };
            org.mockito.Mockito.doAnswer(answer)
                    .when(nfcOemExtensionCallback)
                    .onNdefMessage(any(), any(), any());

            int result = mNfcDispatcher.dispatchTag(tag);
            assertThat(result).isEqualTo(NfcDispatcher.DISPATCH_UNLOCK);
            verify(nfcOemExtensionCallback).onNdefMessage(eq(tag), eq(ndefMessage), any());
        } finally {
            NfcUnlockManager.getInstance().removeUnlockHandler(binder);
        }
    }

    @Test
    public void testTryNdef() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        UserHandle userHandle = mock(UserHandle.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        ResolveInfo ri = mock(ResolveInfo.class);
        when(mPackageManager.resolveActivity(any(), anyInt())).thenReturn(ri);
        mNfcDispatcher.tryNdef(dispatchInfo, ndefMessage);
        verify(mPackageManager).resolveActivity(any(), anyInt());
    }

    @Test
    public void testGetUri() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        String uri = dispatchInfo.getUri();
        assertThat(uri).isNotNull();
        assertThat(uri).isEqualTo("https://www.example.com");
    }

    @Test
    public void testIsWebIntent() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        boolean webIntent = dispatchInfo.isWebIntent();
        assertThat(webIntent).isTrue();
    }

    @Test
    public void testSetViewIntent() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        Intent intent = dispatchInfo.setViewIntent();
        assertThat(intent).isNotNull();
        assertThat(intent.getAction()).isEqualTo(Intent.ACTION_VIEW);
    }

    @Test
    public void testIsVerifiedAppLink_verifiedDomain_returnsTrue() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        when(mMockContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.example.app";
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = false;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        DomainVerificationUserState userState = mock(DomainVerificationUserState.class);
        when(userState.isLinkHandlingAllowed()).thenReturn(true);
        Map<String, Integer> hostMap = new HashMap<>();
        hostMap.put("www.example.com", DomainVerificationUserState.DOMAIN_STATE_VERIFIED);
        when(userState.getHostToStateMap()).thenReturn(hostMap);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(userState);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setViewIntent();

        assertThat(dispatchInfo.isVerifiedAppLink()).isTrue();
    }

    @Test
    public void testIsVerifiedAppLink_selectedDomain_returnsTrue() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        when(mMockContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.example.app";
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = false;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        DomainVerificationUserState userState = mock(DomainVerificationUserState.class);
        when(userState.isLinkHandlingAllowed()).thenReturn(true);
        Map<String, Integer> hostMap = new HashMap<>();
        hostMap.put("www.example.com", DomainVerificationUserState.DOMAIN_STATE_SELECTED);
        when(userState.getHostToStateMap()).thenReturn(hostMap);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(userState);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setViewIntent();

        assertThat(dispatchInfo.isVerifiedAppLink()).isTrue();
    }

    @Test
    public void testIsVerifiedAppLink_wildcardDomain_returnsTrue() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://sub.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        when(mMockContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.example.app";
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = false;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        DomainVerificationUserState userState = mock(DomainVerificationUserState.class);
        when(userState.isLinkHandlingAllowed()).thenReturn(true);
        Map<String, Integer> hostMap = new HashMap<>();
        hostMap.put("*.example.com", DomainVerificationUserState.DOMAIN_STATE_VERIFIED);
        when(userState.getHostToStateMap()).thenReturn(hostMap);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(userState);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setViewIntent();

        assertThat(dispatchInfo.isVerifiedAppLink()).isTrue();
    }

    @Test
    public void testIsVerifiedAppLink_unverifiedDomain_returnsFalse() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        when(mMockContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.example.app";
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = false;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        DomainVerificationUserState userState = mock(DomainVerificationUserState.class);
        when(userState.isLinkHandlingAllowed()).thenReturn(true);
        Map<String, Integer> hostMap = new HashMap<>();
        hostMap.put("www.example.com", DomainVerificationUserState.DOMAIN_STATE_NONE);
        when(userState.getHostToStateMap()).thenReturn(hostMap);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(userState);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setViewIntent();

        assertThat(dispatchInfo.isVerifiedAppLink()).isFalse();
    }

    @Test
    public void testIsVerifiedAppLink_linkHandlingDisabled_returnsFalse() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        when(mMockContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.example.app";
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = false;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        DomainVerificationUserState userState = mock(DomainVerificationUserState.class);
        when(userState.isLinkHandlingAllowed()).thenReturn(false);
        Map<String, Integer> hostMap = new HashMap<>();
        hostMap.put("www.example.com", DomainVerificationUserState.DOMAIN_STATE_VERIFIED);
        when(userState.getHostToStateMap()).thenReturn(hostMap);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(userState);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setViewIntent();

        assertThat(dispatchInfo.isVerifiedAppLink()).isFalse();
    }

    @Test
    public void testIsVerifiedAppLink_browserHandler_returnsFalse() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.android.chrome";
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = true;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setViewIntent();

        assertThat(dispatchInfo.isVerifiedAppLink()).isFalse();
    }

    @Test
    public void testTryNdef_withVerifiedAppLink_launchesActivityDirectly() throws Exception {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com/path");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});

        UserHandle userHandle = UserHandle.of(0);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        when(mUserManager.isQuietModeEnabled(userHandle)).thenReturn(false);

        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        when(mMockContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);

        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ai.exported = true;
        ai.packageName = "com.example.app";
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 10001;
        ai.applicationInfo = applicationInfo;
        ri.activityInfo = ai;
        ri.handleAllWebDataURI = false;

        List<ResolveInfo> activities = List.of(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(userHandle)))
                .thenReturn(activities);

        DomainVerificationUserState userState = mock(DomainVerificationUserState.class);
        when(userState.isLinkHandlingAllowed()).thenReturn(true);
        Map<String, Integer> hostMap = new HashMap<>();
        hostMap.put("www.example.com", DomainVerificationUserState.DOMAIN_STATE_VERIFIED);
        when(userState.getHostToStateMap()).thenReturn(hostMap);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(userState);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);

        boolean result = mNfcDispatcher.tryNdef(dispatchInfo, ndefMessage);
        assertThat(result).isTrue();
        verify(mMockContext).startActivityAsUser(any(Intent.class), eq(UserHandle.CURRENT));
        verify(mNfcInjector, never()).createNfcWeblinkNotification(any(), any(), any());
    }

    @Test
    public void testTryNdef_appLinkVerifiedOnlyInOtherProfile_browserRequiresConfirmation()
            throws Exception {
        ResolveInfo browser = createResolveInfo("com.example.browser", "Browser", 1010001);
        browser.handleAllWebDataURI = true;
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(browser), Map.of());
        addProfileWithVerifiedApp();

        assertThat(mNfcDispatcher.tryNdef(dispatch, WEB_LINK_MESSAGE)).isTrue();

        verify(mNfcWeblinkNotification).startNotification();
        verify(mMockContext, never()).startActivityAsUser(any(Intent.class), any());
    }

    @Test
    public void testTryNdef_verifiedAppIsMuted_browserOfOtherProfileRequiresConfirmation()
            throws Exception {
        ResolveInfo app = createResolveInfo("com.example.app", "LinkActivity", 1010001);
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(app), Map.of("com.example.app", false));
        setAppVerified(mMockContext.createContextAsUser(UserHandle.of(10), 0));
        ResolveInfo browser = createResolveInfo("com.example.browser", "Browser", 1110001);
        browser.handleAllWebDataURI = true;
        addProfile(browser);

        assertThat(mNfcDispatcher.tryNdef(dispatch, WEB_LINK_MESSAGE)).isTrue();

        verify(mNfcWeblinkNotification).startNotification();
        verify(mMockContext, never()).startActivityAsUser(any(Intent.class), any());
        // The confirmed link opens in the app, it isn't sent to the browser of the other profile.
        assertThat(
                        dispatch.rootIntent.getParcelableExtra(
                                NfcRootActivity.EXTRA_LAUNCH_INTENT_USER_HANDLE, UserHandle.class))
                .isEqualTo(UserHandle.of(10));
    }

    @Test
    public void testTryNdef_appLinkHandledOnlyByVerifiedAppOfOtherProfile_opensInThatProfile()
            throws Exception {
        NfcDispatcher.DispatchInfo dispatch = createWebLinkDispatch(List.of(), Map.of());
        addProfileWithVerifiedApp();

        assertThat(mNfcDispatcher.tryNdef(dispatch, WEB_LINK_MESSAGE)).isTrue();

        assertStartedInOtherProfile(dispatch, Intent.ACTION_VIEW);
        verify(mNfcWeblinkNotification, never()).startNotification();
    }

    private void assertStartedInOtherProfile(
            NfcDispatcher.DispatchInfo dispatch, String launchAction) {
        UserHandle profile = UserHandle.of(11);
        Intent rootIntent = dispatch.rootIntent;
        verify(mMockContext).startActivityAsUser(rootIntent, profile);
        assertThat(
                        rootIntent.getParcelableExtra(
                                NfcRootActivity.EXTRA_LAUNCH_INTENT_USER_HANDLE, UserHandle.class))
                .isEqualTo(profile);
        assertThat(
                        rootIntent
                                .getParcelableExtra(
                                        NfcRootActivity.EXTRA_LAUNCH_INTENT, Intent.class)
                                .getAction())
                .isEqualTo(launchAction);
    }

    private void addProfileWithVerifiedApp() throws Exception {
        setAppVerified(addProfile(createResolveInfo("com.example.app", "LinkActivity", 1110001)));
    }

    /** Adds profile 11 to user 10 and returns its context. */
    private Context addProfile(ResolveInfo linkHandler) {
        UserHandle profile = UserHandle.of(11);
        Context profileContext = mock(Context.class);
        when(mMockContext.createContextAsUser(eq(profile), anyInt())).thenReturn(profileContext);
        when(profileContext.getPackageManager()).thenReturn(mPackageManager);
        when(mUserManager.getEnabledProfiles()).thenReturn(List.of(UserHandle.of(10), profile));
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(profile)))
                .thenReturn(List.of(linkHandler));
        return profileContext;
    }

    /** Makes com.example.app verified for the host of WEB_LINK_MESSAGE. */
    private static void setAppVerified(Context userContext) throws Exception {
        DomainVerificationManager dvm = mock(DomainVerificationManager.class);
        DomainVerificationUserState state = mock(DomainVerificationUserState.class);
        when(userContext.getSystemService(DomainVerificationManager.class)).thenReturn(dvm);
        when(dvm.getDomainVerificationUserState("com.example.app")).thenReturn(state);
        when(state.isLinkHandlingAllowed()).thenReturn(true);
        when(state.getHostToStateMap())
                .thenReturn(
                        Map.of(
                                "www.example.com",
                                DomainVerificationUserState.DOMAIN_STATE_VERIFIED));
    }

    @Test
    public void testTryNdef_webLinkWithAppRecord_requiresConfirmation() {
        ResolveInfo browser = createResolveInfo("com.example.browser", "Browser", 1010001);
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(browser), Map.of("com.example.app", true));

        assertThat(mNfcDispatcher.tryNdef(dispatch, webLinkWithAppRecord("com.example.app")))
                .isTrue();

        verify(mNfcWeblinkNotification).startNotification();
        verify(mMockContext, never()).startActivityAsUser(any(Intent.class), any());
        assertThat(dispatch.intent.getAction()).isEqualTo(Intent.ACTION_VIEW);
        assertThat(dispatch.intent.getPackage()).isNull();
    }

    @Test
    public void testTryNdef_webLinkWithoutHandler_usesAppRecord() {
        ResolveInfo app = createResolveInfo("com.example.app", "TagActivity", 1010001);
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(app), Map.of("com.example.app", true));
        when(mPackageManager.queryIntentActivitiesAsUser(
                        argThat(
                                intent ->
                                        intent != null
                                                && Intent.ACTION_VIEW.equals(intent.getAction())),
                        any(),
                        any()))
                .thenReturn(List.of());

        assertThat(mNfcDispatcher.tryNdef(dispatch, webLinkWithAppRecord("com.example.app")))
                .isTrue();

        verify(mMockContext).startActivityAsUser(dispatch.rootIntent, UserHandle.CURRENT);
        verify(mNfcWeblinkNotification, never()).startNotification();
        assertThat(dispatch.intent.getAction()).isEqualTo(NfcAdapter.ACTION_NDEF_DISCOVERED);
        assertThat(dispatch.intent.getPackage()).isEqualTo("com.example.app");
        assertThat(dispatch.intent.getCategories()).isNull();
    }

    @Test
    public void testSetTechAndTagIntent_removeViewCategories() {
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, mock(Tag.class), WEB_LINK_MESSAGE);

        dispatch.setViewIntent();
        assertThat(dispatch.setTechIntent().getCategories()).isNull();

        dispatch.setViewIntent();
        assertThat(dispatch.setTagIntent().getCategories()).isNull();
    }

    private static NdefMessage webLinkWithAppRecord(String packageName) {
        return new NdefMessage(
                WEB_LINK_MESSAGE.getRecords()[0],
                NdefRecord.createApplicationRecord(packageName));
    }

    @Test
    public void testTryActivityOrLaunchAppStore_mutedApp_startsNothing() throws Exception {
        assertAppRecordStartsActivity("com.example.app", Map.of("com.example.app", false), false);
    }

    @Test
    public void testTryActivityOrLaunchAppStore_mutedApp_doesNotStartAppStore() throws Exception {
        ResolveInfo appStore = createResolveInfo("com.example.store", "Store", 1010002);
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(appStore), Map.of("com.example.app", false));
        setPackageContext();
        setNoTagActivities(dispatch);

        assertThat(
                        mNfcDispatcher.tryActivityOrLaunchAppStore(
                                dispatch, List.of("com.example.app"), /* isAar= */ true))
                .isFalse();

        verify(mMockContext, never()).startActivityAsUser(any(Intent.class), any());
    }

    @Test
    public void testTryActivityOrLaunchAppStore_appMutedOnlyInCurrentUser_startsInOtherProfile()
            throws Exception {
        ResolveInfo launcher = createResolveInfo("com.example.app", "Launcher", 1010001);
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(launcher), Map.of("com.example.app", false));
        addProfile(createResolveInfo("com.example.app", "Launcher", 1110001));
        setLaunchIntent(launcher);
        setNoTagActivities(dispatch);

        assertThat(
                        mNfcDispatcher.tryActivityOrLaunchAppStore(
                                dispatch, List.of("com.example.app"), /* isAar= */ true))
                .isTrue();

        assertStartedInOtherProfile(dispatch, Intent.ACTION_MAIN);
    }

    @Test
    public void testTryActivityOrLaunchAppStore_unlistedApp_startsApp() throws Exception {
        assertAppRecordStartsActivity("com.example.app", Map.of(), true);
    }

    @Test
    public void testTryActivityOrLaunchAppStore_mutedAppIsNotInstalled_startsAppStore()
            throws Exception {
        when(mUserPackageManager.getApplicationInfo("com.example.app", 0))
                .thenThrow(new PackageManager.NameNotFoundException());
        ResolveInfo appStore = createResolveInfo("com.example.store", "Store", 1010002);
        NfcDispatcher.DispatchInfo dispatch =
                createWebLinkDispatch(List.of(appStore), Map.of("com.example.app", false));
        setPackageContext();

        setNoTagActivities(dispatch);

        assertThat(
                        mNfcDispatcher.tryActivityOrLaunchAppStore(
                                dispatch, List.of("com.example.app"), /* isAar= */ true))
                .isTrue();
        assertThat(
                        dispatch.rootIntent
                                .getParcelableExtra(
                                        NfcRootActivity.EXTRA_LAUNCH_INTENT, Intent.class)
                                .getData())
                .isEqualTo(Uri.parse("market://details?id=com.example.app"));
    }

    /** Dispatches an app record of an app that has only a launcher activity. */
    private void assertAppRecordStartsActivity(
            String packageName, Map<String, Boolean> prefList, boolean isStarted)
            throws Exception {
        ResolveInfo launcher = createResolveInfo(packageName, "Launcher", 1010001);
        NfcDispatcher.DispatchInfo dispatch = createWebLinkDispatch(List.of(launcher), prefList);
        setLaunchIntent(launcher);
        setNoTagActivities(dispatch);

        assertThat(
                        mNfcDispatcher.tryActivityOrLaunchAppStore(
                                dispatch, List.of(packageName), /* isAar= */ true))
                .isEqualTo(isStarted);
        verify(mMockContext, isStarted ? times(1) : never())
                .startActivityAsUser(any(Intent.class), any());
    }

    private void setPackageContext() throws Exception {
        Context packageContext = mock(Context.class);
        when(mMockContext.createPackageContextAsUser("android", 0, UserHandle.of(10)))
                .thenReturn(packageContext);
        when(packageContext.getPackageManager()).thenReturn(mUserPackageManager);
    }

    private void setLaunchIntent(ResolveInfo launcher) throws Exception {
        String packageName = launcher.activityInfo.packageName;
        Intent launchIntent = new Intent(Intent.ACTION_MAIN).setPackage(packageName);
        setPackageContext();
        when(mUserPackageManager.getLaunchIntentForPackage(packageName)).thenReturn(launchIntent);
        when(mUserPackageManager.resolveActivity(launchIntent, 0)).thenReturn(launcher);
    }

    private void setNoTagActivities(NfcDispatcher.DispatchInfo dispatch) {
        when(mPackageManager.queryIntentActivitiesAsUser(
                        argThat(
                                intent ->
                                        intent != null
                                                && NfcAdapter.ACTION_NDEF_DISCOVERED.equals(
                                                        intent.getAction())),
                        any(),
                        any()))
                .thenReturn(List.of());
        dispatch.setNdefIntent();
    }

    /** Creates dispatch of a web link in user 10 that has the given activities for all intents. */
    private NfcDispatcher.DispatchInfo createWebLinkDispatch(
            List<ResolveInfo> matches, Map<String, Boolean> prefList) {
        int userId = 10;
        UserHandle user = UserHandle.of(userId);
        Context userContext = mock(Context.class);
        when(ActivityManager.getCurrentUser()).thenReturn(userId);
        when(mMockContext.createContextAsUser(eq(user), anyInt())).thenReturn(userContext);
        when(userContext.getPackageManager()).thenReturn(mUserPackageManager);
        when(userContext.getSystemService(UserManager.class)).thenReturn(mUserManager);
        when(mUserManager.getEnabledProfiles()).thenReturn(List.of(user));
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(userId)).thenReturn(prefList);
        for (PackageManager pm : List.of(mPackageManager, mUserPackageManager)) {
            when(pm.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(user)))
                    .thenReturn(matches);
        }
        when(userContext.getSystemService(DomainVerificationManager.class))
                .thenReturn(mock(DomainVerificationManager.class));
        return new NfcDispatcher.DispatchInfo(
                mMockContext, mNfcInjector, mock(Tag.class), WEB_LINK_MESSAGE);
    }

    @Test
    public void testTryStartActivity() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setNdefIntent();
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 0;
        ai.applicationInfo = applicationInfo;
        ai.packageName = "com.android.test";
        ai.name = "test";
        ai.exported = true;
        ri.activityInfo = ai;
        List<ResolveInfo> ris = new ArrayList<>();
        ris.add(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(), any(), any())).thenReturn(ris);
        boolean result = dispatchInfo.tryStartActivity();
        assertThat(result).isTrue();
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                NfcStatsLog.NFC_TAG_OCCURRED,
                                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH,
                                0,
                                tag.getTechCodeList(),
                                BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                                ""));
    }

    @Test
    public void testTryStartActivitySafer() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setNdefIntent();
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 0;
        applicationInfo.targetSdkVersion = 37;
        ai.applicationInfo = applicationInfo;
        ai.packageName = "com.android.test";
        ai.name = "test";
        ai.exported = true;
        ai.permission = "android.permission.DISPATCH_NFC_MESSAGE";
        ri.activityInfo = ai;
        List<ResolveInfo> ris = new ArrayList<>();
        ris.add(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(), any(), any())).thenReturn(ris);

        assertThat(dispatchInfo.tryStartActivitySafer()).isTrue();
    }

    @Test
    public void testTryStartActivitySafer_noPermission() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setNdefIntent();
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 0;
        applicationInfo.targetSdkVersion = 37;
        ai.applicationInfo = applicationInfo;
        ai.packageName = "com.android.test";
        ai.name = "test";
        ai.exported = true;
        ri.activityInfo = ai;
        List<ResolveInfo> ris = new ArrayList<>();
        ris.add(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(), any(), any())).thenReturn(ris);

        assertThat(dispatchInfo.tryStartActivitySafer()).isFalse();
    }

    @Test
    public void testTryStartActivitySafer_noPermission_notTargetSdk() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setNdefIntent();
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 0;
        applicationInfo.targetSdkVersion = 36;
        ai.applicationInfo = applicationInfo;
        ai.packageName = "com.android.test";
        ai.name = "test";
        ai.exported = true;
        ri.activityInfo = ai;
        List<ResolveInfo> ris = new ArrayList<>();
        ris.add(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(), any(), any())).thenReturn(ris);

        assertThat(dispatchInfo.tryStartActivitySafer()).isTrue();
    }

    @Test
    public void testTryStartActivitySafer_appStopped() {
        when(mResources.getBoolean(eq(R.bool.tag_intent_app_pref_supported))).thenReturn(true);
        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage);
        dispatchInfo.setNdefIntent();
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo ai = mock(ActivityInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.uid = 0;
        applicationInfo.targetSdkVersion = 37;
        applicationInfo.flags |= ApplicationInfo.FLAG_STOPPED;
        ai.applicationInfo = applicationInfo;
        ai.packageName = "com.android.test";
        ai.name = "test";
        ai.exported = true;
        ai.permission = "android.permission.DISPATCH_NFC_MESSAGE";
        ri.activityInfo = ai;
        List<ResolveInfo> ris = new ArrayList<>();
        ris.add(ri);
        when(mPackageManager.queryIntentActivitiesAsUser(any(), any(), any())).thenReturn(ris);

        assertThat(dispatchInfo.tryStartActivitySafer()).isFalse();
    }

    @Test
    public void testMessageHandler() {
        Handler handler = mNfcDispatcher.getHandler();
        Message msg = new Message();
        msg.arg1 = 1;
        msg.what = PeripheralHandoverService.MSG_HEADSET_NOT_CONNECTED;
        handler.handleMessage(msg);
        verify(mAtomicBoolean).set(true);
    }

    @Test
    public void testDump() {
        PrintWriter pw = mock(PrintWriter.class);
        PendingIntent pendingIntent = mock(PendingIntent.class);
        IntentFilter[] intentFilters = {};
        String[][] techLists = {{"Ndef"}};
        mNfcDispatcher.setForegroundDispatch(pendingIntent, intentFilters, techLists);

        mNfcDispatcher.dump(mock(FileDescriptor.class), pw, new String[] {});
        verify(pw).println("mOverrideTechLists=" + Arrays.deepToString(techLists));
    }

    @Test
    public void testDumpDebug() {
        ProtoOutputStream proto = mock(ProtoOutputStream.class);
        PendingIntent pendingIntent = mock(PendingIntent.class);
        IntentFilter[] intentFilters = {};
        String[][] techLists = {{"Ndef"}};
        mNfcDispatcher.setForegroundDispatch(pendingIntent, intentFilters, techLists);
        mNfcDispatcher.setProvisioningMode(false);
        when(mAtomicBoolean.get()).thenReturn(true);

        mNfcDispatcher.dumpDebug(proto);
        verify(proto).write(NfcDispatcherProto.PROVISIONING_ONLY, false);
    }

    @Test
    public void testSetProvisioningMode() {
        ProtoOutputStream proto = mock(ProtoOutputStream.class);
        mNfcDispatcher.setProvisioningMode(true);
        mNfcDispatcher.dumpDebug(proto);
        verify(proto).write(NfcDispatcherProto.PROVISIONING_ONLY, true);

        org.mockito.Mockito.clearInvocations(proto);

        mNfcDispatcher.setProvisioningMode(false);
        mNfcDispatcher.dumpDebug(proto);
        verify(proto).write(NfcDispatcherProto.PROVISIONING_ONLY, false);
    }

    @Test
    public void testExtractOemPackages() throws RemoteException {
        NdefMessage message = mock(NdefMessage.class);
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);
        mNfcDispatcher.setOemExtension(nfcOemExtensionCallback);

        mNfcDispatcher.extractOemPackages(message);
        verify(nfcOemExtensionCallback)
                .onExtractOemPackages(any(NdefMessage.class), any(ResultReceiver.class));
    }

    @Test
    public void testTryActivityOrLaunchAppStore()
            throws PackageManager.NameNotFoundException,
                    NoSuchFieldException,
                    IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("example.nfc");
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        PackageManager pm = mock(PackageManager.class);
        Intent appLaunchIntent = mock(Intent.class);
        Intent intent = mock(Intent.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(dispatch.tryStartActivity()).thenReturn(false);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser(anyString(), anyInt(), any(UserHandle.class)))
                .thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getLaunchIntentForPackage(packages.getFirst())).thenReturn(appLaunchIntent);
        when(pm.resolveActivity(appLaunchIntent, 0)).thenReturn(null);
        when(dispatch.tryStartActivity(any(Intent.class))).thenReturn(true);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);

        assertTrue(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, true));
    }

    @Test
    public void testTryActivityOrLaunchAppStoreWhenAarToNdef()
            throws NoSuchFieldException, IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("example.nfc");
        UserHandle userHandle = mock(UserHandle.class);
        Intent intent = mock(Intent.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(dispatch.tryStartActivitySafer()).thenReturn(true);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);

        assertTrue(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, true));
    }

    @Test
    public void testTryActivityOrLaunchAppStoreWhenOemToNdef()
            throws NoSuchFieldException, IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("example.nfc");
        UserHandle userHandle = mock(UserHandle.class);
        Intent intent = mock(Intent.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        when(dispatch.tryStartActivitySafer()).thenReturn(true);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);

        assertTrue(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, false));
    }

    @Test
    public void testTryActivityOrLaunchAppStoreWhenMatchedAarApplicationLaunch()
            throws PackageManager.NameNotFoundException,
                    NoSuchFieldException,
                    IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("example.nfc");
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        PackageManager pm = mock(PackageManager.class);
        Intent appLaunchIntent = mock(Intent.class);
        Intent intent = mock(Intent.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        activityInfo.exported = true;
        ri.activityInfo = activityInfo;
        when(dispatch.tryStartActivity()).thenReturn(false);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser(anyString(), anyInt(), any(UserHandle.class)))
                .thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getLaunchIntentForPackage(packages.getFirst())).thenReturn(appLaunchIntent);
        when(pm.resolveActivity(appLaunchIntent, 0)).thenReturn(ri);
        when(dispatch.tryStartActivity(any(Intent.class))).thenReturn(true);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);

        assertTrue(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, true));
    }

    @Test
    public void testTryActivityOrLaunchAppStoreWhenMatchedOemApplicationLaunch()
            throws PackageManager.NameNotFoundException,
                    NoSuchFieldException,
                    IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("example.nfc");
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        PackageManager pm = mock(PackageManager.class);
        Intent appLaunchIntent = mock(Intent.class);
        Intent intent = mock(Intent.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        activityInfo.exported = true;
        ri.activityInfo = activityInfo;
        when(dispatch.tryStartActivity()).thenReturn(false);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser(anyString(), anyInt(), any(UserHandle.class)))
                .thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getLaunchIntentForPackage(packages.getFirst())).thenReturn(appLaunchIntent);
        when(pm.resolveActivity(appLaunchIntent, 0)).thenReturn(ri);
        when(dispatch.tryStartActivity(any(Intent.class))).thenReturn(true);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);

        assertTrue(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, false));
        verify(pm).getLaunchIntentForPackage(packages.getFirst());
    }

    @Test
    public void testTryActivityOrLaunchAppStoreWithException()
            throws PackageManager.NameNotFoundException,
                    NoSuchFieldException,
                    IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("example.nfc");
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        PackageManager pm = mock(PackageManager.class);
        Intent intent = mock(Intent.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ResolveInfo ri = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        activityInfo.exported = true;
        ri.activityInfo = activityInfo;
        when(dispatch.tryStartActivity()).thenReturn(false);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser(anyString(), anyInt(), any(UserHandle.class)))
                .thenThrow(PackageManager.NameNotFoundException.class);
        when(context.getPackageManager()).thenReturn(pm);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);
        mNfcDispatcher.setOemExtension(nfcOemExtensionCallback);

        assertFalse(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, false));
    }

    @Test
    public void testTryActivityOrLaunchAppStoreWhenProvisioningOnly()
            throws NoSuchFieldException, IllegalAccessException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        List<String> packages = new ArrayList<>();
        packages.add("com.android.settings");
        Intent intent = mock(Intent.class);
        when(dispatch.tryStartActivitySafer()).thenReturn(false);
        Field field = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        field.setAccessible(true);
        field.set(dispatch, intent);

        assertFalse(mNfcDispatcher.tryActivityOrLaunchAppStore(dispatch, packages, true, true));
        verify(dispatch, never()).tryStartActivity(any(Intent.class));
    }

    @Test
    public void testDispatchTagInProvisioningModeWithAarRecordBypass() {
        mNfcDispatcher.setProvisioningMode(true);
        String mimeType = "application/com.android.managedprovisioning";
        when(mResources.getStringArray(R.array.provisioning_mime_types))
                .thenReturn(new String[] {mimeType});

        Tag tag = Tag.createMockTag(null, new int[] {1}, new Bundle[0], 0L);
        Ndef ndef = mock(Ndef.class);
        when(Ndef.get(tag)).thenReturn(ndef);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(ndef.getCachedNdefMessage()).thenReturn(ndefMessage);

        NdefRecord record0 = mock(NdefRecord.class);
        when(record0.toMimeType()).thenReturn(mimeType);

        NdefRecord record1 = mock(NdefRecord.class);
        when(record1.getTnf()).thenReturn(NdefRecord.TNF_EXTERNAL_TYPE);
        when(record1.getType()).thenReturn(NdefRecord.RTD_ANDROID_APP);
        when(record1.getPayload())
                .thenReturn("com.android.settings".getBytes(StandardCharsets.US_ASCII));

        NdefRecord[] records = {record0, record1};
        when(ndefMessage.getRecords()).thenReturn(records);

        int result = mNfcDispatcher.dispatchTag(tag);
        assertThat(result).isEqualTo(NfcDispatcher.DISPATCH_FAIL);
    }

    @Test
    public void testTryTechWithSingleMatch()
            throws IllegalAccessException,
                    NoSuchFieldException,
                    PackageManager.NameNotFoundException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        RegisteredComponentCache mTechListFilters = mock(RegisteredComponentCache.class);
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        ResolveInfo resolveInfo = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        ApplicationInfo appInfo = mock(ApplicationInfo.class);
        Intent intent = mock(Intent.class);
        Tag tag = mock(Tag.class);
        String packageName = "sample.package.name";
        RegisteredComponentCache.ComponentInfo info =
                mock(RegisteredComponentCache.ComponentInfo.class);
        PackageManager pm = mock(PackageManager.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ArrayList<RegisteredComponentCache.ComponentInfo> registered = new ArrayList<>();
        registered.add(info);
        Map<String, Boolean> prefList = new HashMap<>();
        prefList.put(packageName + "another", true);
        String[] tagTechs =
                new String[] {IsoDep.class.getName(), NfcA.class.getName(), NfcB.class.getName()};
        Field field = NfcDispatcher.class.getDeclaredField("mTechListFilters");
        field.setAccessible(true);
        field.set(mNfcDispatcher, mTechListFilters);
        Field fieldCompInfoResolveInfo =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("resolveInfo");
        fieldCompInfoResolveInfo.setAccessible(true);
        fieldCompInfoResolveInfo.set(info, resolveInfo);
        appInfo.targetSdkVersion = 37;
        activityInfo.exported = true;
        activityInfo.applicationInfo = appInfo;
        activityInfo.packageName = packageName;
        activityInfo.name = "name";
        activityInfo.permission = "android.permission.DISPATCH_NFC_MESSAGE";
        resolveInfo.activityInfo = activityInfo;
        Field fieldCompInfoResolveTech =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("techs");
        fieldCompInfoResolveTech.setAccessible(true);
        fieldCompInfoResolveTech.set(info, tagTechs);
        Field fieldNfcAdapter = NfcDispatcher.class.getDeclaredField("mNfcAdapter");
        fieldNfcAdapter.setAccessible(true);
        fieldNfcAdapter.set(mNfcDispatcher, mNfcAdapter);
        Field fieldTagAppSupported = NfcDispatcher.class.getDeclaredField("mIsTagAppPrefSupported");
        fieldTagAppSupported.setAccessible(true);
        fieldTagAppSupported.set(mNfcDispatcher, true);
        Field fieldIntent = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        fieldIntent.setAccessible(true);
        fieldIntent.set(dispatch, intent);
        when(tag.getTechList()).thenReturn(tagTechs);
        when(mTechListFilters.getComponents()).thenReturn(registered);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser("android", 0, userHandle)).thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getActivityInfo(any(ComponentName.class), anyInt())).thenReturn(activityInfo);
        when(mMockContext.getPackageManager()).thenReturn(pm);
        when(pm.getApplicationLabel(appInfo)).thenReturn("appname");
        when(userHandle.getIdentifier()).thenReturn(0);
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(0)).thenReturn(prefList);
        when(dispatch.tryStartActivity()).thenReturn(true);

        assertFalse(mNfcDispatcher.tryTech(dispatch, tag));
        verify(mNfcAdapter).setTagIntentAppPreferenceForUser(0, packageName, false);
    }

    @Test
    public void testTryTechWithSingleMatch_withActivityPermission()
            throws IllegalAccessException,
                    NoSuchFieldException,
                    PackageManager.NameNotFoundException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        RegisteredComponentCache mTechListFilters = mock(RegisteredComponentCache.class);
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        ResolveInfo resolveInfo = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        ApplicationInfo appInfo = mock(ApplicationInfo.class);
        Intent intent = mock(Intent.class);
        Tag tag = mock(Tag.class);
        String packageName = "sample.package.name";
        RegisteredComponentCache.ComponentInfo info =
                mock(RegisteredComponentCache.ComponentInfo.class);
        PackageManager pm = mock(PackageManager.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ArrayList<RegisteredComponentCache.ComponentInfo> registered = new ArrayList<>();
        registered.add(info);
        Map<String, Boolean> prefList = new HashMap<>();
        prefList.put(packageName + "another", true);
        String[] tagTechs =
                new String[] {IsoDep.class.getName(), NfcA.class.getName(), NfcB.class.getName()};
        Field field = NfcDispatcher.class.getDeclaredField("mTechListFilters");
        field.setAccessible(true);
        field.set(mNfcDispatcher, mTechListFilters);
        Field fieldCompInfoResolveInfo =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("resolveInfo");
        fieldCompInfoResolveInfo.setAccessible(true);
        fieldCompInfoResolveInfo.set(info, resolveInfo);
        appInfo.targetSdkVersion = 37;
        activityInfo.exported = true;
        activityInfo.applicationInfo = appInfo;
        activityInfo.packageName = packageName;
        activityInfo.name = "name";
        activityInfo.permission = "android.permission.DISPATCH_NFC_MESSAGE";
        resolveInfo.activityInfo = activityInfo;
        Field fieldCompInfoResolveTech =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("techs");
        fieldCompInfoResolveTech.setAccessible(true);
        fieldCompInfoResolveTech.set(info, tagTechs);
        Field fieldNfcAdapter = NfcDispatcher.class.getDeclaredField("mNfcAdapter");
        fieldNfcAdapter.setAccessible(true);
        fieldNfcAdapter.set(mNfcDispatcher, mNfcAdapter);
        Field fieldTagAppSupported = NfcDispatcher.class.getDeclaredField("mIsTagAppPrefSupported");
        fieldTagAppSupported.setAccessible(true);
        fieldTagAppSupported.set(mNfcDispatcher, true);
        Field fieldIntent = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        fieldIntent.setAccessible(true);
        fieldIntent.set(dispatch, intent);
        when(tag.getTechList()).thenReturn(tagTechs);
        when(mTechListFilters.getComponents()).thenReturn(registered);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser("android", 0, userHandle)).thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getActivityInfo(any(ComponentName.class), anyInt())).thenReturn(activityInfo);
        when(mMockContext.getPackageManager()).thenReturn(pm);
        when(pm.getApplicationLabel(appInfo)).thenReturn("appname");
        when(userHandle.getIdentifier()).thenReturn(0);
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(0)).thenReturn(prefList);
        when(dispatch.tryStartActivity()).thenReturn(true);

        assertFalse(mNfcDispatcher.tryTech(dispatch, tag));
        verify(mNfcAdapter).setTagIntentAppPreferenceForUser(0, packageName, false);
    }

    @Test
    public void testTryTechWithActivity_targetSdkBaklava_allowsNewApp()
            throws IllegalAccessException,
                    NoSuchFieldException,
                    PackageManager.NameNotFoundException {
        when(mNfcInjector.createNfcTagAllowNotification(any(), any(), eq(true)))
                .thenReturn(mNfcTagAllowNotification);
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        RegisteredComponentCache mTechListFilters = mock(RegisteredComponentCache.class);
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        ResolveInfo resolveInfo = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        ApplicationInfo appInfo = mock(ApplicationInfo.class);
        Intent intent = mock(Intent.class);
        Tag tag = mock(Tag.class);
        String packageName = "sample.package.name";
        RegisteredComponentCache.ComponentInfo info =
                mock(RegisteredComponentCache.ComponentInfo.class);
        PackageManager pm = mock(PackageManager.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ArrayList<RegisteredComponentCache.ComponentInfo> registered = new ArrayList<>();
        registered.add(info);
        Map<String, Boolean> prefList = new HashMap<>();
        prefList.put(packageName + "another", true);
        String[] tagTechs =
                new String[] {IsoDep.class.getName(), NfcA.class.getName(), NfcB.class.getName()};
        Field field = NfcDispatcher.class.getDeclaredField("mTechListFilters");
        field.setAccessible(true);
        field.set(mNfcDispatcher, mTechListFilters);
        Field fieldCompInfoResolveInfo =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("resolveInfo");
        fieldCompInfoResolveInfo.setAccessible(true);
        fieldCompInfoResolveInfo.set(info, resolveInfo);
        appInfo.targetSdkVersion = Build.VERSION_CODES.BAKLAVA;
        activityInfo.exported = true;
        activityInfo.applicationInfo = appInfo;
        activityInfo.packageName = packageName;
        activityInfo.name = "name";
        resolveInfo.activityInfo = activityInfo;
        Field fieldCompInfoResolveTech =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("techs");
        fieldCompInfoResolveTech.setAccessible(true);
        fieldCompInfoResolveTech.set(info, tagTechs);
        Field fieldNfcAdapter = NfcDispatcher.class.getDeclaredField("mNfcAdapter");
        fieldNfcAdapter.setAccessible(true);
        fieldNfcAdapter.set(mNfcDispatcher, mNfcAdapter);
        Field fieldTagAppSupported = NfcDispatcher.class.getDeclaredField("mIsTagAppPrefSupported");
        fieldTagAppSupported.setAccessible(true);
        fieldTagAppSupported.set(mNfcDispatcher, true);
        Field fieldIntent = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        fieldIntent.setAccessible(true);
        fieldIntent.set(dispatch, intent);
        when(tag.getTechList()).thenReturn(tagTechs);
        when(mTechListFilters.getComponents()).thenReturn(registered);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser("android", 0, userHandle)).thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getActivityInfo(any(ComponentName.class), anyInt())).thenReturn(activityInfo);
        when(mMockContext.getPackageManager()).thenReturn(pm);
        when(pm.getApplicationLabel(appInfo)).thenReturn("appname");
        Context userContext = mock(Context.class);
        when(mMockContext.createContextAsUser(eq(userHandle), anyInt())).thenReturn(userContext);
        when(userHandle.getIdentifier()).thenReturn(0);
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(0)).thenReturn(prefList);
        when(dispatch.tryStartActivity()).thenReturn(true);

        assertTrue(mNfcDispatcher.tryTech(dispatch, tag));
        verify(mNfcAdapter).setTagIntentAppPreferenceForUser(0, packageName, true);
        verify(mNfcInjector).createNfcTagAllowNotification(eq(userContext), any(), eq(true));
        verify(mNfcTagAllowNotification).startNotification();
    }

    @Test
    public void testTryTechWithActivityNoPermission()
            throws IllegalAccessException,
                    NoSuchFieldException,
                    PackageManager.NameNotFoundException {
        NfcDispatcher.DispatchInfo dispatch = mock(NfcDispatcher.DispatchInfo.class);
        RegisteredComponentCache mTechListFilters = mock(RegisteredComponentCache.class);
        UserHandle userHandle = mock(UserHandle.class);
        Context context = mock(Context.class);
        ResolveInfo resolveInfo = mock(ResolveInfo.class);
        ActivityInfo activityInfo = mock(ActivityInfo.class);
        ApplicationInfo appInfo = mock(ApplicationInfo.class);
        Intent intent = mock(Intent.class);
        Tag tag = mock(Tag.class);
        String packageName = "sample.package.name";
        RegisteredComponentCache.ComponentInfo info =
                mock(RegisteredComponentCache.ComponentInfo.class);
        PackageManager pm = mock(PackageManager.class);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(userHandle);
        ArrayList<RegisteredComponentCache.ComponentInfo> registered = new ArrayList<>();
        registered.add(info);
        Map<String, Boolean> prefList = new HashMap<>();
        prefList.put(packageName + "another", true);
        String[] tagTechs =
                new String[] {IsoDep.class.getName(), NfcA.class.getName(), NfcB.class.getName()};
        Field field = NfcDispatcher.class.getDeclaredField("mTechListFilters");
        field.setAccessible(true);
        field.set(mNfcDispatcher, mTechListFilters);
        Field fieldCompInfoResolveInfo =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("resolveInfo");
        fieldCompInfoResolveInfo.setAccessible(true);
        fieldCompInfoResolveInfo.set(info, resolveInfo);
        luh.add(userHandle);
        appInfo.targetSdkVersion = 37;
        activityInfo.exported = true;
        activityInfo.applicationInfo = appInfo;
        activityInfo.packageName = packageName;
        activityInfo.name = "name";
        resolveInfo.activityInfo = activityInfo;
        Field fieldCompInfoResolveTech =
                RegisteredComponentCache.ComponentInfo.class.getDeclaredField("techs");
        fieldCompInfoResolveTech.setAccessible(true);
        fieldCompInfoResolveTech.set(info, tagTechs);
        Field fieldNfcAdapter = NfcDispatcher.class.getDeclaredField("mNfcAdapter");
        fieldNfcAdapter.setAccessible(true);
        fieldNfcAdapter.set(mNfcDispatcher, mNfcAdapter);
        Field fieldTagAppSupported = NfcDispatcher.class.getDeclaredField("mIsTagAppPrefSupported");
        fieldTagAppSupported.setAccessible(true);
        fieldTagAppSupported.set(mNfcDispatcher, true);
        Field fieldIntent = NfcDispatcher.DispatchInfo.class.getDeclaredField("intent");
        fieldIntent.setAccessible(true);
        fieldIntent.set(dispatch, intent);
        when(tag.getTechList()).thenReturn(tagTechs);
        when(mTechListFilters.getComponents()).thenReturn(registered);
        when(dispatch.getCurrentActiveUserHandles()).thenReturn(luh);
        when(mMockContext.createPackageContextAsUser("android", 0, userHandle)).thenReturn(context);
        when(context.getPackageManager()).thenReturn(pm);
        when(pm.getActivityInfo(any(ComponentName.class), anyInt())).thenReturn(activityInfo);
        when(mMockContext.getPackageManager()).thenReturn(pm);
        when(pm.getApplicationLabel(appInfo)).thenReturn("appname");
        when(userHandle.getIdentifier()).thenReturn(0);
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(0)).thenReturn(prefList);

        assertFalse(mNfcDispatcher.tryTech(dispatch, tag));
        verify(dispatch, never()).tryStartActivity();
    }

    @Test
    public void testTryOverrides_NdefDispatchFails() throws CanceledException {
        // Verifies that tryOverrides returns false when PendingIntent.send fails for NDEF.
        // Setup a pending intent that will fail by throwing CanceledException.
        PendingIntent pendingIntent = mock(PendingIntent.class);
        doThrow(new CanceledException())
                .when(pendingIntent)
                .send(
                        any(Context.class),
                        anyInt(),
                        any(Intent.class),
                        nullable(PendingIntent.OnFinished.class),
                        nullable(Handler.class),
                        nullable(String.class),
                        any(Bundle.class));

        // Setup a tag with an NDEF message to trigger the NDEF dispatch path.
        NdefRecord record = NdefRecord.createMime("text/plain", "test".getBytes());
        NdefMessage message = new NdefMessage(record);
        Tag tag =
                Tag.createMockTag(
                        new byte[] {0x01}, new int[] {TagTechnology.NDEF}, new Bundle[1], 0L);
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, message);

        // Setup filters to match the NDEF intent.
        IntentFilter filter = new IntentFilter(NfcAdapter.ACTION_NDEF_DISCOVERED);
        try {
            filter.addDataType("text/plain");
        } catch (IntentFilter.MalformedMimeTypeException e) {
            Assert.fail("Malformed Mime Type");
        }
        IntentFilter[] filters = new IntentFilter[] {filter};

        // Call tryOverrides and expect it to fail because the PendingIntent send fails.
        boolean result =
                mNfcDispatcher.tryOverrides(dispatch, tag, message, pendingIntent, filters, null);

        // Assert that the method returns false, indicating failure.
        assertFalse(result);
        // Verify that the send method was called, which then threw the mocked exception.
        verify(pendingIntent)
                .send(
                        any(Context.class),
                        eq(Activity.RESULT_OK),
                        any(Intent.class),
                        nullable(PendingIntent.OnFinished.class),
                        nullable(Handler.class),
                        nullable(String.class),
                        any(Bundle.class));
    }

    @Test
    public void testTryOverrides_TechDispatchFails() throws CanceledException {
        // Verifies that tryOverrides returns false when PendingIntent.send fails for TECH.
        // Setup a pending intent that will fail by throwing CanceledException.
        PendingIntent pendingIntent = mock(PendingIntent.class);
        doThrow(new CanceledException())
                .when(pendingIntent)
                .send(
                        any(Context.class),
                        anyInt(),
                        any(Intent.class),
                        nullable(PendingIntent.OnFinished.class),
                        nullable(Handler.class),
                        nullable(String.class),
                        any(Bundle.class));

        // Setup a tag with NfcA tech to trigger the TECH dispatch path.
        Tag tag = mock(Tag.class);
        when(tag.getTechList()).thenReturn(new String[] {NfcA.class.getName()});
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, null);

        // Setup tech lists to match the tag's tech.
        String[][] techLists = new String[][] {{NfcA.class.getName()}};

        // Call tryOverrides and expect it to fail because the PendingIntent send fails.
        boolean result =
                mNfcDispatcher.tryOverrides(dispatch, tag, null, pendingIntent, null, techLists);

        // Assert that the method returns false, indicating failure.
        assertFalse(result);
        // Verify that the send method was called, which then threw the mocked exception.
        verify(pendingIntent)
                .send(
                        any(Context.class),
                        eq(Activity.RESULT_OK),
                        any(Intent.class),
                        nullable(PendingIntent.OnFinished.class),
                        nullable(Handler.class),
                        nullable(String.class),
                        any(Bundle.class));
    }

    @Test
    public void testTryOverrides_TagDispatchFails() throws CanceledException {
        // Verifies that tryOverrides returns false when PendingIntent.send fails for TAG.
        // Setup a pending intent that will fail by throwing CanceledException.
        PendingIntent pendingIntent = mock(PendingIntent.class);
        doThrow(new CanceledException())
                .when(pendingIntent)
                .send(
                        any(Context.class),
                        anyInt(),
                        any(Intent.class),
                        nullable(PendingIntent.OnFinished.class),
                        nullable(Handler.class),
                        nullable(String.class),
                        any(Bundle.class));

        // Setup a generic tag to trigger the TAG dispatch path.
        Tag tag = Tag.createMockTag(new byte[] {0x01}, new int[0], new Bundle[0], 0L);
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, null);

        // Setup filters to match the TAG_DISCOVERED intent.
        IntentFilter filter = new IntentFilter(NfcAdapter.ACTION_TAG_DISCOVERED);
        IntentFilter[] filters = new IntentFilter[] {filter};

        // Call tryOverrides and expect it to fail because the PendingIntent send fails.
        boolean result =
                mNfcDispatcher.tryOverrides(dispatch, tag, null, pendingIntent, filters, null);

        // Assert that the method returns false, indicating failure.
        assertFalse(result);
        // Verify that the send method was called, which then threw the mocked exception.
        verify(pendingIntent)
                .send(
                        any(Context.class),
                        eq(Activity.RESULT_OK),
                        any(Intent.class),
                        nullable(PendingIntent.OnFinished.class),
                        nullable(Handler.class),
                        nullable(String.class),
                        any(Bundle.class));
    }

    @Test
    public void testCheckPrefList_withActionView_doesNotMuteNewApp() {
        // This test verifies that when nfcstack26q2Updates is enabled,
        // an app that handles an ACTION_VIEW intent is not muted by default.
        when(mNfcInjector.createNfcTagAllowNotification(any(), any(), eq(false)))
                .thenReturn(mNfcTagAllowNotification);

        // Setup DispatchInfo with an ACTION_VIEW intent
        Tag tag = mock(Tag.class);
        NdefRecord record = NdefRecord.createUri("https://example.com");
        NdefMessage message = new NdefMessage(record);
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, message);
        dispatchInfo.setViewIntent(); // This sets ACTION_VIEW

        // Setup a single activity to handle the intent
        ResolveInfo resolveInfo = createResolveInfo("com.example.app", "TestActivity", 0);
        List<ResolveInfo> activities = new ArrayList<>();
        activities.add(resolveInfo);

        // Mock that the app preference does not exist yet
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(anyInt())).thenReturn(new HashMap<>());

        // Call checkPrefList
        List<ResolveInfo> filteredActivities = dispatchInfo.checkPrefList(activities, 0);

        // Verify the app is not filtered out
        assertThat(filteredActivities).hasSize(1);
        assertThat(filteredActivities.get(0)).isEqualTo(resolveInfo);

        // Verify the app preference is set to 'allowed' (true)
        verify(mNfcAdapter).setTagIntentAppPreferenceForUser(0, "com.example.app", true);

        // Verify the notification indicates the app is allowed
        verify(mNfcInjector).createNfcTagAllowNotification(any(), any(), eq(true));
        verify(mNfcTagAllowNotification).startNotification();
    }

    @Test
    public void testCheckPrefList_withTechDiscovered_mutesNewApp() {
        // This test verifies that for apps targeting > BAKLAVA,
        // an app that handles an ACTION_TECH_DISCOVERED intent is muted by default.
        when(mNfcInjector.createNfcTagAllowNotification(any(), any(), eq(false)))
                .thenReturn(mNfcTagAllowNotification);

        // Setup DispatchInfo with an ACTION_TECH_DISCOVERED intent
        Tag tag = mock(Tag.class);
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, null);
        dispatchInfo.setTechIntent(); // This sets ACTION_TECH_DISCOVERED

        // Setup a single activity to handle the intent targeting SDK > BAKLAVA
        ResolveInfo resolveInfo = createResolveInfo("com.example.app", "TestActivity", 0);
        resolveInfo.activityInfo.applicationInfo.targetSdkVersion = 37;
        List<ResolveInfo> activities = new ArrayList<>();
        activities.add(resolveInfo);

        // Mock that the app preference does not exist yet
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(anyInt())).thenReturn(new HashMap<>());

        // Call checkPrefList
        List<ResolveInfo> filteredActivities = dispatchInfo.checkPrefList(activities, 0);

        // Verify the app is filtered out (muted)
        assertThat(filteredActivities).isEmpty();

        // Verify the app preference is set to 'muted' (false)
        verify(mNfcAdapter).setTagIntentAppPreferenceForUser(0, "com.example.app", false);

        // Verify the notification indicates the app is not allowed
        verify(mNfcInjector).createNfcTagAllowNotification(any(), any(), eq(false));
        verify(mNfcTagAllowNotification).startNotification();
    }

    @Test
    public void testCheckPrefList_withTechDiscovered_targetSdkBaklava_allowsNewApp() {
        // This test verifies that for apps targeting <= BAKLAVA,
        // an app that handles an ACTION_TECH_DISCOVERED intent is allowed by default.
        when(mNfcInjector.createNfcTagAllowNotification(any(), any(), eq(true)))
                .thenReturn(mNfcTagAllowNotification);

        // Setup DispatchInfo with an ACTION_TECH_DISCOVERED intent
        Tag tag = mock(Tag.class);
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, null);
        dispatchInfo.setTechIntent(); // This sets ACTION_TECH_DISCOVERED

        // Setup a single activity to handle the intent targeting BAKLAVA
        ResolveInfo resolveInfo = createResolveInfo("com.example.app", "TestActivity", 0);
        resolveInfo.activityInfo.applicationInfo.targetSdkVersion = Build.VERSION_CODES.BAKLAVA;
        List<ResolveInfo> activities = new ArrayList<>();
        activities.add(resolveInfo);

        // Mock that the app preference does not exist yet
        when(mNfcAdapter.getTagIntentAppPreferenceForUser(anyInt())).thenReturn(new HashMap<>());

        // Call checkPrefList
        List<ResolveInfo> filteredActivities = dispatchInfo.checkPrefList(activities, 0);

        // Verify the app is not filtered out
        assertThat(filteredActivities).hasSize(1);
        assertThat(filteredActivities.get(0)).isEqualTo(resolveInfo);

        // Verify the app preference is set to 'allowed' (true)
        verify(mNfcAdapter).setTagIntentAppPreferenceForUser(0, "com.example.app", true);

        // Verify the notification indicates the app is allowed
        verify(mNfcInjector).createNfcTagAllowNotification(any(), any(), eq(true));
        verify(mNfcTagAllowNotification).startNotification();
    }

    @Test
    public void testCheckPrefList_notifiesUserOfApp() {
        UserHandle user = UserHandle.of(11);
        Context userContext = mock(Context.class);
        when(mMockContext.createContextAsUser(eq(user), anyInt())).thenReturn(userContext);
        when(mPackageManager.getApplicationLabel(any())).thenReturn("App");
        NdefMessage message = new NdefMessage(NdefRecord.createUri("example:1"));
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, mock(Tag.class), message);
        dispatch.setNdefIntent();

        dispatch.checkPrefList(
                List.of(createResolveInfo("com.example.app", "TestActivity", 1110001)),
                user.getIdentifier());

        verify(mNfcInjector).createNfcTagAllowNotification(userContext, List.of("App"), true);
        verify(mNfcTagAllowNotification).startNotification();
    }

    @Test
    public void testShowWebLinkNotification_usesCurrentUser() {
        int userId = 10;
        Context userContext = mock(Context.class);
        PendingIntent openLink = mock(PendingIntent.class);
        when(ActivityManager.getCurrentUser()).thenReturn(userId);
        when(mMockContext.createContextAsUser(eq(UserHandle.of(userId)), anyInt()))
                .thenReturn(userContext);
        when(PendingIntent.getActivity(eq(userContext), anyInt(), any(), anyInt()))
                .thenReturn(openLink);
        String url = "https://www.example.com";
        NdefMessage message = new NdefMessage(NdefRecord.createUri(url));
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, mock(Tag.class), message);

        mNfcDispatcher.showWebLinkConfirmation(dispatch);

        verify(mNfcInjector).createNfcWeblinkNotification(userContext, url, openLink);
        verify(mNfcWeblinkNotification).startNotification();
    }

    @Test
    public void testShowWebLinkNotification_linkHandledByOtherProfile() {
        UserHandle currentUser = UserHandle.of(10);
        UserHandle profile = UserHandle.of(11);
        Context currentUserContext = mock(Context.class);
        Context profileContext = mock(Context.class);
        PendingIntent openLink = mock(PendingIntent.class);
        when(ActivityManager.getCurrentUser()).thenReturn(currentUser.getIdentifier());
        when(mMockContext.createContextAsUser(eq(currentUser), anyInt()))
                .thenReturn(currentUserContext);
        when(mMockContext.createContextAsUser(eq(profile), anyInt())).thenReturn(profileContext);
        when(currentUserContext.getSystemService(UserManager.class)).thenReturn(mUserManager);
        when(mUserManager.getEnabledProfiles()).thenReturn(List.of(currentUser, profile));
        when(mPackageManager.queryIntentActivitiesAsUser(any(Intent.class), any(), eq(profile)))
                .thenReturn(List.of(createResolveInfo("com.example.app", "Link", 1110001)));
        when(PendingIntent.getActivity(eq(profileContext), anyInt(), any(), anyInt()))
                .thenReturn(openLink);
        NfcDispatcher.DispatchInfo dispatch =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, mock(Tag.class), WEB_LINK_MESSAGE);
        dispatch.setViewIntent();

        mNfcDispatcher.showWebLinkConfirmation(dispatch);

        assertThat(
                        dispatch.rootIntent.getParcelableExtra(
                                NfcRootActivity.EXTRA_LAUNCH_INTENT_USER_HANDLE, UserHandle.class))
                .isEqualTo(profile);
        verify(mNfcInjector)
                .createNfcWeblinkNotification(
                        currentUserContext, "https://www.example.com", openLink);
    }

    @Test
    public void testShowWebLinkNotification() {
        PendingIntent mockPendingIntent = mock(PendingIntent.class);
        when(PendingIntent.getActivity(any(), anyInt(), any(), anyInt()))
                .thenReturn(mockPendingIntent);

        Tag tag = mock(Tag.class);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        NdefRecord ndefRecord = NdefRecord.createUri("https://www.example.com");
        when(ndefMessage.getRecords()).thenReturn(new NdefRecord[] {ndefRecord});
        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(mMockContext, mNfcInjector, tag, ndefMessage, null);

        mNfcDispatcher.showWebLinkConfirmation(dispatchInfo);

        verify(mNfcInjector).createNfcWeblinkNotification(any(), any(), any());
        verify(mNfcWeblinkNotification).startNotification();
    }

    private ResolveInfo createResolveInfo(String packageName, String name, int uid) {
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = packageName;
        resolveInfo.activityInfo.name = name;
        resolveInfo.activityInfo.applicationInfo = new ApplicationInfo();
        resolveInfo.activityInfo.applicationInfo.uid = uid;
        resolveInfo.activityInfo.exported = true;
        return resolveInfo;
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testTryStartActivity_withResolverIntent_triggerOemCallback()
            throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        Tag tag = mock(Tag.class);
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, tag, null, nfcOemExtensionCallback);

        Intent resolverIntent = new Intent(NfcAdapter.ACTION_SHOW_NFC_RESOLVER);

        assertTrue(dispatchInfo.tryStartActivity(resolverIntent));
        verify(nfcOemExtensionCallback).onLaunchTechListChooserActivity(resolverIntent);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testTryStartActivity_withResolverIntent_oemCallbackThrows_fallback()
            throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        Tag tag = mock(Tag.class);
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);

        doThrow(new RemoteException())
                .when(nfcOemExtensionCallback)
                .onLaunchTechListChooserActivity(any());

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, tag, null, nfcOemExtensionCallback);
        NfcDispatcher.DispatchInfo spyDispatchInfo = spy(dispatchInfo);
        doReturn(new ArrayList<>()).when(spyDispatchInfo).getCurrentActiveUserHandles();

        Intent resolverIntent = new Intent(NfcAdapter.ACTION_SHOW_NFC_RESOLVER);
        when(mPackageManager.queryIntentActivitiesAsUser(
                        any(Intent.class), any(), any(UserHandle.class)))
                .thenReturn(new ArrayList<>());

        assertFalse(spyDispatchInfo.tryStartActivity(resolverIntent));
        verify(nfcOemExtensionCallback).onLaunchTechListChooserActivity(resolverIntent);
        verify(mPackageManager)
                .queryIntentActivitiesAsUser(eq(resolverIntent), any(), any(UserHandle.class));
    }

    @Test
    @RequiresFlagsDisabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testTryStartActivity_withResolverIntent_flagDisabled_fallback()
            throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(false);
        Tag tag = mock(Tag.class);
        INfcOemExtensionCallback nfcOemExtensionCallback = mock(INfcOemExtensionCallback.class);

        NfcDispatcher.DispatchInfo dispatchInfo =
                new NfcDispatcher.DispatchInfo(
                        mMockContext, mNfcInjector, tag, null, nfcOemExtensionCallback);
        NfcDispatcher.DispatchInfo spyDispatchInfo = spy(dispatchInfo);
        doReturn(new ArrayList<>()).when(spyDispatchInfo).getCurrentActiveUserHandles();

        Intent resolverIntent = new Intent(NfcAdapter.ACTION_SHOW_NFC_RESOLVER);
        when(mPackageManager.queryIntentActivitiesAsUser(
                        any(Intent.class), any(), any(UserHandle.class)))
                .thenReturn(new ArrayList<>());

        assertFalse(spyDispatchInfo.tryStartActivity(resolverIntent));
        verify(nfcOemExtensionCallback, never()).onLaunchTechListChooserActivity(any());
        verify(mPackageManager)
                .queryIntentActivitiesAsUser(eq(resolverIntent), any(), any(UserHandle.class));
    }

    @Test
    public void testDispatchTag_retailDemoMode() {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        when(mPowerManager.isInteractive()).thenReturn(false);
        Display mockDisplay = mock(android.view.Display.class);
        when(mockDisplay.getState()).thenReturn(android.view.Display.STATE_OFF);
        when(mDisplayManager.getDisplay(anyInt())).thenReturn(mockDisplay);
        when(mDisplayManager.getDisplays(anyString()))
                .thenReturn(new android.view.Display[] {mockDisplay});
        mNfcDispatcher.setProvisioningMode(false);

        PendingIntent pendingIntent = mock(PendingIntent.class);
        mNfcDispatcher.setForegroundDispatch(pendingIntent, null, null);
        Tag tag = Tag.createMockTag(null, new int[0], new Bundle[0], 0L);

        // Without retail demo mode, dispatch fails when screen is not ON_UNLOCKED
        mNfcDispatcher.setRetailDemoModeEnabled(false);
        int resultOff = mNfcDispatcher.dispatchTag(tag);
        assertThat(resultOff).isEqualTo(NfcDispatcher.DISPATCH_FAIL);

        // With retail demo mode enabled, dispatch succeeds even though screen is not ON_UNLOCKED
        mNfcDispatcher.setRetailDemoModeEnabled(true);
        int resultOn = mNfcDispatcher.dispatchTag(tag);
        assertThat(resultOn).isEqualTo(NfcDispatcher.DISPATCH_SUCCESS);
    }
}
