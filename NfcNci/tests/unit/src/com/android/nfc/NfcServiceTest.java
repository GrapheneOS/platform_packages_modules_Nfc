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

package com.android.nfc;

import static android.nfc.NfcAdapter.ACTION_PREFERRED_PAYMENT_CHANGED;

import static com.android.nfc.NfcService.INVALID_NATIVE_HANDLE;
import static com.android.nfc.NfcService.NCI_VERSION_1_0;
import static com.android.nfc.NfcService.NFC_LISTEN_A;
import static com.android.nfc.NfcService.NFC_LISTEN_B;
import static com.android.nfc.NfcService.NFC_LISTEN_F;
import static com.android.nfc.NfcService.NFC_POLL_V;
import static com.android.nfc.NfcService.PREF_NFC_ON;
import static com.android.nfc.NfcService.RF_FIELD_ON_OFF_BROADCAST_OPTIONS;
import static com.android.nfc.NfcService.SOUND_END;
import static com.android.nfc.NfcService.SOUND_ERROR;

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.app.VrManager;
import android.app.backup.BackupManager;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.media.SoundPool;
import android.nfc.ErrorCodes;
import android.nfc.IAppCallback;
import android.nfc.INfcAdapterExtras;
import android.nfc.INfcControllerAlwaysOnListener;
import android.nfc.INfcDta;
import android.nfc.INfcOemExtensionCallback;
import android.nfc.INfcUnlockHandler;
import android.nfc.INfcVendorNciCallback;
import android.nfc.INfcWlcStateListener;
import android.nfc.ITagRemovedCallback;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.NfcAntennaInfo;
import android.nfc.NfcOemExtension;
import android.nfc.NfcServiceManager;
import android.nfc.Tag;
import android.nfc.TransceiveResult;
import android.nfc.WlcListenerDeviceInfo;
import android.nfc.cardemulation.CardEmulation;
import android.nfc.cardemulation.PollingFrame;
import android.nfc.tech.Ndef;
import android.nfc.tech.TagTechnology;
import android.os.AsyncTask;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerExecutor;
import android.os.IBinder;
import android.os.Message;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.test.TestLooper;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.platform.test.flag.junit.CheckFlagsRule;
import android.platform.test.flag.junit.DeviceFlagsValueProvider;
import android.platform.test.flag.junit.SetFlagsRule;
import android.provider.Settings;
import android.se.omapi.ISecureElementService;
import android.sysprop.NfcProperties;
import android.view.Display;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.modules.utils.build.SdkLevel;
import com.android.nfc.cardemulation.CardEmulationManager;
import com.android.nfc.cardemulation.util.StatsdUtils;
import com.android.nfc.dhimpl.NativeNfcManager;
import com.android.nfc.flags.Flags;
import com.android.nfc.wlc.NfcCharging;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;
import org.mockito.stubbing.Answer;

import java.io.FileDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

@RunWith(AndroidJUnit4.class)
public final class NfcServiceTest {
    private static final String PKG_NAME = "com.test";
    private static final int[] ANTENNA_POS_X = {5};
    private static final int[] ANTENNA_POS_Y = {6};
    private static final int ANTENNA_DEVICE_WIDTH = 9;
    private static final int ANTENNA_DEVICE_HEIGHT = 10;
    private static final boolean ANTENNA_DEVICE_FOLDABLE = true;
    @Mock Application mApplication;
    @Mock NfcInjector mNfcInjector;
    @Mock DeviceHost mDeviceHost;
    @Mock NfcEventLog mNfcEventLog;
    @Mock NfcDispatcher mNfcDispatcher;
    @Mock NfcUnlockManager mNfcUnlockManager;
    @Mock SharedPreferences mPreferences;
    @Mock SharedPreferences.Editor mPreferencesEditor;
    @Mock PowerManager mPowerManager;
    @Mock PackageManager mPackageManager;
    @Mock ScreenStateHelper mScreenStateHelper;
    @Mock Resources mResources;
    @Mock KeyguardManager mKeyguardManager;
    @Mock UserManager mUserManager;
    @Mock ActivityManager mActivityManager;
    @Mock NfcServiceManager.ServiceRegisterer mNfcManagerRegisterer;
    @Mock NfcDiagnostics mNfcDiagnostics;
    @Mock DeviceConfigFacade mDeviceConfigFacade;
    @Mock ContentResolver mContentResolver;
    @Mock Bundle mUserRestrictions;
    @Mock BackupManager mBackupManager;
    @Mock AlarmManager mAlarmManager;
    @Mock SoundPool mSoundPool;
    @Mock DisplayManager mDisplayManager;
    @Mock CardEmulationManager mCardEmulationManager;
    @Mock StatsdUtils mStatsdUtils;
    @Mock NfcCharging mNfcCharging;
    @Mock ForegroundUtils mForegroundUtils;
    @Mock VrManager mVrManager;
    @Mock RoleManager mRoleManager;
    @Mock AppOpsManager mAppOpsManager;
    @Mock NativeNfcManager mNativeNfcManager;
    @Mock Vibrator mVibrator;
    @Captor ArgumentCaptor<DeviceHost.DeviceHostListener> mDeviceHostListener;
    @Captor ArgumentCaptor<BroadcastReceiver> mGlobalReceiver;
    @Captor ArgumentCaptor<BroadcastReceiver> mManagedProfileReceiver;
    @Captor ArgumentCaptor<IBinder> mIBinderArgumentCaptor;
    @Captor ArgumentCaptor<Integer> mSoundCaptor;
    @Captor ArgumentCaptor<Intent> mIntentArgumentCaptor;
    @Captor ArgumentCaptor<Bundle> mBundleArgumentCaptor;
    @Captor ArgumentCaptor<ContentObserver> mContentObserverArgumentCaptor;
    @Captor ArgumentCaptor<BroadcastReceiver> mBroadcastReceiverArgumentCaptor;
    TestLooper mLooper;
    NfcService mNfcService;
    private MockitoSession mStaticMockSession;
    private ContentObserver mContentObserver;
    private TestClock mClock = new TestClock();

    class TestClock implements TestLooper.Clock {
        long mOffset = 0;

        public long uptimeMillis() {
            return SystemClock.uptimeMillis() + mOffset;
        }
    }

    @Rule
    public final CheckFlagsRule mCheckFlagsRule = DeviceFlagsValueProvider.createCheckFlagsRule();

    @Rule public final SetFlagsRule mSetFlagsRule = new SetFlagsRule();

    @Before
    public void setUp() throws PackageManager.NameNotFoundException {
        mLooper = new TestLooper(mClock);
        mStaticMockSession =
                ExtendedMockito.mockitoSession()
                        .mockStatic(NfcProperties.class)
                        .mockStatic(android.nfc.Flags.class)
                        .mockStatic(Flags.class)
                        .mockStatic(NfcStatsLog.class)
                        .mockStatic(android.permission.flags.Flags.class)
                        .mockStatic(NfcInjector.class)
                        .mockStatic(NativeNfcManager.class)
                        .mockStatic(android.provider.Settings.Secure.class)
                        .mockStatic(android.app.Flags.class)
                        .mockStatic(com.android.nfc.module.flags.Flags.class)
                        .mockStatic(SdkLevel.class)
                        .spyStatic(ActivityManager.class)
                        .strictness(Strictness.LENIENT)
                        .startMocking();
        MockitoAnnotations.initMocks(this);
        AsyncTask.setDefaultExecutor(new HandlerExecutor(new Handler(mLooper.getLooper())));

        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC)).thenReturn(true);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))
                .thenReturn(true);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)).thenReturn(false);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_VR_MODE_HIGH_PERFORMANCE))
                .thenReturn(true);
        when(mNfcInjector.getMainLooper()).thenReturn(mLooper.getLooper());
        when(mNfcInjector.isDebuggable()).thenReturn(true);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        when(mNfcInjector.getCallingUid()).thenReturn(Binder.getCallingUid());
        when(mNfcInjector.getNfcEventLog()).thenReturn(mNfcEventLog);
        when(mNfcInjector.getBackgroundExecutor())
                .thenReturn(new HandlerExecutor(new Handler(mLooper.getLooper())));
        when(mNfcInjector.makeDeviceHost(any())).thenReturn(mDeviceHost);
        when(mNfcInjector.getScreenStateHelper()).thenReturn(mScreenStateHelper);
        when(mNfcInjector.getNfcDiagnostics()).thenReturn(mNfcDiagnostics);
        when(mNfcInjector.getDeviceConfigFacade()).thenReturn(mDeviceConfigFacade);
        when(mNfcInjector.getNfcManagerRegisterer()).thenReturn(mNfcManagerRegisterer);
        when(mNfcInjector.getBackupManager()).thenReturn(mBackupManager);
        when(mNfcInjector.getNfcDispatcher()).thenReturn(mNfcDispatcher);
        when(mNfcInjector.getNfcUnlockManager()).thenReturn(mNfcUnlockManager);
        when(mNfcInjector.isSatelliteModeSensitive()).thenReturn(true);
        when(mNfcInjector.getCardEmulationManager()).thenReturn(mCardEmulationManager);
        when(mNfcInjector.getNfcCharging(mDeviceHost)).thenReturn(mNfcCharging);
        when(mNfcInjector.getForegroundUtils()).thenReturn(mForegroundUtils);
        when(mForegroundUtils.registerUidToBackgroundCallback(any(), anyInt())).thenReturn(true);
        when(mNfcInjector.getNfcBroadcastLooper()).thenReturn(mLooper.getLooper());
        when(mNfcInjector.getStatsdUtils()).thenReturn(mStatsdUtils);
        when(mApplication.getSharedPreferences(anyString(), anyInt())).thenReturn(mPreferences);
        when(mApplication.getSystemService(PowerManager.class)).thenReturn(mPowerManager);
        when(mApplication.getSystemService(UserManager.class)).thenReturn(mUserManager);
        when(mApplication.getSystemService(ActivityManager.class)).thenReturn(mActivityManager);
        when(mApplication.getSystemService(KeyguardManager.class)).thenReturn(mKeyguardManager);
        when(mApplication.getSystemService(AlarmManager.class)).thenReturn(mAlarmManager);
        when(mApplication.getPackageManager()).thenReturn(mPackageManager);
        when(mApplication.getResources()).thenReturn(mResources);
        when(mApplication.createContextAsUser(any(), anyInt())).thenReturn(mApplication);
        when(mApplication.getContentResolver()).thenReturn(mContentResolver);
        when(mApplication.getSystemService(DisplayManager.class)).thenReturn(mDisplayManager);
        when(mApplication.getSystemService(VrManager.class)).thenReturn(mVrManager);
        when(mApplication.getSystemService(RoleManager.class)).thenReturn(mRoleManager);
        when(mApplication.getSystemService(AppOpsManager.class)).thenReturn(mAppOpsManager);
        when(mApplication.getSystemService(Vibrator.class)).thenReturn(mVibrator);
        when(mUserManager.getUserRestrictions()).thenReturn(mUserRestrictions);
        when(mResources.getStringArray(R.array.nfc_allow_list)).thenReturn(new String[0]);
        when(mResources.getBoolean(R.bool.tag_intent_app_pref_supported)).thenReturn(true);
        when(mDeviceConfigFacade.getNfccAlwaysOnAllowed()).thenReturn(true);
        when(mPreferences.edit()).thenReturn(mPreferencesEditor);
        when(mPowerManager.newWakeLock(anyInt(), anyString()))
                .thenReturn(mock(PowerManager.WakeLock.class));
        when(mResources.getIntArray(R.array.antenna_x)).thenReturn(new int[0]);
        when(mResources.getIntArray(R.array.antenna_y)).thenReturn(new int[0]);
        when(mResources.getStringArray(R.array.tag_intent_blocked_app_list))
                .thenReturn(new String[] {"com.android.test"});
        when(mResources.getStringArray(R.array.payment_aid_list))
                .thenReturn(new String[] {"325041592E5359532E4444463031", "A0000000031010"});
        when(NfcProperties.info_antpos_X()).thenReturn(List.of());
        when(NfcProperties.info_antpos_Y()).thenReturn(List.of());
        when(NfcProperties.initialized()).thenReturn(Optional.of(Boolean.TRUE));
        when(NfcProperties.vendor_debug_enabled()).thenReturn(Optional.of(Boolean.TRUE));
        when(NativeNfcManager.getInstance()).thenReturn(mNativeNfcManager);
        when(mPackageManager.getPackageUid(PKG_NAME, 0)).thenReturn(Binder.getCallingUid());
        createNfcService();
    }

    @After
    public void tearDown() {
        if (mStaticMockSession != null) {
            mStaticMockSession.finishMocking();
        }
    }

    private void createNfcService() {
        when(android.nfc.Flags.enableNfcCharging()).thenReturn(true);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_CHARGING))
                .thenReturn(true);
        mNfcService = new NfcService(mApplication, mNfcInjector);
        mLooper.dispatchAll();
        verify(mContentResolver, atLeastOnce())
                .registerContentObserver(
                        any(), anyBoolean(), mContentObserverArgumentCaptor.capture());
        mContentObserver = mContentObserverArgumentCaptor.getValue();
        Assert.assertNotNull(mContentObserver);
        verify(mNfcInjector).makeDeviceHost(mDeviceHostListener.capture());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mGlobalReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_SCREEN_ON)),
                        any(),
                        any());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mManagedProfileReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_MANAGED_PROFILE_ADDED)),
                        any(),
                        any());
        verify(mApplication)
                .registerReceiver(
                        mBroadcastReceiverArgumentCaptor.capture(),
                        argThat(
                                intent ->
                                        intent.hasAction(
                                                UserManager.ACTION_USER_RESTRICTIONS_CHANGED)),
                        any(),
                        any());
        clearInvocations(mDeviceHost, mNfcInjector, mApplication);
    }

    private void createNfcServiceWithoutStatsdUtils() {
        when(mNfcInjector.getStatsdUtils()).thenReturn(mStatsdUtils);
        createNfcService();
    }

    private void enableAndVerify() throws Exception {
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, true);
        mLooper.dispatchAll();
        verify(mDeviceHost).initialize();
        clearInvocations(mDeviceHost, mPreferencesEditor);
    }

    private void disableAndVerify() throws Exception {
        when(mDeviceHost.deinitialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(false);
        mNfcService.mNfcAdapter.disable(true, PKG_NAME);
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, false);
        mLooper.dispatchAll();
        verify(mDeviceHost).deinitialize();
        verify(mNfcDispatcher).resetForegroundDispatch();
        clearInvocations(mDeviceHost, mPreferencesEditor, mNfcDispatcher);
    }

    @Test
    public void testUpdateState_broadcastsStateChangeWithCorrectFlags() throws Exception {
        // Arrange
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);

        // Act
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();

        // Assert
        verify(mApplication, atLeastOnce())
                .sendBroadcastAsUser(mIntentArgumentCaptor.capture(), eq(UserHandle.CURRENT));

        boolean foundStateChangeIntent = false;
        for (Intent intent : mIntentArgumentCaptor.getAllValues()) {
            if (NfcAdapter.ACTION_ADAPTER_STATE_CHANGED.equals(intent.getAction())) {
                foundStateChangeIntent = true;
                int flags = intent.getFlags();
                assertTrue(
                        "Intent should have FLAG_RECEIVER_INCLUDE_BACKGROUND",
                        (flags & Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND) != 0);
                assertTrue(
                        "Intent should have FLAG_RECEIVER_REGISTERED_ONLY_BEFORE_BOOT",
                        (flags & Intent.FLAG_RECEIVER_REGISTERED_ONLY_BEFORE_BOOT) != 0);
            }
        }
        assertTrue("Should have broadcasted ACTION_ADAPTER_STATE_CHANGED", foundStateChangeIntent);
    }

    @Test
    public void testEnable() throws Exception {
        enableAndVerify();
    }

    @Test
    public void testDisable() throws Exception {
        enableAndVerify();
        disableAndVerify();
    }

    private AlarmManager.OnAlarmListener getAutoOffAlarm(long deadline) {
        var listener = ArgumentCaptor.forClass(AlarmManager.OnAlarmListener.class);
        verify(mAlarmManager).setExact(eq(AlarmManager.ELAPSED_REALTIME_WAKEUP),
                eq(deadline), eq("NfcAutoOff"), listener.capture(), any(Handler.class));
        return listener.getValue();
    }

    private AlarmManager.OnAlarmListener enableWithAutoOff(int timeoutMillis) throws Exception {
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(timeoutMillis);
        enableAndVerify();
        return getAutoOffAlarm(timeoutMillis);
    }

    private void notifyAutoOffSettingChanged() {
        var observer = ArgumentCaptor.forClass(ContentObserver.class);
        verify(mContentResolver).registerContentObserver(
                eq(Settings.Global.getUriFor(Settings.Global.NFC_AUTO_OFF)), eq(false),
                observer.capture());
        observer.getValue().onChange(false);
    }

    @Test
    public void testAutoOffAcrossUsers() throws Exception {
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(15_000);
        BroadcastReceiver receiver = mGlobalReceiver.getValue();
        receiver.onReceive(mApplication,
                new Intent(Intent.ACTION_USER_SWITCHED).putExtra(Intent.EXTRA_USER_HANDLE, 10));
        assertEquals(10, mNfcService.getUserId());
        enableAndVerify();
        var alarm = getAutoOffAlarm(15_000);
        clearInvocations(mAlarmManager);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(10_000L);
        receiver.onReceive(mApplication,
                new Intent(Intent.ACTION_USER_SWITCHED).putExtra(Intent.EXTRA_USER_HANDLE, 11));
        assertEquals(11, mNfcService.getUserId());
        verify(mAlarmManager, never()).cancel(alarm);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        when(mDeviceHost.deinitialize()).thenReturn(true);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost).deinitialize();
        assertEquals(NfcAdapter.STATE_OFF, mNfcService.mState.get());
    }

    @Test
    public void testLateAutoOffAfterReenable() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        mNfcService.onHostCardEmulationActivated(1);
        // The controller shuts down without reporting the end of the session.
        disableAndVerify();
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(14_000L);
        enableAndVerify();
        getAutoOffAlarm(29_000);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost, never()).deinitialize();
    }

    @Test
    public void testAutoOffAfterTagDisconnects() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        mNfcService.onTagConnectionChanged(true);
        mLooper.dispatchAll();
        verify(mAlarmManager).cancel(alarm);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(20_000L);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mDeviceHost, never()).deinitialize();

        mNfcService.onTagConnectionChanged(false);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(22_000L);
        mLooper.dispatchAll();
        getAutoOffAlarm(35_000);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(34_000L);
        // Discovery without a selected tag does not start a connection.
        mNfcService.onTagRfDiscovered(true);
        mNfcService.onTagRfDiscovered(false);
        mLooper.dispatchAll();
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(35_000L);
        when(mDeviceHost.deinitialize()).thenReturn(true);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost).deinitialize();
    }

    @Test
    public void testAutoOffAfterLastReaderDisconnects() throws Exception {
        enableAndVerify();
        mNfcService.onEeListenActivated(true);
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(15_000);
        notifyAutoOffSettingChanged();
        mNfcService.onHostCardEmulationActivated(1);
        mNfcService.onHostCardEmulationDeactivated(1);
        mLooper.dispatchAll();
        verifyNoMoreInteractions(mAlarmManager);

        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        mNfcService.onEeListenActivated(false);
        mLooper.dispatchAll();
        getAutoOffAlarm(30_000);
    }

    @Test
    public void testTapDuringAutoOffOemCallback() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        registerOemDisableCallback(() -> {
            mNfcService.onHostCardEmulationActivated(1);
            mNfcService.onHostCardEmulationDeactivated(1);
            return true;
        });
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        mLooper.dispatchAll();
        getAutoOffAlarm(30_000);
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost, never()).deinitialize();
    }

    @Test
    public void testManualOffOnWhileAutoOffIsQueued() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        // Let preference writes take effect before their adapter tasks execute.
        doAnswer(call -> {
            boolean on = call.getArgument(1);
            when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(on);
            return mPreferencesEditor;
        }).when(mPreferencesEditor).putBoolean(eq(PREF_NFC_ON), anyBoolean());
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        mNfcService.mNfcAdapter.disable(true, PKG_NAME);
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost).deinitialize();
        assertEquals(NfcAdapter.STATE_ON, mNfcService.mState.get());
    }

    @Test
    public void testTemporaryDisableDoesNotPersistAutoOff() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        mNfcService.mNfcAdapter.disable(false, PKG_NAME);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mDeviceHost).deinitialize();
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        assertEquals(NfcAdapter.STATE_OFF, mNfcService.mState.get());
    }

    @Test
    public void testAutoOffSettingChangedWhileEnabled() throws Exception {
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(0);
        enableAndVerify();
        verifyNoMoreInteractions(mAlarmManager);
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(30_000);
        notifyAutoOffSettingChanged();
        var alarm = getAutoOffAlarm(30_000);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(25_000L);
        notifyAutoOffSettingChanged(); // The timeout is unchanged.
        verifyNoMoreInteractions(mAlarmManager);

        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(0);
        notifyAutoOffSettingChanged();
        verify(mAlarmManager).cancel(alarm);
    }

    private INfcOemExtensionCallback registerOemDisableCallback(BooleanSupplier allowDisable)
            throws Exception {
        var callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        doAnswer(call -> {
            ResultReceiver receiver = call.getArgument(0);
            receiver.send(allowDisable.getAsBoolean() ? 1 : 0, null);
            return null;
        }).when(callback).onDisable(any());
        return callback;
    }

    @Test
    public void testManualDisableVetoKeepsAutoOffDeadline() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        var callback = registerOemDisableCallback(() -> false);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(10_000L);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(false);
        mNfcService.mNfcAdapter.disable(true, PKG_NAME);
        mLooper.dispatchAll();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, false);
        assertEquals(NfcAdapter.STATE_ON, mNfcService.mState.get());
        verifyNoMoreInteractions(mAlarmManager);

        mNfcService.mNfcAdapter.unregisterOemExtensionCallback(callback);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mDeviceHost).deinitialize();
        assertEquals(NfcAdapter.STATE_OFF, mNfcService.mState.get());
    }

    @Test
    public void testAutoOffRetriesAfterOemVeto() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        var allowDisable = new AtomicBoolean(false);
        var callback = registerOemDisableCallback(allowDisable::get);
        var wakeLock = mock(PowerManager.WakeLock.class);
        when(mPowerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nfc:AutoOff"))
                .thenReturn(wakeLock);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        verify(wakeLock).acquire(anyLong());
        mLooper.dispatchAll();
        InOrder order = inOrder(callback, wakeLock);
        order.verify(callback).onDisable(any());
        order.verify(wakeLock).release();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        verify(callback, never()).onDisableStarted();
        verify(callback).onDisableFinished(NfcOemExtension.STATUS_UNKNOWN_ERROR);
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost, never()).deinitialize();

        allowDisable.set(true);
        when(mDeviceHost.deinitialize()).thenReturn(true);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(30_000L);
        getAutoOffAlarm(30_000).onAlarm();
        mLooper.dispatchAll();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost).deinitialize();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        order.verify(callback).onDisable(any());
        order.verify(callback).onDisableStarted();
        order.verify(callback).onDisableFinished(NfcOemExtension.STATUS_OK);
    }

    @Test
    public void testAutoOffSettingChangedWhileAlarmIsQueued() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        var callback = registerOemDisableCallback(() -> true);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        // The worker runs before the setting observer is notified.
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(30_000);
        mLooper.dispatchAll();
        getAutoOffAlarm(45_000);
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost, never()).deinitialize();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        verify(callback, never()).onDisable(any());
        verify(callback, never()).onDisableFinished(anyInt());
    }

    @Test
    public void testAutoOffDisabledDuringOemCallback() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        var callback = registerOemDisableCallback(() -> {
            when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(0);
            return true;
        });
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(callback).onDisable(any());
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost, never()).deinitialize();
    }

    @Test
    public void testAutoOffResumesAfterRestrictionLifted() throws Exception {
        var alarm = enableWithAutoOff(15_000);
        when(mNfcInjector.getElapsedSinceBootMillis()).thenReturn(15_000L);
        when(mUserRestrictions.getBoolean(UserManager.DISALLOW_CHANGE_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(true);
        alarm.onAlarm();
        mLooper.dispatchAll();
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, false);
        verify(mDeviceHost, never()).deinitialize();

        when(mUserRestrictions.getBoolean(UserManager.DISALLOW_CHANGE_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(false);
        mBroadcastReceiverArgumentCaptor.getValue().onReceive(mApplication,
                new Intent(UserManager.ACTION_USER_RESTRICTIONS_CHANGED));
        getAutoOffAlarm(30_000);
    }

    @Test
    public void testEnable_clearsObjectMaps() throws Exception {
        // Add mock objects to object maps
        Object mockObject = new Object();
        mNfcService.mObjectMap.put(1, mockObject);
        mNfcService.mTagObjectMap.put(1, mockObject);

        // Enable NFC
        enableAndVerify();

        // Verify that object maps are cleared
        assertTrue("mObjectMap should be cleared on enable", mNfcService.mObjectMap.isEmpty());
        assertTrue(
                "mTagObjectMap should be cleared on enable", mNfcService.mTagObjectMap.isEmpty());
    }

    @Test
    public void testDisable_disconnectsTagsAndClearsMaps() throws Exception {
        // Enable NFC first
        enableAndVerify();

        // Add a mock TagEndpoint to the object map
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        mNfcService.mTagObjectMap.put(1, new Object());

        // Disable NFC
        disableAndVerify();

        // Verify that disconnect was called on the tag endpoint
        verify(mockTagEndpoint).disconnect();

        // Verify that object maps are cleared
        assertTrue("mObjectMap should be cleared on disable", mNfcService.mObjectMap.isEmpty());
        assertTrue(
                "mTagObjectMap should be cleared on disable", mNfcService.mTagObjectMap.isEmpty());
    }

    @Test
    public void testStopPresenceChecking_withReaderMode_callsOnTagLost() throws Exception {
        // Set up reader mode with a callback
        NfcService.ReaderModeParams readerParams = mNfcService.new ReaderModeParams();
        readerParams.callback = mock(android.nfc.IAppCallback.class);
        mNfcService.mReaderModeParams = readerParams;

        // Add a mock tag to the tag object map and a mock endpoint to object map
        Tag mockTag = mock(Tag.class);
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        mNfcService.mTagObjectMap.put(1, mockTag);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);

        mNfcService.StopPresenceChecking(false);

        // Verify that onTagLost was called on the reader mode callback
        verify(readerParams.callback).onTagLost(mockTag);
        // Verify that the tag object map is cleared
        assertTrue(mNfcService.mTagObjectMap.isEmpty());
    }

    @Test
    public void testStopPresenceChecking_withGestureMode_callsOnTagLost() throws Exception {
        // Register gesture callback
        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        mNfcService.mNfcAdapter.registerGestureExchangeCallback(gestureCallback);

        // Simulate gesture tag connected
        java.lang.reflect.Field field = NfcService.class.getDeclaredField("mGestureTagConnected");
        field.setAccessible(true);
        field.set(mNfcService, true);

        // Add a mock tag to the tag object map and a mock endpoint to object map
        Tag mockTag = mock(Tag.class);
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        mNfcService.mTagObjectMap.put(1, mockTag);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);

        mNfcService.StopPresenceChecking(false);

        // Verify that onTagLost was called on the gesture callback
        verify(gestureCallback).onTagLost(mockTag);
        // Verify that the tag object map is cleared
        assertTrue(mNfcService.mTagObjectMap.isEmpty());
        // Verify mGestureTagConnected is reset
        assertFalse((Boolean) field.get(mNfcService));
    }

    @Test
    public void testEnable_noHceCapability_doesNotCrash() throws Exception {
        // Set up mocks to simulate a device without HCE capability.
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))
                .thenReturn(false);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION_NFCF))
                .thenReturn(false);

        // Create a new NfcService instance with the updated mock configuration.
        // This will create an NfcService with mIsHceCapable = false, and
        // mCardEmulationManager will be null.
        createNfcService();

        // Mock dependencies required for the enable() flow.
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);

        // Execute the enable operation.
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();

        // Verify that the NFC stack initialization proceeds without crashing.
        // The primary goal of this test is to ensure no NullPointerException is thrown
        // when mCardEmulationManager is null.
        verify(mDeviceHost).initialize();
    }

    @Test
    public void testEnable_WheOemExtensionEnabledAndNotInitialized() throws Exception {
        when(mDeviceConfigFacade.getEnableOemExtension()).thenReturn(true);
        when(NfcProperties.initialized()).thenReturn(Optional.of(Boolean.FALSE));

        createNfcService();

        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        verify(mPreferencesEditor, never()).putBoolean(PREF_NFC_ON, true);
        mLooper.dispatchAll();
        verify(mDeviceHost, never()).initialize();
    }

    @Test
    public void testBootupWithNfcOn() throws Exception {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mNfcInjector.getAutoOffTimeoutMillis()).thenReturn(15_000);
        mNfcService = new NfcService(mApplication, mNfcInjector);
        mLooper.dispatchAll();
        verify(mNfcInjector).makeDeviceHost(mDeviceHostListener.capture());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mGlobalReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_SCREEN_ON)),
                        any(),
                        any());
        verify(mDeviceHost).initialize();
        getAutoOffAlarm(15_000);
    }

    @Test
    public void testBootupWithNfcOn_WhenOemExtensionEnabled() throws Exception {
        when(mDeviceConfigFacade.getEnableOemExtension()).thenReturn(true);
        createNfcService();

        verifyNoMoreInteractions(mDeviceHost);
    }

    @Test
    public void testBootupWithNfcOn_WhenOemExtensionEnabled_ThenAllowBoot() throws Exception {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        when(mResources.getBoolean(R.bool.enable_oem_extension)).thenReturn(true);
        createNfcService();

        mNfcService.mNfcAdapter.triggerInitialization();
        mLooper.dispatchAll();
        verify(mDeviceHost).initialize();
    }

    @Test
    public void testSetObserveMode_nfcDisabled() throws Exception {
        mNfcService.mNfcAdapter.disable(true, PKG_NAME);

        Assert.assertFalse(mNfcService.mNfcAdapter.setObserveMode(true, PKG_NAME));
    }

    @Test
    public void testIsObserveModeEnabled_nfcDisabled() throws Exception {
        mNfcService.mNfcAdapter.disable(true, PKG_NAME);

        Assert.assertFalse(mNfcService.mNfcAdapter.isObserveModeEnabled());
    }

    @Test
    public void testIsObserveModeSupported_nfcDisabled() throws Exception {
        mNfcService.mNfcAdapter.disable(true, PKG_NAME);

        Assert.assertFalse(mNfcService.mNfcAdapter.isObserveModeSupported());
    }

    @Test
    public void testEnableNfc_changeStateRestricted() throws Exception {
        when(mUserRestrictions.getBoolean(
                        UserManager.DISALLOW_CHANGE_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(true);
        Exception exception =
                assertThrows(
                        SecurityException.class,
                        () -> {
                            mNfcService.mNfcAdapter.enable(PKG_NAME);
                        });
        assertEquals("Change nfc state by system app is not allowed!", exception.getMessage());
        assert (mNfcService.mState.get() == NfcAdapter.STATE_OFF);
    }

    @Test
    public void testDisableNfc_changeStateRestricted() throws Exception {
        enableAndVerify();
        when(mUserRestrictions.getBoolean(
                        UserManager.DISALLOW_CHANGE_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(true);
        Exception exception =
                assertThrows(
                        SecurityException.class,
                        () -> {
                            mNfcService.mNfcAdapter.disable(true, PKG_NAME);
                        });
        assertEquals("Change nfc state by system app is not allowed!", exception.getMessage());
        assert (mNfcService.mState.get() == NfcAdapter.STATE_ON);
    }

    @Test
    public void testHandlerResumePolling() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        handler.handleMessage(handler.obtainMessage(NfcService.MSG_RESUME_POLLING));
        verify(mNfcManagerRegisterer).register(mIBinderArgumentCaptor.capture());
        Assert.assertNotNull(mIBinderArgumentCaptor.getValue());
        Assert.assertFalse(handler.hasMessages(NfcService.MSG_RESUME_POLLING));
        Assert.assertEquals(mIBinderArgumentCaptor.getValue(), mNfcService.mNfcAdapter);
    }

    @Test
    public void testHandlerRoute_Aid() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_ROUTE_AID);
        msg.arg1 = 1;
        msg.arg2 = 2;
        msg.obj = "test";
        handler.handleMessage(msg);
        verify(mDeviceHost).routeAid(any(), anyInt(), anyInt(), anyInt());
    }

    @Test
    public void testHandlerUnRoute_Aid() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_UNROUTE_AID);
        msg.obj = "test";
        handler.handleMessage(msg);
        verify(mDeviceHost).unrouteAid(any());
    }

    @Test
    public void testGetAntennaInfo_NoneSet() throws Exception {
        enableAndVerify();
        NfcAntennaInfo nfcAntennaInfo = mNfcService.mNfcAdapter.getNfcAntennaInfo();
        assertThat(nfcAntennaInfo).isNotNull();
        assertThat(nfcAntennaInfo.getDeviceWidth()).isEqualTo(0);
        assertThat(nfcAntennaInfo.getDeviceHeight()).isEqualTo(0);
        assertThat(nfcAntennaInfo.isDeviceFoldable()).isEqualTo(false);
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas()).isEmpty();
    }

    @Test
    public void testGetAntennaInfo_ReadFromResources() throws Exception {
        enableAndVerify();
        when(mResources.getIntArray(R.array.antenna_x)).thenReturn(ANTENNA_POS_X);
        when(mResources.getIntArray(R.array.antenna_y)).thenReturn(ANTENNA_POS_Y);
        when(mResources.getInteger(R.integer.device_width)).thenReturn(ANTENNA_DEVICE_WIDTH);
        when(mResources.getInteger(R.integer.device_height)).thenReturn(ANTENNA_DEVICE_HEIGHT);
        when(mResources.getBoolean(R.bool.device_foldable)).thenReturn(ANTENNA_DEVICE_FOLDABLE);
        NfcAntennaInfo nfcAntennaInfo = mNfcService.mNfcAdapter.getNfcAntennaInfo();
        assertThat(nfcAntennaInfo).isNotNull();
        assertThat(nfcAntennaInfo.getDeviceWidth()).isEqualTo(ANTENNA_DEVICE_WIDTH);
        assertThat(nfcAntennaInfo.getDeviceHeight()).isEqualTo(ANTENNA_DEVICE_HEIGHT);
        assertThat(nfcAntennaInfo.isDeviceFoldable()).isEqualTo(ANTENNA_DEVICE_FOLDABLE);
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas()).isNotEmpty();
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas().get(0).getLocationX())
                .isEqualTo(ANTENNA_POS_X[0]);
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas().get(0).getLocationY())
                .isEqualTo(ANTENNA_POS_Y[0]);
    }

    @Test
    public void testGetAntennaInfo_ReadFromSysProp() throws Exception {
        enableAndVerify();
        when(NfcProperties.info_antpos_X())
                .thenReturn(Arrays.stream(ANTENNA_POS_X).boxed().toList());
        when(NfcProperties.info_antpos_Y())
                .thenReturn(Arrays.stream(ANTENNA_POS_Y).boxed().toList());
        when(NfcProperties.info_antpos_device_width())
                .thenReturn(Optional.of(ANTENNA_DEVICE_WIDTH));
        when(NfcProperties.info_antpos_device_height())
                .thenReturn(Optional.of(ANTENNA_DEVICE_HEIGHT));
        when(NfcProperties.info_antpos_device_foldable())
                .thenReturn(Optional.of(ANTENNA_DEVICE_FOLDABLE));
        NfcAntennaInfo nfcAntennaInfo = mNfcService.mNfcAdapter.getNfcAntennaInfo();
        assertThat(nfcAntennaInfo).isNotNull();
        assertThat(nfcAntennaInfo.getDeviceWidth()).isEqualTo(ANTENNA_DEVICE_WIDTH);
        assertThat(nfcAntennaInfo.getDeviceHeight()).isEqualTo(ANTENNA_DEVICE_HEIGHT);
        assertThat(nfcAntennaInfo.isDeviceFoldable()).isEqualTo(ANTENNA_DEVICE_FOLDABLE);
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas()).isNotEmpty();
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas().get(0).getLocationX())
                .isEqualTo(ANTENNA_POS_X[0]);
        assertThat(nfcAntennaInfo.getAvailableNfcAntennas().get(0).getLocationY())
                .isEqualTo(ANTENNA_POS_Y[0]);
    }

    @Test
    public void testHandlerMsgRegisterT3tIdentifier() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_REGISTER_T3T_IDENTIFIER);
        msg.obj = "test".getBytes();
        handler.handleMessage(msg);
        verify(mDeviceHost).disableDiscovery();
        verify(mDeviceHost).registerT3tIdentifier(any());
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
        Message msgDeregister = handler.obtainMessage(NfcService.MSG_DEREGISTER_T3T_IDENTIFIER);
        msgDeregister.obj = "test".getBytes();
        handler.handleMessage(msgDeregister);
        verify(mDeviceHost, times(2)).disableDiscovery();
        verify(mDeviceHost, times(2)).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testHandlerMsgCommitRouting() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_COMMIT_ROUTING);
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        handler.handleMessage(msg);
        verify(mDeviceHost, never()).commitRouting();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        NfcDiscoveryParameters nfcDiscoveryParameters = mock(NfcDiscoveryParameters.class);
        when(nfcDiscoveryParameters.shouldEnableDiscovery()).thenReturn(true);
        mNfcService.mCurrentDiscoveryParameters = nfcDiscoveryParameters;
        handler.handleMessage(msg);
        verify(mDeviceHost).commitRouting();
    }

    @Test
    public void testHandlerMsgMockNdef() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_MOCK_NDEF);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        msg.obj = ndefMessage;
        handler.handleMessage(msg);
        verify(mNfcDispatcher).dispatchTag(any());
    }

    @Test
    public void testInitSoundPool_End() {
        mNfcService.playSound(SOUND_END);

        verify(mSoundPool, never())
                .play(
                        mSoundCaptor.capture(),
                        anyFloat(),
                        anyFloat(),
                        anyInt(),
                        anyInt(),
                        anyFloat());
        mNfcService.mSoundPool = mSoundPool;
        mNfcService.playSound(SOUND_END);
        verify(mSoundPool, atLeastOnce())
                .play(
                        mSoundCaptor.capture(),
                        anyFloat(),
                        anyFloat(),
                        anyInt(),
                        anyInt(),
                        anyFloat());
        Integer value = mSoundCaptor.getValue();
        Assert.assertEquals(mNfcService.mEndSound, (int) value);
    }

    @Test
    public void testInitSoundPool_Error() {
        mNfcService.playSound(SOUND_ERROR);

        verify(mSoundPool, never())
                .play(
                        mSoundCaptor.capture(),
                        anyFloat(),
                        anyFloat(),
                        anyInt(),
                        anyInt(),
                        anyFloat());
        mNfcService.mSoundPool = mSoundPool;
        mNfcService.playSound(SOUND_ERROR);
        verify(mSoundPool, atLeastOnce())
                .play(
                        mSoundCaptor.capture(),
                        anyFloat(),
                        anyFloat(),
                        anyInt(),
                        anyInt(),
                        anyFloat());
        Integer value = mSoundCaptor.getValue();
        Assert.assertEquals(mNfcService.mErrorSound, (int) value);
    }

    @Test
    public void testReleaseSoundPool() {
        mNfcService.mSoundPool = mSoundPool;
        mNfcService.releaseSoundPool();
        Assert.assertNull(mNfcService.mSoundPool);
    }

    @Test
    public void testMsg_Rf_Field_Activated() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_RF_FIELD_ACTIVATED);
        List<String> userlist = new ArrayList<>();
        userlist.add("com.android.nfc");
        mNfcService.mNfcEventInstalledPackages.put(1, userlist);
        mNfcService.mIsSecureNfcEnabled = true;
        mNfcService.mIsRequestUnlockShowed.set(false);
        when(mNfcInjector.isDeviceLocked()).thenReturn(true);
        handler.handleMessage(msg);
        mLooper.dispatchAll();
        verify(mApplication)
                .sendBroadcastAsUser(
                        mIntentArgumentCaptor.capture(),
                        any(),
                        isNull(),
                        mBundleArgumentCaptor.capture());
        Intent intent = mIntentArgumentCaptor.getValue();
        Assert.assertNotNull(intent);
        Assert.assertEquals(NfcService.ACTION_RF_FIELD_ON_DETECTED, intent.getAction());
        Bundle bundle = mBundleArgumentCaptor.getValue();
        Assert.assertNotNull(bundle);
        Assert.assertEquals(RF_FIELD_ON_OFF_BROADCAST_OPTIONS, bundle);
        verify(mApplication).sendBroadcast(mIntentArgumentCaptor.capture());
        intent = mIntentArgumentCaptor.getValue();
        Assert.assertEquals(NfcAdapter.ACTION_REQUIRE_UNLOCK_FOR_NFC, intent.getAction());
    }

    @Test
    public void testSendRequireUnlockIntent_Concurrent() throws InterruptedException {
        mNfcService.mIsSecureNfcEnabled = true;
        mNfcService.mIsRequestUnlockShowed.set(false);
        when(mNfcInjector.isDeviceLocked()).thenReturn(true);

        int numThreads = 10;
        Thread[] threads = new Thread[numThreads];
        CyclicBarrier barrier = new CyclicBarrier(numThreads);

        for (int i = 0; i < numThreads; i++) {
            threads[i] =
                    new Thread(
                            () -> {
                                try {
                                    barrier.await(); // Wait for all threads to be ready
                                    mNfcService.sendRequireUnlockIntent();
                                } catch (Exception e) {
                                    // Ignore
                                }
                            });
            threads[i].start();
        }

        for (int i = 0; i < numThreads; i++) {
            threads[i].join(); // Wait for all threads to finish
        }

        // Verify that the broadcast was sent exactly once
        verify(mApplication, times(1)).sendBroadcast(mIntentArgumentCaptor.capture());
        Assert.assertEquals(
                NfcAdapter.ACTION_REQUIRE_UNLOCK_FOR_NFC,
                mIntentArgumentCaptor.getValue().getAction());
    }

    @Test
    public void testMsg_Rf_Field_Deactivated() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_RF_FIELD_DEACTIVATED);
        List<String> userlist = new ArrayList<>();
        userlist.add("com.android.nfc");
        mNfcService.mNfcEventInstalledPackages.put(1, userlist);
        handler.handleMessage(msg);
        mLooper.dispatchAll();
        verify(mApplication)
                .sendBroadcastAsUser(
                        mIntentArgumentCaptor.capture(),
                        any(),
                        isNull(),
                        mBundleArgumentCaptor.capture());
        Intent intent = mIntentArgumentCaptor.getValue();
        Assert.assertNotNull(intent);
        Assert.assertEquals(NfcService.ACTION_RF_FIELD_OFF_DETECTED, intent.getAction());
        Bundle bundle = mBundleArgumentCaptor.getValue();
        Assert.assertNotNull(bundle);
        Assert.assertEquals(RF_FIELD_ON_OFF_BROADCAST_OPTIONS, bundle);
    }

    @Test
    public void testMsg_Tag_Debounce() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_TAG_DEBOUNCE);
        handler.handleMessage(msg);
        Assert.assertEquals(INVALID_NATIVE_HANDLE, mNfcService.mDebounceTagNativeHandle);
    }

    @Test
    public void testMsg_Apply_Screen_State() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_APPLY_SCREEN_STATE);
        msg.obj = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        handler.handleMessage(msg);
        mLooper.dispatchAll();
        verify(mDeviceHost).doSetScreenState(anyInt(), anyBoolean());
    }

    @Test
    public void testMsg_Transaction_Event_Cardemulation_Occurred() {
        CardEmulationManager cardEmulationManager = mock(CardEmulationManager.class);
        when(cardEmulationManager.getRegisteredAidCategory(anyString()))
                .thenReturn(CardEmulation.CATEGORY_PAYMENT);
        mNfcService.mCardEmulationManager = cardEmulationManager;
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_TRANSACTION_EVENT);
        byte[][] data = {
            NfcService.hexStringToBytes("F00102030405"),
            NfcService.hexStringToBytes("02FE00010002"),
            NfcService.hexStringToBytes("03000000")
        };
        msg.obj = data;
        handler.handleMessage(msg);
        mLooper.dispatchAll();
        verify(mStatsdUtils).setCardEmulationEventCategory(CardEmulation.CATEGORY_PAYMENT);
        verify(mStatsdUtils)
                .logCardEmulationOffhostEvent(
                        new String(
                                NfcService.hexStringToBytes("03000000"), StandardCharsets.UTF_8));
    }

    @Test
    public void testMsg_Transaction_Event() throws RemoteException {
        CardEmulationManager cardEmulationManager = mock(CardEmulationManager.class);
        when(cardEmulationManager.getRegisteredAidCategory(anyString()))
                .thenReturn(CardEmulation.CATEGORY_PAYMENT);
        mNfcService.mCardEmulationManager = cardEmulationManager;
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_TRANSACTION_EVENT);
        byte[][] data = {
            NfcService.hexStringToBytes("F00102030405"),
            NfcService.hexStringToBytes("02FE00010002"),
            NfcService.hexStringToBytes("03000000")
        };
        msg.obj = data;
        List<String> userlist = new ArrayList<>();
        userlist.add("com.android.nfc");
        mNfcService.mNfcEventInstalledPackages.put(1, userlist);
        ISecureElementService iSecureElementService = mock(ISecureElementService.class);
        IBinder iBinder = mock(IBinder.class);
        when(iSecureElementService.asBinder()).thenReturn(iBinder);
        boolean[] nfcAccess = {true};
        when(iSecureElementService.isNfcEventAllowed(anyString(), any(), any(), anyInt()))
                .thenReturn(nfcAccess);
        when(mNfcInjector.connectToSeService()).thenReturn(iSecureElementService);
        handler.handleMessage(msg);
        mLooper.dispatchAll();
        verify(mApplication)
                .sendBroadcastAsUser(mIntentArgumentCaptor.capture(), any(), any(), any());
    }

    @Test
    public void testMsg_Preferred_Payment_Changed()
            throws RemoteException, PackageManager.NameNotFoundException {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_PREFERRED_PAYMENT_CHANGED);
        msg.obj = 1;
        List<String> packagesList = new ArrayList<>();
        packagesList.add("com.android.nfc");
        packagesList.add("com.sample.nfc");
        mNfcService.mNfcPreferredPaymentChangedInstalledPackages.put(1, packagesList);
        ISecureElementService iSecureElementService = mock(ISecureElementService.class);
        IBinder iBinder = mock(IBinder.class);
        when(iSecureElementService.asBinder()).thenReturn(iBinder);
        when(iSecureElementService.getReaders()).thenReturn(new String[] {"com.android.nfc"});
        when(iSecureElementService.isNfcEventAllowed(anyString(), isNull(), any(), anyInt()))
                .thenReturn(new boolean[] {true});
        boolean[] nfcAccess = {true};
        when(iSecureElementService.isNfcEventAllowed(anyString(), any(), any(), anyInt()))
                .thenReturn(nfcAccess);
        when(mNfcInjector.connectToSeService()).thenReturn(iSecureElementService);
        PackageInfo info = mock(PackageInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.flags = 1;
        info.applicationInfo = applicationInfo;
        when(mPackageManager.getPackageInfo(anyString(), anyInt())).thenReturn(info);
        handler.handleMessage(msg);
        mLooper.dispatchAll();
        verify(mApplication, times(2)).sendBroadcastAsUser(mIntentArgumentCaptor.capture(), any());
        Intent intent = mIntentArgumentCaptor.getValue();
        Assert.assertEquals(ACTION_PREFERRED_PAYMENT_CHANGED, intent.getAction());
    }

    @Test
    public void testMSG_NDEF_TAG() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        handler.handleMessage(msg);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
    }

    @Test
    public void testMsg_Ndef_Tag_Wlc_Enabled() {
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        when(tagEndpoint.getUid())
                .thenReturn(NfcService.hexStringToBytes("0x040000010100000000000000"));
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.getHandle()).thenReturn(1);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        mNfcService.mIsWlcEnabled = true;
        mNfcService.mIsRWCapable = true;
        handler.handleMessage(msg);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        ArgumentCaptor<Tag> tagCaptor = ArgumentCaptor.forClass(Tag.class);
        verify(mNfcDispatcher).dispatchTag(tagCaptor.capture());
        Tag tag = tagCaptor.getValue();
        Assert.assertNotNull(tag);
        Assert.assertEquals("android.nfc.tech.Ndef", tag.getTechList()[0]);
    }

    @Test
    public void testMsg_Clear_Routing_Table() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_CLEAR_ROUTING_TABLE);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        msg.obj = 1;
        handler.handleMessage(msg);
        ArgumentCaptor<Integer> flagCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(mDeviceHost).clearRoutingEntry(flagCaptor.capture());
        int flag = flagCaptor.getValue();
        Assert.assertEquals(1, flag);
    }

    @Test
    public void testMsg_Update_Isodep_Protocol_Route() {
        Handler handler = mNfcService.getHandler();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_UPDATE_ISODEP_PROTOCOL_ROUTE);
        msg.obj = 1;
        handler.handleMessage(msg);
        ArgumentCaptor<Integer> flagCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(mDeviceHost).setIsoDepProtocolRoute(flagCaptor.capture());
        int flag = flagCaptor.getValue();
        Assert.assertEquals(1, flag);
    }

    @Test
    public void testMsg_Update_Technology_Abf_Route() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        Message msg = handler.obtainMessage(NfcService.MSG_UPDATE_TECHNOLOGY_ABF_ROUTE);
        msg.arg1 = 1;
        msg.arg2 = 2;
        handler.handleMessage(msg);
        ArgumentCaptor<Integer> flagCaptor = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> flagCaptor2 = ArgumentCaptor.forClass(Integer.class);
        verify(mDeviceHost).setTechnologyABFRoute(flagCaptor.capture(), flagCaptor2.capture());
        int flag = flagCaptor.getValue();
        Assert.assertEquals(1, flag);
        int flag2 = flagCaptor2.getValue();
        Assert.assertEquals(2, flag2);
    }

    @Test
    public void testDirectBootAware_migrationForUser0() throws Exception {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        // Ensure migration is not marked as complete
        when(mPreferences.getBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean()))
                .thenReturn(false);

        mNfcService = new NfcService(mApplication, mNfcInjector);
        mLooper.dispatchAll();
        verify(mNfcInjector).makeDeviceHost(mDeviceHostListener.capture());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mGlobalReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_USER_UNLOCKED)),
                        any(),
                        any());
        verify(mDeviceHost).initialize();

        clearInvocations(mApplication, mPreferences, mPreferencesEditor);
        Context ceContext = mock(Context.class);
        when(mApplication.createCredentialProtectedStorageContext()).thenReturn(ceContext);
        when(ceContext.getSharedPreferences(anyString(), anyInt())).thenReturn(mPreferences);
        doAnswer(
                        (Answer<Map<String, ?>>)
                                invocation -> {
                                    Map<String, Object> prefMap = Map.of(PREF_NFC_ON, true);
                                    return prefMap;
                                })
                .when(mPreferences)
                .getAll();
        when(mApplication.moveSharedPreferencesFrom(ceContext, NfcService.PREF)).thenReturn(true);
        when(mApplication.moveSharedPreferencesFrom(ceContext, NfcService.PREF_TAG_APP_LIST))
                .thenReturn(true);

        // Create an intent for the primary user (user 0)
        Intent intent = new Intent(Intent.ACTION_USER_UNLOCKED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, 0);
        mGlobalReceiver.getValue().onReceive(mApplication, intent);

        // Verify that migration logic was triggered
        verify(mApplication).moveSharedPreferencesFrom(ceContext, NfcService.PREF);
        verify(mApplication).getSharedPreferences(eq(NfcService.PREF), anyInt());
        verify(mPreferences).edit();
        verify(mPreferencesEditor).putBoolean(NfcService.PREF_MIGRATE_TO_DE_COMPLETE, true);
        verify(mPreferencesEditor).apply();
    }

    @Test
    public void testDirectBootAware_noMigrationForSecondaryUser() throws Exception {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        // Ensure migration is not marked as complete
        when(mPreferences.getBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean()))
                .thenReturn(false);

        mNfcService = new NfcService(mApplication, mNfcInjector);
        mLooper.dispatchAll();
        verify(mNfcInjector).makeDeviceHost(mDeviceHostListener.capture());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mGlobalReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_USER_UNLOCKED)),
                        any(),
                        any());
        verify(mDeviceHost).initialize();

        clearInvocations(mApplication, mPreferences, mPreferencesEditor);

        // Create an intent for a secondary user
        Intent intent = new Intent(Intent.ACTION_USER_UNLOCKED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, 10); // Non-primary user
        mGlobalReceiver.getValue().onReceive(mApplication, intent);

        // Verify migration logic is NOT triggered
        verify(mApplication, never()).moveSharedPreferencesFrom(any(), anyString());
        verify(mPreferencesEditor, never())
                .putBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean());
    }

    @Test
    public void testDirectBootAware_migrationSkippedIfComplete() throws Exception {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        // Setup: migration is already complete
        when(mPreferences.getBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean()))
                .thenReturn(true);

        mNfcService = new NfcService(mApplication, mNfcInjector);
        mLooper.dispatchAll();
        verify(mNfcInjector).makeDeviceHost(mDeviceHostListener.capture());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mGlobalReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_USER_UNLOCKED)),
                        any(),
                        any());
        verify(mDeviceHost).initialize();

        clearInvocations(mApplication, mPreferences, mPreferencesEditor);

        // Create an intent for the primary user
        Intent intent = new Intent(Intent.ACTION_USER_UNLOCKED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, 0);
        mGlobalReceiver.getValue().onReceive(mApplication, intent);

        // Verify migration logic is NOT triggered
        verify(mApplication, never()).moveSharedPreferencesFrom(any(), anyString());
        verify(mPreferencesEditor, never())
                .putBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean());
    }

    @Test
    public void testDirectBootAware_migrationForUser0_NfcOffInCE() throws Exception {
        // Initial boot: NFC is ON
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        when(mPreferences.getBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean()))
                .thenReturn(false);
        when(mPreferences.getBoolean(eq(NfcService.PREF_FIRST_BOOT), anyBoolean()))
                .thenReturn(true);
        when(mDeviceHost.initialize()).thenReturn(true);

        // We need to control getSharedPreferences return values.
        SharedPreferences dePreferences = mock(SharedPreferences.class);
        SharedPreferences.Editor deEditor = mock(SharedPreferences.Editor.class);
        when(dePreferences.edit()).thenReturn(deEditor);
        when(dePreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(false);
        when(dePreferences.getBoolean(eq(NfcService.PREF_MIGRATE_TO_DE_COMPLETE), anyBoolean()))
                .thenReturn(true);

        // Override stubbing for Instance 2 boot
        when(mApplication.getSharedPreferences(eq(NfcService.PREF), anyInt()))
                .thenReturn(mPreferences);

        mNfcService = new NfcService(mApplication, mNfcInjector);
        mLooper.dispatchAll();

        // Override stubbing again for post-migration
        when(mApplication.getSharedPreferences(eq(NfcService.PREF), anyInt()))
                .thenReturn(dePreferences);
        verify(mNfcInjector).makeDeviceHost(mDeviceHostListener.capture());
        verify(mApplication)
                .registerReceiverForAllUsers(
                        mGlobalReceiver.capture(),
                        argThat(intent -> intent.hasAction(Intent.ACTION_USER_UNLOCKED)),
                        any(),
                        any());
        verify(mDeviceHost).initialize();

        // Verify that boot-time writes to prefs were skipped because migration wasn't complete
        verify(mPreferencesEditor, never())
                .putBoolean(eq(NfcService.PREF_FIRST_BOOT), anyBoolean());
        verify(mPreferencesEditor, never())
                .putInt(eq(NfcService.PREF_TAG_APP_BLOCK_LIST_HASH), anyInt());

        clearInvocations(mApplication, mPreferences, mPreferencesEditor, mDeviceHost);

        Context ceContext = mock(Context.class);
        SharedPreferences cePreferences = mock(SharedPreferences.class);
        SharedPreferences ceTagPreferences = mock(SharedPreferences.class);
        when(mApplication.createCredentialProtectedStorageContext()).thenReturn(ceContext);
        when(ceContext.getSharedPreferences(eq(NfcService.PREF), anyInt()))
                .thenReturn(cePreferences);
        when(ceContext.getSharedPreferences(eq(NfcService.PREF_TAG_APP_LIST), anyInt()))
                .thenReturn(ceTagPreferences);
        doAnswer(
                        (Answer<Map<String, ?>>)
                                invocation -> {
                                    Map<String, Object> prefMap = Map.of(PREF_NFC_ON, false);
                                    return prefMap;
                                })
                .when(cePreferences)
                .getAll();
        doAnswer(
                        (Answer<Map<String, ?>>)
                                invocation -> {
                                    return Map.of();
                                })
                .when(ceTagPreferences)
                .getAll();

        when(mApplication.moveSharedPreferencesFrom(ceContext, NfcService.PREF)).thenReturn(true);
        when(mApplication.moveSharedPreferencesFrom(ceContext, NfcService.PREF_TAG_APP_LIST))
                .thenReturn(true);

        // Trigger unlock
        Intent intent = new Intent(Intent.ACTION_USER_UNLOCKED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, 0);
        mGlobalReceiver.getValue().onReceive(mApplication, intent);
        mLooper.dispatchAll(); // Run the queued EnableDisableTask(TASK_DISABLE)

        // Verify migration occurred
        verify(mApplication).moveSharedPreferencesFrom(ceContext, NfcService.PREF);
        verify(mApplication).getSharedPreferences(eq(NfcService.PREF), anyInt());

        // Verify NFC was disabled
        verify(mDeviceHost).deinitialize();
    }

    @Test
    public void testAllowOemOnTagDispatchCallback() throws Exception {
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        when(tagEndpoint.getUid())
                .thenReturn(NfcService.hexStringToBytes("0x040000010100000000000000"));
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.getHandle()).thenReturn(1);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        mNfcService.mIsWlcEnabled = true;
        mNfcService.mIsRWCapable = true;
        handler.handleMessage(msg);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        ArgumentCaptor<Tag> tagCaptor = ArgumentCaptor.forClass(Tag.class);
        verify(mNfcDispatcher).dispatchTag(tagCaptor.capture());
        Tag tag = tagCaptor.getValue();
        Assert.assertNotNull(tag);
        Assert.assertEquals("android.nfc.tech.Ndef", tag.getTechList()[0]);

        doAnswer(
                        invocation -> {
                            ResultReceiver r = invocation.getArgument(0);
                            r.send(1, null);
                            return null;
                        })
                .when(callback)
                .onTagDispatch(any(ResultReceiver.class));
        mContentObserver.onChange(true);
        ArgumentCaptor<ResultReceiver> receiverArgumentCaptor =
                ArgumentCaptor.forClass(ResultReceiver.class);
        verify(callback).onTagDispatch(receiverArgumentCaptor.capture());
        ResultReceiver resultReceiver = receiverArgumentCaptor.getValue();
        Assert.assertNotNull(resultReceiver);
    }

    @Test
    public void testAllowOemOnNdefReadCallback() throws Exception {
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        when(tagEndpoint.getUid())
                .thenReturn(NfcService.hexStringToBytes("0x040000010100000000000000"));
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.getHandle()).thenReturn(1);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        mNfcService.mIsWlcEnabled = true;
        mNfcService.mIsRWCapable = true;
        handler.handleMessage(msg);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        ArgumentCaptor<Tag> tagCaptor = ArgumentCaptor.forClass(Tag.class);
        verify(mNfcDispatcher).dispatchTag(tagCaptor.capture());
        Tag tag = tagCaptor.getValue();
        Assert.assertNotNull(tag);
        Assert.assertEquals("android.nfc.tech.Ndef", tag.getTechList()[0]);

        doAnswer(
                        invocation -> {
                            ResultReceiver r = invocation.getArgument(0);
                            r.send(1, null);
                            return null;
                        })
                .when(callback)
                .onNdefRead(any(ResultReceiver.class));
        mContentObserver.onChange(true);
        ArgumentCaptor<ResultReceiver> receiverArgumentCaptor =
                ArgumentCaptor.forClass(ResultReceiver.class);
        verify(callback).onNdefRead(receiverArgumentCaptor.capture());
        ResultReceiver resultReceiver = receiverArgumentCaptor.getValue();
        Assert.assertNotNull(resultReceiver);
    }

    @Test
    public void testAllowOemOnApplyRoutingCallback() throws Exception {
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        mNfcService.mState.set(NfcAdapter.STATE_ON);

        doAnswer(
                        invocation -> {
                            ResultReceiver r = invocation.getArgument(0);
                            r.send(1, null);
                            return null;
                        })
                .when(callback)
                .onApplyRouting(any(ResultReceiver.class));

        INfcUnlockHandler binder = mock(INfcUnlockHandler.class);
        mNfcService.mNfcAdapter.removeNfcUnlockHandler(binder);
        mContentObserver.onChange(true);
        ArgumentCaptor<ResultReceiver> receiverArgumentCaptor =
                ArgumentCaptor.forClass(ResultReceiver.class);
        verify(callback, times(2)).onApplyRouting(receiverArgumentCaptor.capture());
        ResultReceiver resultReceiver = receiverArgumentCaptor.getValue();
        Assert.assertNotNull(resultReceiver);
    }

    @Test
    public void testThermalStatusChangeListener() {
        Assert.assertNotNull(mPowerManager);
        ArgumentCaptor<PowerManager.OnThermalStatusChangedListener> argumentCaptor =
                ArgumentCaptor.forClass(PowerManager.OnThermalStatusChangedListener.class);
        verify(mPowerManager).addThermalStatusListener(any(), argumentCaptor.capture());
        PowerManager.OnThermalStatusChangedListener changedListener = argumentCaptor.getValue();
        Assert.assertNotNull(changedListener);
        changedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_MODERATE);
        changedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_SEVERE);
        changedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_CRITICAL);
        changedListener.onThermalStatusChanged(0);
    }

    @Test
    public void testClearRoutingTable() {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.clearRoutingTable(1);
        mLooper.dispatchAll();
        ArgumentCaptor<Integer> captor = ArgumentCaptor.forClass(Integer.class);
        verify(mDeviceHost).clearRoutingEntry(captor.capture());
        int flag = captor.getValue();
        Assert.assertEquals(1, flag);
    }

    @Test
    public void testDeregisterT3tIdentifier() {
        NfcDiscoveryParameters nfcDiscoveryParameters = mock(NfcDiscoveryParameters.class);
        when(nfcDiscoveryParameters.shouldEnableDiscovery()).thenReturn(true);
        mNfcService.mCurrentDiscoveryParameters = nfcDiscoveryParameters;
        mNfcService.deregisterT3tIdentifier("02FE", "02FEC1DE32456789", "F0010203");
        mLooper.dispatchAll();
        verify(mDeviceHost).disableDiscovery();
        ArgumentCaptor<byte[]> t3tIdentifierByteArray = ArgumentCaptor.forClass(byte[].class);
        verify(mDeviceHost).deregisterT3tIdentifier(t3tIdentifierByteArray.capture());
        byte[] data = t3tIdentifierByteArray.getValue();
        Assert.assertNotNull(data);
        String msg = new String(data, StandardCharsets.UTF_8);
        Assert.assertNotNull(msg);
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testFindAndRemoveObject() {
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getHandle()).thenReturn(1);
        mNfcService.registerTagObject(tagEndpoint);
        DeviceHost.TagEndpoint device = (DeviceHost.TagEndpoint) mNfcService.mObjectMap.get(1);
        Assert.assertNotNull(device);
        Assert.assertEquals(tagEndpoint, device);
        mNfcService.findAndRemoveObject(1);
        Object obj = mNfcService.mObjectMap.get(1);
        Assert.assertNull(obj);
    }

    @Test
    public void testDisplayManagerCallback() {
        ArgumentCaptor<DisplayManager.DisplayListener> displayListenerArgumentCaptor =
                ArgumentCaptor.forClass(DisplayManager.DisplayListener.class);
        ArgumentCaptor<NfcService.NfcServiceHandler> nfcServiceHandlerArgumentCaptor =
                ArgumentCaptor.forClass(NfcService.NfcServiceHandler.class);
        verify(mDisplayManager)
                .registerDisplayListener(
                        displayListenerArgumentCaptor.capture(),
                        nfcServiceHandlerArgumentCaptor.capture());
        DisplayManager.DisplayListener displayListener = displayListenerArgumentCaptor.getValue();
        Assert.assertNotNull(displayListener);
        NfcService.NfcServiceHandler handler = nfcServiceHandlerArgumentCaptor.getValue();
        Assert.assertNotNull(handler);
        displayListener.onDisplayAdded(Display.DEFAULT_DISPLAY);
        displayListener.onDisplayRemoved(Display.DEFAULT_DISPLAY);
        mNfcService.mIsWlcCapable = false;
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_LOCKED);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        displayListener.onDisplayChanged(Display.DEFAULT_DISPLAY);
        mLooper.dispatchAll();
        Assert.assertFalse(handler.hasMessages(NfcService.MSG_DELAY_POLLING));
        Assert.assertFalse(mNfcService.mIsRequestUnlockShowed.get());
        verify(mDeviceHost).doSetScreenState(anyInt(), anyBoolean());
    }

    @Test
    public void testThermalStatusListener() {
        Assert.assertNotNull(mPowerManager);
        ArgumentCaptor<PowerManager.OnThermalStatusChangedListener> argumentCaptor =
                ArgumentCaptor.forClass(PowerManager.OnThermalStatusChangedListener.class);
        verify(mPowerManager).addThermalStatusListener(any(), argumentCaptor.capture());
        PowerManager.OnThermalStatusChangedListener thermalStatusChangedListener =
                argumentCaptor.getValue();
        Assert.assertNotNull(thermalStatusChangedListener);
        thermalStatusChangedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_MODERATE);
        thermalStatusChangedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_SEVERE);
        thermalStatusChangedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_CRITICAL);
        thermalStatusChangedListener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_SHUTDOWN);
    }

    @Test
    public void testGetAppName() throws RemoteException, PackageManager.NameNotFoundException {
        String[] packages = {"com.android.test1"};
        when(mResources.getStringArray(R.array.nfc_allow_list)).thenReturn(packages);
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        ArgumentCaptor<String> stringArgumentCaptor = ArgumentCaptor.forClass(String.class);
        verify(mPackageManager)
                .getApplicationInfoAsUser(stringArgumentCaptor.capture(), anyInt(), any());
        assertThat(PKG_NAME).isEqualTo(stringArgumentCaptor.getValue());
        verify(mPackageManager, atLeastOnce()).getApplicationLabel(any());
    }

    @Test
    public void testFindObject() {
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getHandle()).thenReturn(1);
        mNfcService.registerTagObject(tagEndpoint);
        DeviceHost.TagEndpoint device = (DeviceHost.TagEndpoint) mNfcService.mObjectMap.get(1);
        Assert.assertNotNull(device);
        Assert.assertEquals(tagEndpoint, device);
        Object obj = mNfcService.findObject(1);
        Assert.assertNotNull(obj);
        Object object = mNfcService.mObjectMap.get(1);
        Assert.assertNotNull(object);
        assertThat(obj).isEqualTo(object);
    }

    @Test
    public void testGetEnabledUserIds() {
        when(mPreferences.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        Assert.assertTrue(mNfcService.getNfcOnSetting());
        when(mNfcInjector.isSatelliteModeOn()).thenReturn(false);
        when(mUserRestrictions.getBoolean(UserManager.DISALLOW_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(false);
        NfcService.sIsNfcRestore = true;
        UserHandle uh = mock(UserHandle.class);
        when(uh.getIdentifier()).thenReturn(1);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(uh);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        mNfcService.enableNfc();
        verify(mPreferences).edit();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, true);
        verify(mPreferencesEditor, atLeastOnce()).apply();
        verify(mBackupManager).dataChanged();
        mLooper.dispatchAll();
        verify(mUserManager, atLeastOnce()).getEnabledProfiles();
    }

    @Test
    public void testGetLfT3tMax() {
        int lfT3t = mNfcService.getLfT3tMax();
        assertThat(lfT3t).isEqualTo(0);
        when(mDeviceHost.getLfT3tMax()).thenReturn(100);
        lfT3t = mNfcService.getLfT3tMax();
        assertThat(lfT3t).isEqualTo(100);
        verify(mDeviceHost, atLeastOnce()).getLfT3tMax();
    }

    @Test
    public void testGetNfcPollTech() {
        int pollTech = mNfcService.getNfcPollTech();
        assertThat(pollTech).isEqualTo(0);
        when(mPreferences.getInt(NfcService.PREF_POLL_TECH, NfcService.DEFAULT_POLL_TECH))
                .thenReturn(NfcService.DEFAULT_LISTEN_TECH);
        mNfcService.mIsReaderOptionEnabled = true;
        pollTech = mNfcService.getNfcPollTech();
        assertThat(pollTech).isEqualTo(0xf);
        verify(mPreferences, atLeastOnce()).getInt(anyString(), anyInt());
    }

    @Test
    public void testIsPackageInstalled() {
        when(mPreferences.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        String jsonString = "{}";
        when(mPreferences.getString(anyString(), anyString())).thenReturn(jsonString);
        Assert.assertTrue(mNfcService.getNfcOnSetting());
        when(mNfcInjector.isSatelliteModeOn()).thenReturn(false);
        when(mUserRestrictions.getBoolean(UserManager.DISALLOW_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(false);
        NfcService.sIsNfcRestore = true;
        UserHandle uh = mock(UserHandle.class);
        when(uh.getIdentifier()).thenReturn(1);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(uh);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        mNfcService.enableNfc();
        verify(mPreferences).edit();
        verify(mPreferencesEditor).putBoolean(PREF_NFC_ON, true);
        verify(mPreferencesEditor, atLeastOnce()).apply();
        verify(mBackupManager).dataChanged();
        mLooper.dispatchAll();
        verify(mUserManager, atLeastOnce()).getEnabledProfiles();
        verify(mApplication, atLeastOnce()).createContextAsUser(any(), anyInt());
    }

    @Test
    public void testIsPackageInstalled_createContextFails_returnsFalse() throws Exception {
        // This test verifies that if creating a user context fails with an IllegalStateException,
        // isPackageInstalled correctly handles it and returns false.

        // Arrange
        UserHandle userHandle = UserHandle.of(10);
        // Mock getEnabledProfiles to return our test user, so initTagAppPrefList processes it.
        when(mUserManager.getEnabledProfiles()).thenReturn(Collections.singletonList(userHandle));

        // Mock createContextAsUser to throw IllegalStateException for our test user.
        // This simulates a failure to create the user's context (e.g., user is stopping).
        when(mApplication.createContextAsUser(eq(userHandle), anyInt()))
                .thenThrow(new IllegalStateException("Test Exception: User context not available"));

        // Get the receiver that handles profile changes.
        BroadcastReceiver receiver = mManagedProfileReceiver.getValue();
        Intent intent = new Intent(Intent.ACTION_MANAGED_PROFILE_ADDED);
        intent.putExtra(Intent.EXTRA_USER, userHandle);

        // Act
        // Trigger the receiver to call initTagAppPrefList, which in turn calls isPackageInstalled.
        receiver.onReceive(mApplication, intent);
        mLooper.dispatchAll();

        // Assert
        // The call to isPackageInstalled should have failed and returned false due to the
        // exception.
        // As a result, no packages from the blocklist should be added to the preferences for this
        // user.
        Map<String, Boolean> prefList = mNfcService.mTagAppPrefList.get(10);

        // The preference map for the user should exist but be empty.
        assertThat(prefList).isNotNull();
        assertThat(prefList).isEmpty();
    }

    @Test
    public void testIsSecureNfcEnabled() {
        mNfcService.mIsSecureNfcEnabled = true;
        boolean isSecureNfcEnabled = mNfcService.isSecureNfcEnabled();
        assertThat(isSecureNfcEnabled).isTrue();
        mNfcService.mIsSecureNfcEnabled = false;
        isSecureNfcEnabled = mNfcService.isSecureNfcEnabled();
        assertThat(isSecureNfcEnabled).isFalse();
    }

    @Test
    public void testIsTagPresent() throws RemoteException {
        boolean isTagPresent = mNfcService.mNfcAdapter.isTagPresent();
        assertThat(isTagPresent).isFalse();
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.isPresent()).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        isTagPresent = mNfcService.mNfcAdapter.isTagPresent();
        assertThat(isTagPresent).isTrue();
    }

    @Test
    public void testIsTagPresent_multiProtocol_firstNotPresent_secondPresent()
            throws RemoteException {
        DeviceHost.TagEndpoint tagEndpoint1 = mock(DeviceHost.TagEndpoint.class);
        DeviceHost.TagEndpoint tagEndpoint2 = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint1.isPresent()).thenReturn(false);
        when(tagEndpoint2.isPresent()).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint1);
        mNfcService.mObjectMap.put(2, tagEndpoint2);

        assertThat(mNfcService.mNfcAdapter.isTagPresent()).isTrue();
    }

    @Test
    public void testIsTagPresent_multiProtocol_firstPresent_secondNotPresent()
            throws RemoteException {
        DeviceHost.TagEndpoint tagEndpoint1 = mock(DeviceHost.TagEndpoint.class);
        DeviceHost.TagEndpoint tagEndpoint2 = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint1.isPresent()).thenReturn(true);
        when(tagEndpoint2.isPresent()).thenReturn(false);
        mNfcService.mObjectMap.put(1, tagEndpoint1);
        mNfcService.mObjectMap.put(2, tagEndpoint2);

        assertThat(mNfcService.mNfcAdapter.isTagPresent()).isTrue();
    }

    @Test
    public void testIsTagPresent_multiProtocol_bothNotPresent() throws RemoteException {
        DeviceHost.TagEndpoint tagEndpoint1 = mock(DeviceHost.TagEndpoint.class);
        DeviceHost.TagEndpoint tagEndpoint2 = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint1.isPresent()).thenReturn(false);
        when(tagEndpoint2.isPresent()).thenReturn(false);
        mNfcService.mObjectMap.put(1, tagEndpoint1);
        mNfcService.mObjectMap.put(2, tagEndpoint2);

        assertThat(mNfcService.mNfcAdapter.isTagPresent()).isFalse();
    }

    @Test
    public void testOnObserveModeStateChanged() {
        mNfcService.onObserveModeStateChanged(true);
        mLooper.dispatchAll();
        verify(mCardEmulationManager, atLeastOnce()).onObserveModeStateChange(anyBoolean());
        mNfcService.onObserveModeStateChanged(false);
        mLooper.dispatchAll();
        verify(mCardEmulationManager, atLeastOnce()).onObserveModeStateChange(anyBoolean());
    }

    @Test
    public void testOnPollingLoopDetected() {
        PollingFrame pollingFrame = mock(PollingFrame.class);
        List<PollingFrame> frames = new ArrayList<>();
        frames.add(pollingFrame);
        mNfcService.onPollingLoopDetected(frames);
        mLooper.dispatchAll();
        ArgumentCaptor<List<PollingFrame>> listArgumentCaptor = ArgumentCaptor.forClass(List.class);
        verify(mCardEmulationManager).onPollingLoopDetected(listArgumentCaptor.capture());
        assertThat(frames).isEqualTo(listArgumentCaptor.getValue());
        mNfcService.onPollingLoopDetected(frames);
        mLooper.dispatchAll();
        verify(mCardEmulationManager, atLeastOnce())
                .onPollingLoopDetected(listArgumentCaptor.capture());
        assertThat(frames).isEqualTo(listArgumentCaptor.getValue());
    }

    @Test
    public void testOnVendorSpecificEvent() throws RemoteException {
        INfcVendorNciCallback callback = mock(INfcVendorNciCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerVendorExtensionCallback(callback);
        verify(mDeviceHost).enableVendorNciNotifications(true);
        mNfcService.onVendorSpecificEvent(1, 2, "test".getBytes());
        mLooper.dispatchAll();
        verify(callback).onVendorNotificationReceived(anyInt(), anyInt(), any());
    }

    @Test
    public void testOnHostCardEmulationActivated() throws RemoteException {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        verify(callback).onCardEmulationActivated(anyBoolean());
        mNfcService.onHostCardEmulationActivated(1);
        verify(mCardEmulationManager).onHostCardEmulationActivated(anyInt());
        verify(mNfcEventLog, times(2)).logEvent(any());
    }

    @Test
    public void testOnHostCardEmulationDeactivated() throws RemoteException {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        verify(callback).onCardEmulationActivated(false);
        mNfcService.onHostCardEmulationDeactivated(1);
        verify(mCardEmulationManager).onHostCardEmulationDeactivated(anyInt());
        verify(mNfcEventLog, times(2)).logEvent(any());
    }

    @Test
    public void testOnEeUpdated() {
        mNfcService.onEeUpdated();
        mLooper.dispatchAll();
        Assert.assertEquals(0, mNfcService.mScreenState);
    }

    @Test
    public void testOnHwErrorReported() {
        when(mPreferences.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        Assert.assertTrue(mNfcService.getNfcOnSetting());
        when(mNfcInjector.isSatelliteModeOn()).thenReturn(false);
        when(mUserRestrictions.getBoolean(UserManager.DISALLOW_NEAR_FIELD_COMMUNICATION_RADIO))
                .thenReturn(false);
        NfcService.sIsNfcRestore = true;
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        mNfcService.onHwErrorReported();
        verify(mApplication).unregisterReceiver(any());
        assertThat(mNfcService.mIsRecovering).isTrue();
        mLooper.dispatchAll();
        verify(mUserManager, atLeastOnce()).getEnabledProfiles();
    }

    @Test
    public void testOnNfcTransactionEvent() throws RemoteException {
        ISecureElementService iSecureElementService = mock(ISecureElementService.class);
        IBinder iBinder = mock(IBinder.class);
        when(iSecureElementService.asBinder()).thenReturn(iBinder);
        boolean[] nfcAccess = {true};
        when(iSecureElementService.isNfcEventAllowed(anyString(), any(), any(), anyInt()))
                .thenReturn(nfcAccess);
        when(mNfcInjector.connectToSeService()).thenReturn(iSecureElementService);
        List<String> packages = new ArrayList<>();
        packages.add("com.android.test");
        mNfcService.mNfcEventInstalledPackages.put(1, packages);
        when(mCardEmulationManager.getRegisteredAidCategory(anyString()))
                .thenReturn(CardEmulation.CATEGORY_PAYMENT);
        byte[] aid = {0x0A, 0x00, 0x00, 0x00};
        byte[] data = {0x12, 0x34, 0x56, 0x78, 0x78};
        mNfcService.onNfcTransactionEvent(aid, data, "SecureElement1");
        mLooper.dispatchAll();
        verify(mCardEmulationManager).onOffHostAidTransaction();
        verify(mPackageManager).queryBroadcastReceiversAsUser(any(), anyInt(), any());
        verify(mApplication).sendBroadcastAsUser(any(), any(), isNull(), any());
    }

    @Test
    public void testOnRemoteEndpointDiscovered() {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        NfcService.ReaderModeParams readerModeParams = mock(NfcService.ReaderModeParams.class);
        readerModeParams.presenceCheckDelay = 1;
        readerModeParams.flags = 129;
        mNfcService.mReaderModeParams = readerModeParams;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        mNfcService.onRemoteEndpointDiscovered(tagEndpoint);
        mLooper.dispatchAll();
        verify(tagEndpoint).startPresenceChecking(anyInt(), any());
    }

    @Test
    public void testOnRemoteFieldActivated() throws RemoteException {
        createNfcServiceWithoutStatsdUtils();
        List<String> userlist = new ArrayList<>();
        userlist.add("com.android.nfc");
        mNfcService.mIsSecureNfcEnabled = true;
        mNfcService.mIsRequestUnlockShowed.set(false);
        when(mNfcInjector.isDeviceLocked()).thenReturn(true);
        mNfcService.mNfcEventInstalledPackages.put(1, userlist);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        mNfcService.onRemoteFieldActivated();
        verify(callback, atLeastOnce()).onRfFieldDetected(anyBoolean());
        mLooper.dispatchAll();
        verify(mCardEmulationManager).onFieldChangeDetected(anyBoolean());
        verify(mApplication).sendBroadcastAsUser(any(), any(), isNull(), any());
        verify(mApplication).sendBroadcast(any());
        verify(mStatsdUtils).logFieldChanged(anyBoolean(), anyInt());
        verify(mNfcEventLog, atLeast(2)).logEvent(any());
    }

    @Test
    public void testOnRemoteFieldDeactivated() throws RemoteException {
        createNfcServiceWithoutStatsdUtils();
        List<String> userlist = new ArrayList<>();
        userlist.add("com.android.nfc");
        mNfcService.mIsSecureNfcEnabled = true;
        mNfcService.mIsRequestUnlockShowed.set(false);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        mNfcService.mNfcEventInstalledPackages.put(1, userlist);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        mNfcService.onRemoteFieldDeactivated();
        verify(callback, atLeastOnce()).onRfFieldDetected(anyBoolean());
        mClock.mOffset += 60;
        mLooper.dispatchAll();
        verify(mCardEmulationManager).onFieldChangeDetected(anyBoolean());
        verify(mApplication).sendBroadcastAsUser(any(), any(), isNull(), any());
        verify(mStatsdUtils).logFieldChanged(anyBoolean(), anyInt());
        verify(mNfcEventLog, atLeast(2)).logEvent(any());
    }

    @Test
    public void testOnRemoteFieldCoalessing() throws RemoteException {
        Assume.assumeTrue(Flags.coalesceRfEvents());
        createNfcServiceWithoutStatsdUtils();
        List<String> userlist = new ArrayList<>();
        userlist.add("com.android.nfc");
        mNfcService.mIsSecureNfcEnabled = true;
        mNfcService.mIsRequestUnlockShowed.set(false);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        mNfcService.mNfcEventInstalledPackages.put(1, userlist);
        mNfcService.onRemoteFieldActivated();
        mNfcService.onRemoteFieldDeactivated();
        mNfcService.onRemoteFieldActivated();
        mNfcService.onRemoteFieldDeactivated();
        mClock.mOffset += 60;
        mLooper.dispatchAll();
        verify(mCardEmulationManager).onFieldChangeDetected(true);
        verify(mCardEmulationManager).onFieldChangeDetected(false);
        verify(mApplication, times(2)).sendBroadcastAsUser(any(), any());
        verify(mStatsdUtils, times(4)).logFieldChanged(anyBoolean(), anyInt());
        verify(mNfcEventLog, atLeast(2)).logEvent(any());
    }

    @Test
    public void testOnEeAidSelected() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);

        byte[] aid = new byte[] {0x0A, 0x00, 0x00, 0x00};
        mNfcService.onEeAidSelected(aid, "eSE1");
        mLooper.dispatchAll();
        verify(mCardEmulationManager).onOffHostAidSelected(Utils.aidBytesToString(aid), "eSE1");
        verify(callback).onEeAidSelected(aid, "eSE1");
    }

    @Test
    public void testOnEeProtocolSelected() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);

        mNfcService.onEeProtocolSelected(1, "eSE1");
        mLooper.dispatchAll();
        verify(callback).onEeProtocolSelected(1, "eSE1");
    }

    @Test
    public void testOnEeTechSelected() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);

        mNfcService.onEeTechSelected(2, "eSE1");
        mLooper.dispatchAll();
        verify(callback).onEeTechSelected(2, "eSE1");
    }

    @Test
    public void testOnEeAidSelected_flagDisabled() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(false);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);

        byte[] aid = new byte[] {0x0A, 0x00, 0x00, 0x00};
        mNfcService.onEeAidSelected(aid, "eSE1");
        mLooper.dispatchAll();
        verify(mCardEmulationManager).onOffHostAidSelected(Utils.aidBytesToString(aid), "eSE1");
        verify(callback, never()).onEeAidSelected(aid, "eSE1");
    }

    @Test
    public void testOnEeProtocolSelected_flagDisabled() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(false);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);

        mNfcService.onEeProtocolSelected(1, "eSE1");
        mLooper.dispatchAll();
        verify(callback, never()).onEeProtocolSelected(anyInt(), anyString());
    }

    @Test
    public void testOnEeTechSelected_flagDisabled() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcstack26q4Updates()).thenReturn(false);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);

        mNfcService.onEeTechSelected(2, "eSE1");
        mLooper.dispatchAll();
        verify(callback, never()).onEeTechSelected(anyInt(), anyString());
    }

    @Test
    public void testOnUidToBackground() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mNfcAdapter.disable(false, PKG_NAME);
        mLooper.dispatchAll();
        NfcService.ReaderModeParams readerModeParams = mock(NfcService.ReaderModeParams.class);
        mNfcService.mReaderModeParams = readerModeParams;
        readerModeParams.uid = 1;
        IBinder binder = mock(IBinder.class);
        readerModeParams.binder = binder;
        NfcService.DiscoveryTechParams discoveryTechParams =
                mock(NfcService.DiscoveryTechParams.class);
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;
        mNfcService.onUidToBackground(1);
        verify(binder, times(2)).unlinkToDeath(any(), anyInt());
        Assert.assertNull(mNfcService.mReaderModeParams);
        verify(binder, times(2)).unlinkToDeath(any(), anyInt());
        verify(mDeviceHost).resetDiscoveryTech();
        Assert.assertNull(mNfcService.mDiscoveryTechParams);
    }

    @Test
    public void testOnUidToBackground_unlinkThrows() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mLooper.dispatchAll();
        IBinder binder = mock(IBinder.class);
        doThrow(new java.util.NoSuchElementException()).when(binder).unlinkToDeath(any(), anyInt());

        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        mNfcService.onUidToBackground(1);

        verify(binder).unlinkToDeath(any(), anyInt());
        verify(mDeviceHost).resetDiscoveryTech();
        Assert.assertNull(mNfcService.mDiscoveryTechParams);
    }

    @Test
    public void testUpdateDiscoveryTechnology_resetTech() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                binder, NfcAdapter.FLAG_USE_ALL_TECH, NfcAdapter.FLAG_USE_ALL_TECH, PKG_NAME);

        verify(binder).unlinkToDeath(any(), anyInt());
        verify(mDeviceHost).resetDiscoveryTech();
        Assert.assertNull(mNfcService.mDiscoveryTechParams);
    }

    @Test
    public void testUpdateDiscoveryTechnology_resetTech_unlinkThrows() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        doThrow(new java.util.NoSuchElementException()).when(binder).unlinkToDeath(any(), anyInt());

        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                binder, NfcAdapter.FLAG_USE_ALL_TECH, NfcAdapter.FLAG_USE_ALL_TECH, PKG_NAME);

        verify(binder).unlinkToDeath(any(), anyInt());
        verify(mDeviceHost).resetDiscoveryTech();
        Assert.assertNull(mNfcService.mDiscoveryTechParams);
    }

    @Test
    public void testUpdateDiscoveryTechnology_setTech() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        IBinder newBinder = mock(IBinder.class);
        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        mNfcService.mNfcAdapter.updateDiscoveryTechnology(newBinder, 0x01, 0x01, PKG_NAME);

        verify(binder).unlinkToDeath(any(), anyInt());
        verify(newBinder).linkToDeath(any(), anyInt());
        Assert.assertNotNull(mNfcService.mDiscoveryTechParams);
        Assert.assertEquals(newBinder, mNfcService.mDiscoveryTechParams.binder);
    }

    @Test
    public void testUpdateDiscoveryTechnology_setTech_unlinkThrows() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        doThrow(new java.util.NoSuchElementException()).when(binder).unlinkToDeath(any(), anyInt());
        IBinder newBinder = mock(IBinder.class);

        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        mNfcService.mNfcAdapter.updateDiscoveryTechnology(newBinder, 0x01, 0x01, PKG_NAME);

        verify(binder).unlinkToDeath(any(), anyInt());
        verify(newBinder).linkToDeath(any(), anyInt());
        Assert.assertNotNull(mNfcService.mDiscoveryTechParams);
        Assert.assertEquals(newBinder, mNfcService.mDiscoveryTechParams.binder);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testUpdateDiscoveryTechnology_resetDefaultTech() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                binder,
                NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH,
                NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH,
                PKG_NAME);

        verify(mPreferencesEditor).remove(NfcService.PREF_POLL_TECH);
        verify(mPreferencesEditor).remove(NfcService.PREF_LISTEN_TECH);
    }

    @Test
    public void testResetNfcPollTech() {
        mNfcService.resetNfcPollTech();
        verify(mPreferencesEditor).remove(NfcService.PREF_POLL_TECH);
        verify(mPreferencesEditor).apply();
        verify(mBackupManager).dataChanged();
    }

    @Test
    public void testResetNfcListenTech() {
        mNfcService.resetNfcListenTech();
        verify(mPreferencesEditor).remove(NfcService.PREF_LISTEN_TECH);
        verify(mPreferencesEditor).apply();
        verify(mBackupManager).dataChanged();
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testUpdateDiscoveryTechnology_resetPollTechOnly() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                binder,
                NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH,
                NfcAdapter.FLAG_LISTEN_KEEP,
                PKG_NAME);

        verify(mPreferencesEditor).remove(NfcService.PREF_POLL_TECH);
        verify(mPreferencesEditor, never()).remove(NfcService.PREF_LISTEN_TECH);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testUpdateDiscoveryTechnology_resetListenTechOnly() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                binder,
                NfcAdapter.FLAG_READER_KEEP,
                NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH,
                PKG_NAME);

        verify(mPreferencesEditor, never()).remove(NfcService.PREF_POLL_TECH);
        verify(mPreferencesEditor).remove(NfcService.PREF_LISTEN_TECH);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testUpdateDiscoveryTechnology_resetDefaultTech_nfcDisabled()
            throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                binder,
                NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH,
                NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH,
                PKG_NAME);

        verify(mPreferencesEditor, never()).remove(NfcService.PREF_POLL_TECH);
        verify(mPreferencesEditor, never()).remove(NfcService.PREF_LISTEN_TECH);
    }

    @Test
    public void testOnWlcData() throws RemoteException {
        mNfcService.mIsWlcCapable = true;
        INfcWlcStateListener listener = mock(INfcWlcStateListener.class);
        mNfcService.mNfcAdapter.registerWlcStateListener(listener);
        Map<String, Integer> wlcDeviceInfo = new HashMap<>();
        wlcDeviceInfo.put(NfcCharging.VendorId, 1);
        wlcDeviceInfo.put(NfcCharging.TemperatureListener, 1);
        wlcDeviceInfo.put(NfcCharging.BatteryLevel, 1);
        wlcDeviceInfo.put(NfcCharging.State, 1);
        mNfcService.onWlcData(wlcDeviceInfo);
        ArgumentCaptor<WlcListenerDeviceInfo> argumentCaptor =
                ArgumentCaptor.forClass(WlcListenerDeviceInfo.class);
        verify(listener).onWlcStateChanged(argumentCaptor.capture());
        WlcListenerDeviceInfo deviceInfo = argumentCaptor.getValue();
        Assert.assertNotNull(deviceInfo);
        assertThat(deviceInfo.getBatteryLevel()).isEqualTo(1);
    }

    @Test
    public void testOnWlcStopped() {
        mNfcService.onWlcStopped(0x0);
        verify(mNfcCharging).onWlcStopped(anyInt());
    }

    @Test
    public void testOnUidToBackground_nullBinder() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mLooper.dispatchAll();

        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = null;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        mNfcService.onUidToBackground(1);

        verify(mDeviceHost).resetDiscoveryTech();
        Assert.assertNull(mNfcService.mDiscoveryTechParams);
    }

    @Test
    public void testOnUidToBackground_unlinkThrowsRuntimeException() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mLooper.dispatchAll();
        IBinder binder = mock(IBinder.class);
        doThrow(new RuntimeException()).when(binder).unlinkToDeath(any(), anyInt());

        NfcService.DiscoveryTechParams discoveryTechParams = mNfcService.new DiscoveryTechParams();
        discoveryTechParams.uid = 1;
        discoveryTechParams.binder = binder;
        mNfcService.mDiscoveryTechParams = discoveryTechParams;

        try {
            mNfcService.onUidToBackground(1);
            Assert.fail("Expected RuntimeException");
        } catch (RuntimeException e) {
            // expected
        }

        verify(binder).unlinkToDeath(any(), anyInt());
        verify(mDeviceHost).resetDiscoveryTech();
        Assert.assertNull(mNfcService.mDiscoveryTechParams);
    }

    @Test
    public void testRenewTagAppPrefList() throws PackageManager.NameNotFoundException {
        BroadcastReceiver receiver = mGlobalReceiver.getValue();
        Assert.assertNotNull(receiver);
        Intent intent = new Intent();
        intent.setAction(Intent.ACTION_USER_SWITCHED);
        UserHandle uh = mock(UserHandle.class);
        when(uh.getIdentifier()).thenReturn(5);
        List<UserHandle> luh = new ArrayList<>();
        luh.add(uh);
        when(mUserManager.getEnabledProfiles()).thenReturn(luh);
        String jsonString = "{}";
        when(mPreferences.getString(anyString(), anyString())).thenReturn(jsonString);
        PackageInfo info = mock(PackageInfo.class);
        when(mPackageManager.getPackageInfo(anyString(), anyInt())).thenReturn(info);
        when(mPreferencesEditor.remove(any())).thenReturn(mPreferencesEditor);
        when(mPreferencesEditor.putString(anyString(), anyString())).thenReturn(mPreferencesEditor);
        receiver.onReceive(mApplication, intent);
        mLooper.dispatchAll();
        verify(mUserManager, atLeastOnce()).getEnabledProfiles();
        verify(mPreferencesEditor).putString(anyString(), anyString());
    }

    @Test
    public void testSaveNfcPollTech() {
        mNfcService.saveNfcPollTech(NfcService.DEFAULT_POLL_TECH);
        verify(mPreferencesEditor, atLeastOnce()).putInt(anyString(), anyInt());
        verify(mPreferencesEditor, atLeastOnce()).apply();
        verify(mBackupManager).dataChanged();
    }

    @Test
    public void testSendData() {
        mNfcService.sendData("test".getBytes());
        ArgumentCaptor<byte[]> captor = ArgumentCaptor.forClass(byte[].class);
        verify(mDeviceHost).sendRawFrame(captor.capture());
        assertThat(captor.getValue()).isNotNull();
        assertThat(captor.getValue()).isEqualTo("test".getBytes());
    }

    @Test
    public void testSendMockNdefTag() {
        NdefMessage msg = mock(NdefMessage.class);
        when(mNfcDispatcher.dispatchTag(any())).thenReturn(NfcDispatcher.DISPATCH_SUCCESS);
        when(mVrManager.isVrModeEnabled()).thenReturn(false);
        mNfcService.mSoundPool = mSoundPool;
        mNfcService.sendMockNdefTag(msg);
        mLooper.dispatchAll();
        ArgumentCaptor<Tag> captor = ArgumentCaptor.forClass(Tag.class);
        verify(mNfcDispatcher).dispatchTag(captor.capture());
        Tag tag = captor.getValue();
        assertThat(tag).isNotNull();
        verify(mSoundPool).play(anyInt(), anyFloat(), anyFloat(), anyInt(), anyInt(), anyFloat());

        when(mNfcDispatcher.dispatchTag(any())).thenReturn(NfcDispatcher.DISPATCH_FAIL);
        mNfcService.sendMockNdefTag(msg);
        mLooper.dispatchAll();
        verify(mNfcDispatcher, atLeastOnce()).dispatchTag(captor.capture());
        tag = captor.getValue();
        assertThat(tag).isNotNull();
        verify(mSoundPool, times(2))
                .play(anyInt(), anyFloat(), anyFloat(), anyInt(), anyInt(), anyFloat());
    }

    @Test
    public void testSendMockNdefTag_dispatchSuccessOem_noSoundPlayed() {
        NdefMessage msg = mock(NdefMessage.class);
        when(mNfcDispatcher.dispatchTag(any())).thenReturn(NfcDispatcher.DISPATCH_SUCCESS_OEM);
        when(mVrManager.isVrModeEnabled()).thenReturn(false);
        mNfcService.mSoundPool = mSoundPool;
        mNfcService.sendMockNdefTag(msg);
        mLooper.dispatchAll();
        ArgumentCaptor<Tag> captor = ArgumentCaptor.forClass(Tag.class);
        verify(mNfcDispatcher).dispatchTag(captor.capture());
        Tag tag = captor.getValue();
        assertThat(tag).isNotNull();
        verify(mSoundPool, never())
                .play(anyInt(), anyFloat(), anyFloat(), anyInt(), anyInt(), anyFloat());
    }

    @Test
    public void testMsg_NDEF_TAG_dispatchSuccess_playsFeedback() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mNfcDispatcher.dispatchTag(any())).thenReturn(NfcDispatcher.DISPATCH_SUCCESS);
        when(mVrManager.isVrModeEnabled()).thenReturn(false);
        mNfcService.mSoundPool = mSoundPool;

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        when(tagEndpoint.getUid())
                .thenReturn(NfcService.hexStringToBytes("0x040000010100000000000000"));
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.getHandle()).thenReturn(1);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        mNfcService.mIsWlcEnabled = true;
        mNfcService.mIsRWCapable = true;

        handler.handleMessage(msg);

        verify(mVibrator).vibrate(nullable(VibrationEffect.class), any(VibrationAttributes.class));
        verify(mSoundPool).play(anyInt(), anyFloat(), anyFloat(), anyInt(), anyInt(), anyFloat());
        verify(mPowerManager)
                .userActivity(anyLong(), eq(PowerManager.USER_ACTIVITY_EVENT_OTHER), eq(0));
    }

    @Test
    public void testMsg_NDEF_TAG_repeatedDispatchFailure_notifiesCurrentUser()
            throws Exception {
        enableAndVerify();
        mNfcService.mAntennaBlockedMessageShown = false;
        when(ActivityManager.getCurrentUser()).thenReturn(10);
        NotificationManager notificationManager = mock(NotificationManager.class);
        Context targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context userContext =
                new ContextWrapper(targetContext) {
                    @Override
                    public Object getSystemService(String name) {
                        return Context.NOTIFICATION_SERVICE.equals(name)
                                ? notificationManager
                                : super.getSystemService(name);
                    }

                    @Override
                    public Resources getResources() {
                        return mResources;
                    }
                };
        when(mApplication.createContextAsUser(eq(UserHandle.of(10)), anyInt()))
                .thenReturn(userContext);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        when(mNfcDispatcher.dispatchTag(any())).thenReturn(NfcDispatcher.DISPATCH_FAIL);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getUid()).thenReturn(new byte[] {1, 2, 3, 4});
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.findAndReadNdef()).thenReturn(mock(NdefMessage.class));
        Handler handler = mNfcService.getHandler();

        // The limit is 0 failures in this test, the notification is shown when it's exceeded.
        for (int i = 0; i < 2; i++) {
            handler.handleMessage(handler.obtainMessage(NfcService.MSG_NDEF_TAG, tagEndpoint));
        }

        verify(notificationManager).notify(eq(NfcBlockedNotification.NOTIFICATION_ID_NFC), any());
    }

    @Test
    public void testMsg_NDEF_TAG_dispatchSuccessOem_suppressesFeedback() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mNfcDispatcher.dispatchTag(any())).thenReturn(NfcDispatcher.DISPATCH_SUCCESS_OEM);
        when(mVrManager.isVrModeEnabled()).thenReturn(false);
        mNfcService.mSoundPool = mSoundPool;

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        when(tagEndpoint.getUid())
                .thenReturn(NfcService.hexStringToBytes("0x040000010100000000000000"));
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.getHandle()).thenReturn(1);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        mNfcService.mIsWlcEnabled = true;
        mNfcService.mIsRWCapable = true;

        handler.handleMessage(msg);

        verify(mVibrator, never())
                .vibrate(nullable(VibrationEffect.class), any(VibrationAttributes.class));
        verify(mSoundPool, never())
                .play(anyInt(), anyFloat(), anyFloat(), anyInt(), anyInt(), anyFloat());
        verify(mPowerManager)
                .userActivity(anyLong(), eq(PowerManager.USER_ACTIVITY_EVENT_OTHER), eq(0));
    }

    @Test
    public void testSendScreenMessageAfterNfcCharging() {
        mNfcService.mPendingPowerStateUpdate = true;
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        boolean result = mNfcService.sendScreenMessageAfterNfcCharging();
        mLooper.dispatchAll();
        assertThat(mNfcService.mIsRequestUnlockShowed.get()).isFalse();
        assertThat(result).isTrue();
        assertThat(mNfcService.mPendingPowerStateUpdate).isFalse();
        verify(mDeviceHost).doSetScreenState(anyInt(), anyBoolean());
    }

    @Test
    public void testSetPowerSavingModeNciMessage() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        byte[] payload = {0x01, 0x01, 0x00, 0x00};
        when(mDeviceHost.isPowerSavingModeSupported()).thenReturn(true);
        when(mDeviceHost.setPowerSavingMode(true)).thenReturn(true);
        int result = mNfcService.mNfcAdapter.sendVendorNciMessage(1, 0x0f, 0x0c, payload);
        mLooper.dispatchAll();
        assertThat(result).isEqualTo(0x00);
        verify(mDeviceHost).setPowerSavingMode(eq(true));
    }

    @Test
    public void testUpdateDiscoveryTechnology_nullBinder() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);

        mNfcService.mNfcAdapter.updateDiscoveryTechnology(null, 0x01, 0x01, PKG_NAME);

        Assert.assertNull(mNfcService.mDiscoveryTechParams);
        verify(mDeviceHost, never()).setDiscoveryTech(anyInt(), anyInt());
    }

    @Test
    public void testIsPowerSavingModeSupportedWhenNfcOff() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        when(mDeviceHost.isPowerSavingModeSupported()).thenReturn(true);
        boolean result = mNfcService.mNfcAdapter.isPowerSavingModeSupported();
        assertThat(result).isTrue();
    }

    @Test
    public void testIsPowerSavingModeSupportedWhenNfcOff_False() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        when(mDeviceHost.isPowerSavingModeSupported()).thenReturn(false);
        boolean result = mNfcService.mNfcAdapter.isPowerSavingModeSupported();
        assertThat(result).isFalse();
    }

    @Test
    public void testSetPowerSavingMode_RequiresPermission() {
        doThrow(new SecurityException("NFC_SET_CONTROLLER_ALWAYS_ON permission required"))
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(android.Manifest.permission.NFC_SET_CONTROLLER_ALWAYS_ON), anyString());

        assertThrows(
                SecurityException.class, () -> mNfcService.mNfcAdapter.setPowerSavingMode(true));
    }

    @Test
    public void testIsPowerSavingModeEnabled_RequiresPermission() {
        doThrow(new SecurityException("NFC permission required"))
                .when(mApplication)
                .enforceCallingOrSelfPermission(eq(android.Manifest.permission.NFC), anyString());

        assertThrows(
                SecurityException.class, () -> mNfcService.mNfcAdapter.isPowerSavingModeEnabled());
    }

    @Test
    public void testSetSystemCodeRoute() throws Exception {
        enableAndVerify();

        mNfcService.setSystemCodeRoute(1);
        mLooper.dispatchAll();
        ArgumentCaptor<Integer> captor = ArgumentCaptor.forClass(Integer.class);
        verify(mDeviceHost).setSystemCodeRoute(captor.capture());
        assertThat(captor.getValue()).isEqualTo(1);
    }

    @Test
    public void testStateToProtoEnum() {
        int result = NfcService.stateToProtoEnum(NfcAdapter.STATE_OFF);
        assertThat(result).isEqualTo(NfcServiceDumpProto.STATE_OFF);
        result = NfcService.stateToProtoEnum(NfcAdapter.STATE_TURNING_ON);
        assertThat(result).isEqualTo(NfcServiceDumpProto.STATE_TURNING_ON);
        result = NfcService.stateToProtoEnum(NfcAdapter.STATE_ON);
        assertThat(result).isEqualTo(NfcServiceDumpProto.STATE_ON);
        result = NfcService.stateToProtoEnum(NfcAdapter.STATE_TURNING_OFF);
        assertThat(result).isEqualTo(NfcServiceDumpProto.STATE_TURNING_OFF);
        result = NfcService.stateToProtoEnum(0);
        assertThat(result).isEqualTo(NfcServiceDumpProto.STATE_UNKNOWN);
    }

    @Test
    public void testUnregisterObject() {
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getHandle()).thenReturn(1);
        mNfcService.registerTagObject(tagEndpoint);
        mNfcService.unregisterObject(1);
        assertThat(mNfcService.mObjectMap.get(1)).isNull();
    }

    @Test
    public void testNfcServiceOnReceive() {
        BroadcastReceiver receiver = mBroadcastReceiverArgumentCaptor.getValue();
        Bundle bundle = new Bundle();
        bundle.putBoolean(UserManager.DISALLOW_NEAR_FIELD_COMMUNICATION_RADIO, true);
        when(mUserManager.getUserRestrictions()).thenReturn(bundle);
        Assert.assertNotNull(receiver);
        mNfcService.mIsNfcUserRestricted = false;
        when(mPreferences.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        when(mNfcInjector.isSatelliteModeOn()).thenReturn(false);
        receiver.onReceive(mApplication, new Intent(UserManager.ACTION_USER_RESTRICTIONS_CHANGED));
        verify(mUserManager, atLeastOnce()).getUserRestrictions();
    }

    @Test
    public void testDiscoveryTechDeathRecipient_BinderDied() {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mDiscoveryTechParams = mock(NfcService.DiscoveryTechParams.class);
        NfcService.DiscoveryTechDeathRecipient discoveryTechDeathRecipient =
                mNfcService.new DiscoveryTechDeathRecipient();
        discoveryTechDeathRecipient.binderDied();
        verify(mDeviceHost).resetDiscoveryTech();
        assertThat(mNfcService.mDiscoveryTechParams).isNull();
    }

    @Test
    public void testDisableAlwaysOnInternal() throws RemoteException {
        mNfcService.mAlwaysOnState = NfcAdapter.STATE_OFF;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.DISABLE);
        mLooper.dispatchAll();

        mNfcService.mAlwaysOnState = NfcAdapter.STATE_TURNING_OFF;
        mNfcService.mAlwaysOnMode = NfcOemExtension.DISABLE;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.DISABLE);
        mLooper.dispatchAll();
        assertThat(mNfcService.mAlwaysOnMode).isEqualTo(NfcOemExtension.DISABLE);

        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mAlwaysOnState = NfcAdapter.STATE_TURNING_ON;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.DISABLE);
        mLooper.dispatchAll();
        verify(mDeviceHost).setNfceePowerAndLinkCtrl(false);

        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.DISABLE);
        mLooper.dispatchAll();
        verify(mDeviceHost).setNfceePowerAndLinkCtrl(false);
    }

    @Test
    public void testEnableAlwaysOnInternal() throws RemoteException {
        mNfcService.mAlwaysOnState = NfcAdapter.STATE_ON;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.ENABLE_EE);
        mLooper.dispatchAll();

        mNfcService.mAlwaysOnState = NfcAdapter.STATE_TURNING_OFF;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.ENABLE_EE);
        mLooper.dispatchAll();

        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mAlwaysOnState = NfcAdapter.STATE_OFF;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.ENABLE_EE);
        mLooper.dispatchAll();
        verify(mDeviceHost).setNfceePowerAndLinkCtrl(true);

        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        mNfcService.mAlwaysOnState = NfcAdapter.STATE_OFF;
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.ENABLE_EE);
        mLooper.dispatchAll();
        verify(mDeviceHost, times(2)).setPartialInitMode(anyInt());
        verify(mDeviceHost).setNfceePowerAndLinkCtrl(true);
    }

    @Test
    public void testSendVendorNciMessage_NullResponse() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        byte[] payload = {0x00};
        when(mDeviceHost.sendRawVendorCmd(anyInt(), anyInt(), anyInt(), any())).thenReturn(null);

        int result = mNfcService.mNfcAdapter.sendVendorNciMessage(1, 2, 3, payload);

        assertThat(result).isEqualTo(3); // NCI_STATUS_FAILED is 3
        verify(mDeviceHost).sendRawVendorCmd(eq(1), eq(2), eq(3), eq(payload));
    }

    @Test
    public void testSendVendorNciMessage_Success_CallerNotOnNfcLooper() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        byte[] payload = {0x00};
        byte[] responsePayload = {0x01};
        NfcVendorNciResponse mockResponse =
                new NfcVendorNciResponse((byte) 0x00, 2, 3, responsePayload); // NCI_STATUS_OK is 0
        when(mDeviceHost.sendRawVendorCmd(anyInt(), anyInt(), anyInt(), any()))
                .thenReturn(mockResponse);

        INfcVendorNciCallback callback = mock(INfcVendorNciCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerVendorExtensionCallback(callback);

        int result = mNfcService.mNfcAdapter.sendVendorNciMessage(1, 2, 3, payload);

        assertThat(result).isEqualTo(0); // NCI_STATUS_OK

        // Since caller is not on NFC looper, it should be posted to the handler
        verify(callback, never()).onVendorResponseReceived(anyInt(), anyInt(), any());

        mLooper.dispatchAll();

        verify(callback).onVendorResponseReceived(eq(2), eq(3), eq(responsePayload));
    }

    @Test
    public void testSendVendorNciMessage_Success_CallerOnNfcLooper() throws Exception {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        byte[] payload = {0x00};
        byte[] responsePayload = {0x01};
        NfcVendorNciResponse mockResponse =
                new NfcVendorNciResponse((byte) 0x00, 2, 3, responsePayload);
        when(mDeviceHost.sendRawVendorCmd(anyInt(), anyInt(), anyInt(), any()))
                .thenReturn(mockResponse);

        INfcVendorNciCallback callback = mock(INfcVendorNciCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerVendorExtensionCallback(callback);

        // Execute on the NFC looper
        mNfcService
                .getHandler()
                .post(
                        () -> {
                            try {
                                int result =
                                        mNfcService.mNfcAdapter.sendVendorNciMessage(
                                                1, 2, 3, payload);
                                assertThat(result).isEqualTo(0);
                            } catch (RemoteException e) {
                                Assert.fail("Unexpected exception");
                            }
                        });

        mLooper.dispatchAll();
        verify(callback).onVendorResponseReceived(eq(2), eq(3), eq(responsePayload));
    }

    @Test
    public void testAddNfcUnlockHandler() {
        INfcUnlockHandler unlockHandler = mock(INfcUnlockHandler.class);
        mNfcService.mNfcAdapter.addNfcUnlockHandler(
                unlockHandler,
                new int[] {NfcService.NFC_POLL_A, NfcService.NFC_POLL_B, NFC_POLL_V});
        ArgumentCaptor<Integer> captor = ArgumentCaptor.forClass(Integer.class);
        verify(mNfcUnlockManager).addUnlockHandler(any(), captor.capture());
        assertThat(captor.getValue()).isNotNull();
        assertThat(captor.getValue()).isEqualTo(3);
    }

    @Test
    public void testCheckFirmware() throws RemoteException {
        mNfcService.mNfcAdapter.checkFirmware();
        verify(mDeviceHost).checkFirmware();
    }

    @Test
    public void testClearPreference() throws RemoteException {
        mNfcService.mNfcAdapter.clearPreference();
        verify(mNfcEventLog, times(2)).logEvent(any());
    }

    @Test
    public void clearT3tIdentifiersCache_whenIdentifierRegistered_restartsDiscovery() {
        // Arrange
        when(mNativeNfcManager.isT3TIdentifierRegistered()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        // Set current discovery to be enabled to verify shouldRestart is true
        mNfcService.mCurrentDiscoveryParameters =
                NfcDiscoveryParameters.newBuilder()
                        .setTechMask(NfcDiscoveryParameters.NFC_POLL_DEFAULT)
                        .setEnableReaderMode(true)
                        .build();

        // Act
        mNfcService.clearT3tIdentifiersCache();

        // Assert
        InOrder inOrder = inOrder(mDeviceHost);
        inOrder.verify(mDeviceHost).disableDiscovery();
        inOrder.verify(mDeviceHost).clearT3tIdentifiersCache();
        inOrder.verify(mDeviceHost).enableDiscovery(any(NfcDiscoveryParameters.class), eq(true));
    }

    @Test
    public void clearT3tIdentifiersCache_whenIdentifierNotRegistered_doesNothing() {
        // Arrange
        when(mNativeNfcManager.isT3TIdentifierRegistered()).thenReturn(false);

        // Act
        mNfcService.clearT3tIdentifiersCache();

        // Assert
        verify(mDeviceHost, never()).disableDiscovery();
        verify(mDeviceHost, never()).clearT3tIdentifiersCache();
        verify(mDeviceHost, never())
                .enableDiscovery(any(NfcDiscoveryParameters.class), anyBoolean());
    }

    @Test
    public void testEnableReaderOption() throws RemoteException {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        when(callback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        mNfcService.mReaderOptionCapable = true;
        boolean result = mNfcService.mNfcAdapter.enableReaderOption(true, "com.android.test");
        assertThat(mNfcService.mIsReaderOptionEnabled).isTrue();
        verify(mPreferencesEditor, atLeastOnce()).apply();
        verify(mBackupManager).dataChanged();
        verify(callback).onReaderOptionChanged(true);
        verify(mNfcEventLog, times(2)).logEvent(any());
        assertThat(result).isTrue();
    }

    @Test
    public void testFetchActiveNfceeList() throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        Map<String, Integer> nfceeMap = new HashMap<>();
        nfceeMap.put("test1", Integer.valueOf(NFC_LISTEN_A));
        nfceeMap.put("test2", Integer.valueOf(NFC_LISTEN_B));
        nfceeMap.put("test3", Integer.valueOf(NFC_LISTEN_F));
        when(mDeviceHost.dofetchActiveNfceeList()).thenReturn(nfceeMap);
        Map<String, Integer> map = mNfcService.mNfcAdapter.fetchActiveNfceeList();
        verify(mDeviceHost).dofetchActiveNfceeList();
        Assert.assertEquals(map, nfceeMap);
    }

    @Test
    public void testGetNfcAdapterExtrasInterface() throws RemoteException {
        INfcAdapterExtras adpExtras =
                mNfcService.mNfcAdapter.getNfcAdapterExtrasInterface("com.android.test");
        assertThat(adpExtras).isNull();
    }

    @Test
    public void testGetNfcDtaInterface() throws RemoteException {
        mNfcService.mNfcDtaService = null;
        INfcDta nfcData = mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        assertThat(nfcData).isNotNull();

        NfcService.NfcDtaService nfcDtaService = mock(NfcService.NfcDtaService.class);
        mNfcService.mNfcDtaService = nfcDtaService;
        INfcDta resultDtaService = mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        Assert.assertNotNull(resultDtaService);
        assertThat(nfcDtaService).isEqualTo(resultDtaService);
    }

    @Test
    public void testGetSettingStatus() throws RemoteException {
        when(mDeviceConfigFacade.getNfcDefaultState()).thenReturn(true);
        when(mPreferences.getBoolean(PREF_NFC_ON, true)).thenReturn(true);
        boolean result = mNfcService.mNfcAdapter.getSettingStatus();
        assertThat(result).isTrue();
        verify(mPreferences, atLeastOnce()).getBoolean(anyString(), anyBoolean());
    }

    @Test
    public void testSetTagIntentAppPreferenceForUser()
            throws RemoteException, PackageManager.NameNotFoundException {
        PackageInfo info = mock(PackageInfo.class);
        ApplicationInfo applicationInfo = mock(ApplicationInfo.class);
        applicationInfo.flags = 1;
        info.applicationInfo = applicationInfo;
        when(mPackageManager.getPackageInfo(anyString(), anyInt())).thenReturn(info);
        int result =
                mNfcService.mNfcAdapter.setTagIntentAppPreferenceForUser(
                        1, "com.android.test", true);
        assertThat(result).isEqualTo(NfcAdapter.TAG_INTENT_APP_PREF_RESULT_SUCCESS);
        when(mPackageManager.getPackageInfo(anyString(), anyInt())).thenReturn(null);
        result =
                mNfcService.mNfcAdapter.setTagIntentAppPreferenceForUser(
                        1, "com.android.test", true);
        assertThat(result).isEqualTo(NfcAdapter.TAG_INTENT_APP_PREF_RESULT_PACKAGE_NOT_FOUND);
    }

    @Test
    public void testCanMakeReadOnly() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        tagService.canMakeReadOnly(Ndef.TYPE_1);
        verify(mDeviceHost).canMakeReadOnly(anyInt());
    }

    @Test
    public void testConnect() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.isPresent()).thenReturn(true);
        when(tagEndpoint.connect(anyInt())).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        int resultCode = tagService.connect(1, Ndef.TYPE_1);
        assertThat(resultCode).isEqualTo(ErrorCodes.SUCCESS);
    }

    @Test
    public void testReConnect() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.isPresent()).thenReturn(true);
        when(tagEndpoint.reconnect()).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        int resultCode = tagService.reconnect(1);
        assertThat(resultCode).isEqualTo(ErrorCodes.SUCCESS);
    }

    @Test
    public void testFormatNdef() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.formatNdef(any())).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        int resultCode = tagService.formatNdef(1, "test".getBytes());
        assertThat(resultCode).isEqualTo(ErrorCodes.SUCCESS);
    }

    @Test
    public void testRediscover() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getUid()).thenReturn(new byte[] {4, 18, 52, 86});
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {});
        when(tagEndpoint.getHandle()).thenReturn(1);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        Tag tag = tagService.rediscover(1);
        assertThat(tag).isNotNull();
    }

    @Test
    public void testGetExtendedLengthApdusSupported() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        tagService.getExtendedLengthApdusSupported();
        verify(mDeviceHost).getExtendedLengthApdusSupported();
    }

    @Test
    public void testGetMaxTransceiveLength() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        tagService.getMaxTransceiveLength(Ndef.NDEF);
        verify(mDeviceHost).getMaxTransceiveLength(Ndef.NDEF);
    }

    @Test
    public void testTechList() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getTechList()).thenReturn(new int[] {Ndef.NDEF, Ndef.TYPE_OTHER});
        mNfcService.mObjectMap.put(1, tagEndpoint);
        int[] techList = tagService.getTechList(1);
        assertThat(techList).isNotNull();
        assertThat(techList).hasLength(2);
    }

    @Test
    public void testGetTimeOut() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        tagService.getTimeout(Ndef.NDEF);
        verify(mDeviceHost).getTimeout(Ndef.NDEF);
    }

    @Test
    public void testIsNdef() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.checkNdef(any())).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        boolean result = tagService.isNdef(1);
        assertThat(result).isTrue();
    }

    @Test
    public void testIsPresent() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.isPresent()).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        boolean result = tagService.isPresent(1);
        assertThat(result).isTrue();
    }

    @Test
    public void testIsTagUpToDate() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mCookieUpToDate = 0;
        boolean result = tagService.isTagUpToDate(0);
        assertThat(result).isTrue();
    }

    @Test
    public void testNdefMakeReadOnly() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.makeReadOnly()).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        int result = tagService.ndefMakeReadOnly(1);
        assertThat(result).isEqualTo(ErrorCodes.SUCCESS);
    }

    @Test
    public void testNdefRead() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        NdefRecord record = NdefRecord.createTextRecord("en", "ndef");
        NdefMessage ndefMessage = new NdefMessage(new NdefRecord[] {record});
        when(tagEndpoint.readNdef()).thenReturn(ndefMessage.toByteArray());
        mNfcService.mObjectMap.put(1, tagEndpoint);
        NdefMessage resultMessage = tagService.ndefRead(1);
        assertThat(resultMessage).isNotNull();
        assertThat(resultMessage.getRecords()).hasLength(1);
    }

    @Test
    public void testNdefWrite() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        NdefRecord record = NdefRecord.createTextRecord("en", "ndef");
        NdefMessage ndefMessage = new NdefMessage(new NdefRecord[] {record});
        when(tagEndpoint.writeNdef(any())).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);
        int result = tagService.ndefWrite(1, ndefMessage);
        assertThat(result).isEqualTo(ErrorCodes.SUCCESS);
    }

    @Test
    public void testResetTimeouts() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        tagService.resetTimeouts();
        verify(mDeviceHost).resetTimeouts();
    }

    @Test
    public void testSetTimeout() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        when(mDeviceHost.setTimeout(Ndef.NDEF, 100)).thenReturn(true);
        int result = tagService.setTimeout(Ndef.NDEF, 100);
        verify(mDeviceHost).setTimeout(Ndef.NDEF, 100);
        assertThat(result).isEqualTo(ErrorCodes.SUCCESS);
    }

    @Test
    public void testTransceive() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        NdefRecord record = NdefRecord.createTextRecord("en", "ndef");
        NdefMessage ndefMessage = new NdefMessage(new NdefRecord[] {record});
        when(mDeviceHost.getMaxTransceiveLength(anyInt())).thenReturn(100);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(Ndef.NDEF);
        when(tagEndpoint.transceive(any(), anyBoolean(), any()))
                .thenReturn(ndefMessage.toByteArray());
        mNfcService.mObjectMap.put(1, tagEndpoint);

        TransceiveResult result = tagService.transceive(1, ndefMessage.toByteArray(), true);
        assertThat(result).isNotNull();
    }

    @Test
    public void testTagService_unauthorizedCallingUid_blocksTagOperations() throws RemoteException {
        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        // Ensure mDispatchedUid is guaranteed to be different from Binder.getCallingUid()
        mNfcService.mDispatchedUid = Binder.getCallingUid() + 100;

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.isPresent()).thenReturn(true);
        when(tagEndpoint.connect(anyInt())).thenReturn(true);
        mNfcService.mObjectMap.put(1, tagEndpoint);

        // Current calling process UID (different from 10001) will be blocked
        assertThat(tagService.connect(1, Ndef.TYPE_1)).isEqualTo(ErrorCodes.ERROR_DISCONNECT);
        assertThat(tagService.reconnect(1)).isEqualTo(ErrorCodes.ERROR_DISCONNECT);
        assertThat(tagService.getTechList(1)).isNull();
        assertThat(tagService.isPresent(1)).isFalse();
        assertThat(tagService.isNdef(1)).isFalse();
        assertThat(tagService.transceive(1, new byte[] {0x00}, true)).isNull();
        assertThat(tagService.ndefRead(1)).isNull();

        NdefRecord record = NdefRecord.createTextRecord("en", "ndef");
        NdefMessage ndefMessage = new NdefMessage(new NdefRecord[] {record});
        assertThat(tagService.ndefWrite(1, ndefMessage)).isEqualTo(ErrorCodes.ERROR_IO);
        assertThat(tagService.ndefMakeReadOnly(1)).isEqualTo(ErrorCodes.ERROR_IO);
        assertThat(tagService.formatNdef(1, "test".getBytes())).isEqualTo(ErrorCodes.ERROR_IO);
        assertThat(tagService.rediscover(1)).isNull();
    }

    @Test
    public void testGetWlcListenerDeviceInfo() {
        Map<String, Integer> wlcDeviceInfo = new HashMap<>();
        wlcDeviceInfo.put(NfcCharging.VendorId, 1);
        wlcDeviceInfo.put(NfcCharging.TemperatureListener, 1);
        wlcDeviceInfo.put(NfcCharging.BatteryLevel, 1);
        wlcDeviceInfo.put(NfcCharging.State, 1);
        mNfcService.onWlcData(wlcDeviceInfo);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        mNfcService.mIsWlcCapable = true;
        WlcListenerDeviceInfo wlcListenerDeviceInfo = adapterService.getWlcListenerDeviceInfo();
        assertThat(wlcListenerDeviceInfo).isNotNull();
        assertThat(wlcListenerDeviceInfo.getBatteryLevel()).isEqualTo(1);
    }

    @Test
    public void testHandleShellCommand() {
        ParcelFileDescriptor in = mock(ParcelFileDescriptor.class);
        when(in.getFileDescriptor()).thenReturn(mock(FileDescriptor.class));
        ParcelFileDescriptor out = mock(ParcelFileDescriptor.class);
        when(out.getFileDescriptor()).thenReturn(mock(FileDescriptor.class));
        ParcelFileDescriptor err = mock(ParcelFileDescriptor.class);
        when(err.getFileDescriptor()).thenReturn(mock(FileDescriptor.class));
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        int result = adapterService.handleShellCommand(in, out, err, new String[] {"test"});
        assertThat(result).isEqualTo(-1);
    }

    @Test
    public void testIgnore() throws RemoteException {
        mNfcService.mDebounceTagNativeHandle = 0;
        ITagRemovedCallback callback = mock(ITagRemovedCallback.class);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        boolean result = adapterService.ignore(0, 0, callback);
        mLooper.dispatchAll();
        assertThat(result).isTrue();

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getUid()).thenReturn(new byte[] {4, 18, 52, 86});
        mNfcService.mObjectMap.put(1, tagEndpoint);
        result = adapterService.ignore(1, 1, callback);
        verify(tagEndpoint).disconnect();
        mLooper.dispatchAll();
        assertThat(result).isTrue();
        // Verify that the tag object is removed from the map
        Assert.assertNull(mNfcService.mObjectMap.get(1));
    }

    @Test
    public void testIsNfcSecureEnabled() throws RemoteException {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        mNfcService.mIsSecureNfcEnabled = true;
        boolean result = adapterService.isNfcSecureEnabled();
        assertThat(result).isTrue();
    }

    @Test
    public void testIsNfcSecureEnabled_UserChanged() throws RemoteException {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        int currentUser = ActivityManager.getCurrentUser();

        // Simulate user switch to change mUserId to a different user
        BroadcastReceiver receiver = mGlobalReceiver.getValue();
        Intent intent = new Intent(Intent.ACTION_USER_SWITCHED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, currentUser + 1);
        receiver.onReceive(mApplication, intent);

        mNfcService.mIsSecureNfcCapable = true;
        when(mDeviceConfigFacade.getDefaultSecureNfcState()).thenReturn(false);
        when(mPreferences.getBoolean(eq("secure_nfc_on_" + currentUser), anyBoolean()))
                .thenReturn(true);
        clearInvocations(mPreferences, mDeviceHost);

        boolean result = adapterService.isNfcSecureEnabled();

        assertThat(result).isTrue();
        verify(mPreferences).getBoolean(eq("secure_nfc_on_" + currentUser), anyBoolean());
        verify(mDeviceHost).setNfcSecure(true);
    }

    @Test
    public void testIsReaderOptionSupported() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        mNfcService.mReaderOptionCapable = true;
        boolean result = adapterService.isReaderOptionSupported();
        assertThat(result).isTrue();
    }

    @Test
    public void testGetTagIntentAppPreferenceForUser() throws RemoteException {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        mNfcService.mTagAppPrefList.put(1, new HashMap<>());
        Map result = adapterService.getTagIntentAppPreferenceForUser(1);
        assertThat(result).isNotNull();
    }

    @Test
    public void testGetWalletRoleHolder() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(false);
        when(mCardEmulationManager.isPreferredServicePackageNameForUser(anyString(), anyInt()))
                .thenReturn(true);
        when(android.permission.flags.Flags.walletRoleEnabled()).thenReturn(true);
        List<String> list = new ArrayList<>();
        list.add("com.android.test");
        when(mRoleManager.getRoleHolders(anyString())).thenReturn(list);
        boolean result = adapterService.setObserveMode(true, "com.android.test");
        assertThat(result).isFalse();
        verify(mDeviceHost).setObserveMode(anyBoolean());
    }

    @Test
    public void testIsWlcEnabled() throws RemoteException {
        mNfcService.mIsWlcCapable = true;
        mNfcService.mIsWlcEnabled = true;
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        boolean result = adapterService.isWlcEnabled();
        assertThat(result).isTrue();
    }

    @Test
    public void testNotifyTestHceData() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        doNothing().when(mCardEmulationManager).onHostCardEmulationData(anyInt(), any());
        adapterService.notifyTestHceData(Ndef.NDEF, "test".getBytes());
        verify(mCardEmulationManager).onHostCardEmulationData(anyInt(), any());
        verify(mNfcEventLog, atLeastOnce()).logEvent(any());
    }

    @Test
    public void testPausePolling() {
        mNfcService.onRfDiscoveryEvent(true);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        adapterService.pausePolling(100);
        verify(mDeviceHost).disableDiscovery();
        mLooper.dispatchAll();
    }

    @Test
    public void testRegisterControllerAlwaysOnListener() throws RemoteException {
        INfcControllerAlwaysOnListener iNfcControllerAlwaysOnListener =
                mock(INfcControllerAlwaysOnListener.class);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        adapterService.registerControllerAlwaysOnListener(iNfcControllerAlwaysOnListener);

        mNfcService.mAlwaysOnState = NfcAdapter.STATE_TURNING_ON;
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.ENABLE_DEFAULT);
        mLooper.dispatchAll();

        verify(iNfcControllerAlwaysOnListener).onControllerAlwaysOnChanged(anyBoolean());
    }

    @Test
    public void testSetNfcSecure() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(false);
        mNfcService.mIsSecureNfcEnabled = false;
        mNfcService.mIsHceCapable = true;
        adapterService.setNfcSecure(true);
        verify(mPreferencesEditor).putBoolean(anyString(), anyBoolean());
        verify(mPreferencesEditor, atLeastOnce()).apply();
        verify(mBackupManager).dataChanged();
        verify(mDeviceHost).setNfcSecure(true);
        verify(mNfcEventLog, times(2)).logEvent(any());
        verify(mCardEmulationManager).onTriggerRoutingTableUpdate();
        assertThat(mNfcService.getAndClearSecureNfcStateChange()).isTrue();
    }

    @Test
    public void testSetScreenState() throws RemoteException {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_OFF_LOCKED);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        when(mDeviceHost.getNciVersion()).thenReturn(NCI_VERSION_1_0);
        mNfcService.mIsWatchType = true;
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(mCardEmulationManager.isRequiresScreenOnServiceExist()).thenReturn(false);
        adapterService.setScreenState();
        mLooper.dispatchAll();
        verify(mDeviceHost).doSetScreenState(anyInt(), anyBoolean());
    }

    @Test
    public void testSetWlcEnabled() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        mNfcService.mIsWlcCapable = true;
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        adapterService.setWlcEnabled(true);
        verify(mPreferencesEditor).putBoolean(anyString(), anyBoolean());
        verify(mPreferencesEditor, atLeastOnce()).apply();
        verify(mBackupManager).dataChanged();
        verify(mBackupManager).dataChanged();
    }

    @Test
    public void testUnregisterControllerAlwaysOnListener() throws RemoteException {
        INfcControllerAlwaysOnListener iNfcControllerAlwaysOnListener =
                mock(INfcControllerAlwaysOnListener.class);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        adapterService.unregisterControllerAlwaysOnListener(iNfcControllerAlwaysOnListener);

        mNfcService.mAlwaysOnState = NfcAdapter.STATE_TURNING_ON;
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        mNfcService.mNfcAdapter.setControllerAlwaysOn(NfcOemExtension.ENABLE_DEFAULT);
        mLooper.dispatchAll();

        verify(iNfcControllerAlwaysOnListener, never()).onControllerAlwaysOnChanged(anyBoolean());
    }

    @Test
    public void testUnregisterOemExtensionCallback() throws RemoteException {
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback callback = mock(INfcOemExtensionCallback.class);
        IBinder binder = mock(IBinder.class);
        when(callback.asBinder()).thenReturn(binder);
        mNfcService.mNfcAdapter.registerOemExtensionCallback(callback);
        verify(binder).linkToDeath(any(), anyInt());
        ArgumentCaptor<INfcOemExtensionCallback> captor =
                ArgumentCaptor.forClass(INfcOemExtensionCallback.class);
        verify(mCardEmulationManager).setOemExtension(captor.capture());
        assertThat(captor.getValue()).isEqualTo(callback);

        mNfcService.mNfcAdapter.unregisterOemExtensionCallback(callback);
        verify(binder).unlinkToDeath(any(), anyInt());
        mNfcService.onHostCardEmulationActivated(Ndef.NDEF);
        verify(callback, times(1)).onCardEmulationActivated(anyBoolean());
    }

    @Test
    public void testSetRetailDemoModeEnabled() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mNfcAdapter.setRetailDemoModeEnabled(true);
        assertThat(mNfcService.mNfcAdapter.isRetailDemoModeEnabled()).isTrue();

        mNfcService.mNfcAdapter.setRetailDemoModeEnabled(false);
        assertThat(mNfcService.mNfcAdapter.isRetailDemoModeEnabled()).isFalse();
    }

    @Test
    public void testSetRetailDemoModeEnabled_flagDisabled() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(false);
        mNfcService.mNfcAdapter.setRetailDemoModeEnabled(true);
        assertThat(mNfcService.mNfcAdapter.isRetailDemoModeEnabled()).isFalse();
        assertThat(mNfcService.isRetailDemoModeEnabled()).isFalse();
    }

    @Test
    public void testSetRetailDemoModeEnabled_sameValue_noOp() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        clearInvocations(mNfcDispatcher);
        mNfcService.setRetailDemoModeEnabled(false);
        verify(mNfcDispatcher, never()).setRetailDemoModeEnabled(anyBoolean());

        mNfcService.setRetailDemoModeEnabled(true);
        verify(mNfcDispatcher).setRetailDemoModeEnabled(true);

        clearInvocations(mNfcDispatcher);
        mNfcService.setRetailDemoModeEnabled(true);
        verify(mNfcDispatcher, never()).setRetailDemoModeEnabled(anyBoolean());
    }

    @Test
    public void testSetRetailDemoModeEnabled_updatesDispatcherAndAppliesScreenState()
            throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        enableAndVerify();
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_OFF_LOCKED);

        mNfcService.setRetailDemoModeEnabled(true);
        assertThat(mNfcService.isRetailDemoModeEnabled()).isTrue();
        verify(mNfcDispatcher).setRetailDemoModeEnabled(true);

        mLooper.dispatchAll();
        verify(mDeviceHost, atLeastOnce()).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testEnableInternal_retailDemoMode_pollsWhenKeyguardLocked() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_OFF_LOCKED);

        mNfcService.mIsRetailDemoModeEnabled = true;
        mNfcService.mIsKeyguardLocked = true;

        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();

        assertThat(mNfcService.mScreenState).isEqualTo(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        verify(mDeviceHost, atLeastOnce()).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testEnableInternal_retailDemoModeDisabled_doesNotPollWhenKeyguardLocked()
            throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);

        mNfcService.mIsRetailDemoModeEnabled = false;
        mNfcService.mIsKeyguardLocked = true;

        clearInvocations(mDeviceHost);
        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();

        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testMsgApplyScreenState_retailDemoMode_pollsWhenKeyguardLocked() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        enableAndVerify();

        mNfcService.mIsKeyguardLocked = true;
        mNfcService.mIsRetailDemoModeEnabled = true;

        clearInvocations(mDeviceHost);
        Handler handler = mNfcService.getHandler();
        Message msg =
                handler.obtainMessage(
                        NfcService.MSG_APPLY_SCREEN_STATE,
                        (Object) ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        handler.handleMessage(msg);
        mLooper.dispatchAll();

        verify(mDeviceHost)
                .doSetScreenState(
                        eq(
                                ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED
                                        | ScreenStateHelper.SCREEN_POLLING_TAG_MASK),
                        anyBoolean());
    }

    @Test
    public void testMsgApplyScreenState_retailDemoModeDisabled_doesNotPollWhenKeyguardLocked()
            throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        enableAndVerify();

        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        mNfcService.mIsKeyguardLocked = true;
        mNfcService.mIsRetailDemoModeEnabled = false;

        clearInvocations(mDeviceHost);
        Handler handler = mNfcService.getHandler();
        Message msg =
                handler.obtainMessage(
                        NfcService.MSG_APPLY_SCREEN_STATE,
                        (Object) ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        handler.handleMessage(msg);
        mLooper.dispatchAll();

        verify(mDeviceHost)
                .doSetScreenState(eq(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED), anyBoolean());
    }

    @Test
    public void testRetailDemoMode_enforceAdminPermissions() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        doThrow(new SecurityException())
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(android.Manifest.permission.WRITE_SECURE_SETTINGS), any());

        assertThrows(
                SecurityException.class,
                () -> mNfcService.mNfcAdapter.setRetailDemoModeEnabled(true));
        assertThrows(
                SecurityException.class, () -> mNfcService.mNfcAdapter.isRetailDemoModeEnabled());
    }

    @Test
    public void testSetReaderModeOverwriteBlocked() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);
        assertThat(mNfcService.mNfcAdapter.isReaderModeOverwriteBlocked()).isTrue();

        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(false);
        assertThat(mNfcService.mNfcAdapter.isReaderModeOverwriteBlocked()).isFalse();
    }

    @Test
    public void testIsReaderModeAllowed() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mPollingDisableAllowed = true;

        // Default state: no disable recipients, so polling is allowed
        assertThat(mNfcService.mNfcAdapter.isReaderModeAllowed()).isTrue();

        // Privileged caller disables polling
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        IBinder disableBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.setReaderMode(
                disableBinder, null, NfcService.DISABLE_POLLING_FLAGS, null, PKG_NAME);

        // Overwrite not blocked yet: polling is still allowed
        assertThat(mNfcService.isReaderModeAllowed()).isTrue();

        // Block polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);

        // Polling is not allowed while disabled and blocked
        assertThat(mNfcService.isReaderModeAllowed()).isFalse();

        // Unblock overwrite: polling allowed again
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(false);
        assertThat(mNfcService.isReaderModeAllowed()).isTrue();

        // Turn NFC off: polling not allowed
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        assertThat(mNfcService.isReaderModeAllowed()).isFalse();

        // Cleanup
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mNfcAdapter.setReaderMode(disableBinder, null, 0, null, PKG_NAME);
    }

    @Test
    public void testSetReaderMode_blockedByOverwritePolicy() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mPollingDisableAllowed = true;

        // Privileged caller disables polling
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        IBinder disableBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.setReaderMode(
                disableBinder, null, NfcService.DISABLE_POLLING_FLAGS, null, PKG_NAME);
        assertThat(mNfcService.mReaderModeParams).isNotNull();
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcService.DISABLE_POLLING_FLAGS);

        // Block polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);

        // Non-privileged caller tries to enable reader mode - should be blocked
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(false);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_DENIED);
        when(mForegroundUtils.registerUidToBackgroundCallback(any(), anyInt())).thenReturn(true);
        IBinder appBinder = mock(IBinder.class);
        android.nfc.IAppCallback appCallback = mock(android.nfc.IAppCallback.class);
        mNfcService.mNfcAdapter.setReaderMode(
                appBinder, appCallback, NfcAdapter.FLAG_READER_NFC_A, null, "com.example.app");
        verify(appBinder, never()).linkToDeath(any(), anyInt());
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcService.DISABLE_POLLING_FLAGS);

        // Unblock polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(false);

        // Non-privileged caller tries again - should succeed
        mNfcService.mNfcAdapter.setReaderMode(
                appBinder, appCallback, NfcAdapter.FLAG_READER_NFC_A, null, "com.example.app");
        verify(appBinder, atLeastOnce()).linkToDeath(any(), anyInt());
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcAdapter.FLAG_READER_NFC_A);

        // Add a recipient with different PID to simulate camera service running in another process
        int cameraPid = Binder.getCallingPid() + 100;
        mNfcService.mPollingDisableDeathRecipients.put(
                cameraPid, mNfcService.new ReaderModeDeathRecipient());

        // Non-privileged caller disables reader mode - should restore DISABLE_POLLING_FLAGS
        mNfcService.mNfcAdapter.setReaderMode(appBinder, null, 0, null, "com.example.app");
        assertThat(mNfcService.mReaderModeParams).isNotNull();
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcService.DISABLE_POLLING_FLAGS);

        // Remove camera recipient and reset
        mNfcService.mPollingDisableDeathRecipients.remove(cameraPid);
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        mNfcService.mNfcAdapter.setReaderMode(disableBinder, null, 0, null, PKG_NAME);
        assertThat(mNfcService.mReaderModeParams).isNull();
    }

    @Test
    public void testUpdateDiscoveryTechnology_blockedByOverwritePolicy() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mPollingDisableAllowed = true;

        // Privileged caller disables polling
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        IBinder disableBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.setReaderMode(
                disableBinder, null, NfcService.DISABLE_POLLING_FLAGS, null, PKG_NAME);

        // Block polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);

        // Non-privileged caller tries to update discovery tech - should be blocked
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(false);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_DENIED);
        IBinder techBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                techBinder, 0x01, 0x01, "com.example.app");
        verify(techBinder, never()).linkToDeath(any(), anyInt());
        assertThat(mNfcService.mDiscoveryTechParams).isNull();

        // Unblock polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(false);

        // Non-privileged caller tries again - should succeed
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(
                techBinder, 0x01, 0x01, "com.example.app");
        verify(techBinder, atLeastOnce()).linkToDeath(any(), anyInt());
        assertThat(mNfcService.mDiscoveryTechParams).isNotNull();

        // Cleanup
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        mNfcService.mNfcAdapter.setReaderMode(disableBinder, null, 0, null, PKG_NAME);
    }

    @Test
    public void testSetReaderMode_privilegedCallerAllowedWhenOverwriteBlocked() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mPollingDisableAllowed = true;

        // Privileged caller disables polling
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        IBinder disableBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.setReaderMode(
                disableBinder, null, NfcService.DISABLE_POLLING_FLAGS, null, PKG_NAME);
        assertThat(mNfcService.mReaderModeParams).isNotNull();

        // Block polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);

        // Privileged caller enables reader mode - should succeed despite overwrite blocked
        IBinder appBinder = mock(IBinder.class);
        android.nfc.IAppCallback appCallback = mock(android.nfc.IAppCallback.class);
        mNfcService.mNfcAdapter.setReaderMode(
                appBinder, appCallback, NfcAdapter.FLAG_READER_NFC_A, null, PKG_NAME);
        verify(appBinder, atLeastOnce()).linkToDeath(any(), anyInt());
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcAdapter.FLAG_READER_NFC_A);

        // Cleanup
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(false);
        mNfcService.mNfcAdapter.setReaderMode(disableBinder, null, 0, null, PKG_NAME);
    }

    @Test
    public void testUpdateDiscoveryTechnology_privilegedCallerAllowedWhenOverwriteBlocked()
            throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mPollingDisableAllowed = true;

        // Privileged caller disables polling
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
        IBinder disableBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.setReaderMode(
                disableBinder, null, NfcService.DISABLE_POLLING_FLAGS, null, PKG_NAME);

        // Block polling overwrite
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);

        // Privileged caller updates discovery tech - should succeed despite overwrite blocked
        IBinder techBinder = mock(IBinder.class);
        mNfcService.mNfcAdapter.updateDiscoveryTechnology(techBinder, 0x01, 0x01, PKG_NAME);
        verify(techBinder, atLeastOnce()).linkToDeath(any(), anyInt());
        assertThat(mNfcService.mDiscoveryTechParams).isNotNull();

        // Cleanup
        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(false);
        mNfcService.mNfcAdapter.setReaderMode(disableBinder, null, 0, null, PKG_NAME);
    }

    @Test
    public void testReaderModeDeathRecipient_binderDied_withPollingDisableRecipients()
            throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        mNfcService.mState.set(NfcAdapter.STATE_ON);

        // Setup active reader mode params
        mNfcService.mReaderModeParams = mNfcService.new ReaderModeParams();
        mNfcService.mReaderModeParams.flags = NfcAdapter.FLAG_READER_NFC_A;

        // Add a polling disable death recipient
        mNfcService.mPollingDisableDeathRecipients.put(
                5678, mNfcService.new ReaderModeDeathRecipient());

        // App dies
        mNfcService.mReaderModeDeathRecipient.binderDied();

        // Reader mode params should be restored to DISABLE_POLLING_FLAGS
        assertThat(mNfcService.mReaderModeParams).isNotNull();
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcService.DISABLE_POLLING_FLAGS);

        // Cleanup
        mNfcService.mPollingDisableDeathRecipients.clear();
        mNfcService.mReaderModeParams = null;
    }

    @Test
    public void testReaderModeOverwriteBlocked_flagDisabled() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(false);
        mNfcService.mState.set(NfcAdapter.STATE_ON);

        mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true);
        assertThat(mNfcService.mNfcAdapter.isReaderModeOverwriteBlocked()).isFalse();
        assertThat(mNfcService.isReaderModeAllowed()).isTrue();
    }

    @Test
    public void testReaderModeOverwriteBlocked_enforceAdminPermissions() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcstack27q2Updates()).thenReturn(true);
        doThrow(new SecurityException())
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(android.Manifest.permission.WRITE_SECURE_SETTINGS), any());

        assertThrows(
                SecurityException.class,
                () -> mNfcService.mNfcAdapter.setReaderModeOverwriteBlocked(true));
        assertThrows(
                SecurityException.class,
                () -> mNfcService.mNfcAdapter.isReaderModeOverwriteBlocked());
    }

    @Test
    public void testDump_readerModeOverwriteBlocked() {
        mNfcService.mReaderModeOverwriteBlocked = true;
        java.io.StringWriter stringWriter = new java.io.StringWriter();
        java.io.PrintWriter printWriter = new java.io.PrintWriter(stringWriter);
        mNfcService.dump(null, printWriter, new String[0]);
        assertThat(stringWriter.toString()).contains("mReaderModeOverwriteBlocked=true");
    }

    @Test
    public void testUnregisterWlcStateListener() throws RemoteException {
        mNfcService.mIsWlcCapable = true;
        INfcWlcStateListener listener = mock(INfcWlcStateListener.class);
        mNfcService.mNfcAdapter.registerWlcStateListener(listener);
        Map<String, Integer> wlcDeviceInfo = new HashMap<>();
        wlcDeviceInfo.put(NfcCharging.VendorId, 1);
        wlcDeviceInfo.put(NfcCharging.TemperatureListener, 1);
        wlcDeviceInfo.put(NfcCharging.BatteryLevel, 1);
        wlcDeviceInfo.put(NfcCharging.State, 1);
        mNfcService.onWlcData(wlcDeviceInfo);
        verify(listener).onWlcStateChanged(any());

        mNfcService.mNfcAdapter.unregisterWlcStateListener(listener);
        mNfcService.onWlcData(wlcDeviceInfo);
        verify(listener, times(1)).onWlcStateChanged(any());
    }

    @Test
    public void testIsControllerAlwaysOn() throws RemoteException {
        mNfcService.mAlwaysOnState = NfcAdapter.STATE_ON;
        boolean result = mNfcService.mNfcAdapter.isControllerAlwaysOn();
        assertThat(result).isTrue();
    }

    @Test
    public void testDisableDta() throws RemoteException {
        mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        NfcService.sIsDtaMode = true;
        mNfcService.mNfcDtaService.disableDta();
        verify(mDeviceHost).disableDtaMode();
        assertThat(NfcService.sIsDtaMode).isFalse();
    }

    @Test
    public void testEnableClient() throws RemoteException {
        mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        boolean result = mNfcService.mNfcDtaService.enableClient("com.android.test", 0, 0, 0);
        assertThat(result).isFalse();
    }

    @Test
    public void testEnableDta() throws RemoteException {
        mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        NfcService.sIsDtaMode = false;
        mNfcService.mNfcDtaService.enableDta();
        verify(mDeviceHost).enableDtaMode();
        assertThat(NfcService.sIsDtaMode).isTrue();
    }

    @Test
    public void testEnableServer() throws RemoteException {
        mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        boolean result = mNfcService.mNfcDtaService.enableServer("com.android.test", 0, 0, 0, 0);
        assertThat(result).isFalse();
    }

    @Test
    public void testRegisterMessageService() throws RemoteException {
        mNfcService.mNfcAdapter.getNfcDtaInterface("com.android.test");
        boolean result = mNfcService.mNfcDtaService.registerMessageService("com.android.test");
        assertThat(result).isTrue();
    }

    @Test
    public void testPollingDelay() {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        when(tagEndpoint.reconnect()).thenReturn(false);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        msg.obj = tagEndpoint;
        handler.handleMessage(msg);
        verify(tagEndpoint).disconnect();
        verify(mDeviceHost).startStopPolling(false);
    }

    @Test
    public void testOnTagDisconnected() throws RemoteException {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        handler.handleMessage(msg);
        ArgumentCaptor<DeviceHost.TagDisconnectedCallback> callbackArgumentCaptor =
                ArgumentCaptor.forClass(DeviceHost.TagDisconnectedCallback.class);
        verify(tagEndpoint, atLeastOnce())
                .startPresenceChecking(anyInt(), callbackArgumentCaptor.capture());

        DeviceHost.TagDisconnectedCallback callback = callbackArgumentCaptor.getValue();
        Assert.assertNotNull(callback);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback oemExtensionCallback = mock(INfcOemExtensionCallback.class);
        when(oemExtensionCallback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(oemExtensionCallback);
        callback.onTagDisconnected();
        assertThat(mNfcService.mCookieUpToDate).isLessThan(0);
        verify(oemExtensionCallback).onTagConnected(false);
    }

    @Test
    public void testOnTagConnected_duplicateCallbackIgnored() throws RemoteException {
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;
        handler.handleMessage(msg);
        ArgumentCaptor<DeviceHost.TagDisconnectedCallback> callbackArgumentCaptor =
                ArgumentCaptor.forClass(DeviceHost.TagDisconnectedCallback.class);
        verify(tagEndpoint, atLeastOnce())
                .startPresenceChecking(anyInt(), callbackArgumentCaptor.capture());

        DeviceHost.TagDisconnectedCallback callback = callbackArgumentCaptor.getValue();
        Assert.assertNotNull(callback);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        INfcOemExtensionCallback oemExtensionCallback = mock(INfcOemExtensionCallback.class);
        when(oemExtensionCallback.asBinder()).thenReturn(mock(IBinder.class));
        mNfcService.mNfcAdapter.registerOemExtensionCallback(oemExtensionCallback);

        // First disconnect should trigger onTagConnected(false) once.
        callback.onTagDisconnected();
        verify(oemExtensionCallback, times(1)).onTagConnected(false);

        // Second disconnect (duplicate false state) should NOT trigger onTagConnected(false) again.
        callback.onTagDisconnected();
        verify(oemExtensionCallback, times(1)).onTagConnected(false);
    }

    @Test
    public void testSetFirmwareExitFrameTable() throws Exception {
        createNfcServiceWithoutStatsdUtils();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        ArgumentCaptor<ExitFrame[]> frameCaptor = ArgumentCaptor.forClass(ExitFrame[].class);
        ArgumentCaptor<byte[]> timeoutCaptor = ArgumentCaptor.forClass(byte[].class);
        when(mDeviceHost.setFirmwareExitFrameTable(any(), any())).thenReturn(true);

        boolean result =
                mNfcService.setFirmwareExitFrameTable(
                        Collections.singletonList(new ExitFrame("1234")), 5000);

        assertTrue("setFirmwareExitFrameTable should return true", result);
        verify(mDeviceHost)
                .setFirmwareExitFrameTable(frameCaptor.capture(), timeoutCaptor.capture());
        ExitFrame[] frames = frameCaptor.getValue();
        assertThat(frames).hasLength(1);
        assertThat(frames[0].getData()).isEqualTo(HexFormat.of().parseHex("1234"));
        byte[] timeoutBytes = timeoutCaptor.getValue();
        // 5000 in little-endian bytes
        assertArrayEquals(new byte[] {(byte) 0x88, 0x13}, timeoutBytes);
        verify(mStatsdUtils).logExitFrameTableChanged(1, 5000);
    }

    @Test
    public void testSetFirmwareExitFrameTable_largeTimeout() throws Exception {
        createNfcServiceWithoutStatsdUtils();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        ArgumentCaptor<byte[]> timeoutCaptor = ArgumentCaptor.forClass(byte[].class);
        when(mDeviceHost.setFirmwareExitFrameTable(any(), any())).thenReturn(true);

        boolean result =
                mNfcService.setFirmwareExitFrameTable(
                        Collections.singletonList(new ExitFrame("1234")), 500000);

        assertTrue("setFirmwareExitFrameTable should return true", result);
        verify(mDeviceHost).setFirmwareExitFrameTable(any(), timeoutCaptor.capture());
        byte[] timeoutBytes = timeoutCaptor.getValue();
        assertArrayEquals(new byte[] {(byte) 0xFF, (byte) 0xFF}, timeoutBytes);
        verify(mStatsdUtils).logExitFrameTableChanged(1, 500000);
    }

    @Test
    public void testSetFirmwareExitFrameTable_nfcDisabled() throws Exception {
        createNfcServiceWithoutStatsdUtils();
        mNfcService.mState.set(NfcAdapter.STATE_OFF);

        boolean result =
                mNfcService.setFirmwareExitFrameTable(
                        Collections.singletonList(new ExitFrame("1234")), 5000);

        assertFalse("setFirmwareExitFrameTable should return false", result);
        verify(mDeviceHost, never()).setFirmwareExitFrameTable(any(), any());
    }

    @Test
    public void testSetFirmwareExitFrameTable_hceActive() throws Exception {
        createNfcServiceWithoutStatsdUtils();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        when(mCardEmulationManager.isHostCardEmulationActivated()).thenReturn(true);

        boolean result =
                mNfcService.setFirmwareExitFrameTable(
                        Collections.singletonList(new ExitFrame("1234")), 5000);

        assertFalse("setFirmwareExitFrameTable should return false", result);
        verify(mDeviceHost, never()).setFirmwareExitFrameTable(any(), any());
    }

    @Test
    public void testApplyRouting_whenNfcDisabled_doesNothing() {
        // Set NFC state to OFF
        mNfcService.mState.set(NfcAdapter.STATE_OFF);

        // applyRouting is package-private, can be called directly from test
        mNfcService.applyRouting(true);

        // Verify that discovery methods on DeviceHost are not called, as applyRouting should return
        // early
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());
        verify(mDeviceHost, never()).disableDiscovery();
        verify(mDeviceHost, never()).commitRouting();
    }

    @Test
    public void testApplyRouting_whenNfcTurningOn_doesNothing() {
        // Set NFC state to TURNING_ON
        mNfcService.mState.set(NfcAdapter.STATE_TURNING_ON);

        // applyRouting is package-private, can be called directly from test
        mNfcService.applyRouting(true);

        // Verify that discovery methods on DeviceHost are not called,
        // as applyRouting should return early
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());
        verify(mDeviceHost, never()).disableDiscovery();
        verify(mDeviceHost, never()).commitRouting();
    }

    @Test
    public void testApplyRouting_whenNfcTurningOff_doesNothing() {
        // Set NFC state to TURNING_OFF
        mNfcService.mState.set(NfcAdapter.STATE_TURNING_OFF);

        // applyRouting is package-private, can be called directly from test
        mNfcService.applyRouting(true);

        // Verify that discovery methods on DeviceHost are not called,
        // as applyRouting should return early
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());
        verify(mDeviceHost, never()).disableDiscovery();
        verify(mDeviceHost, never()).commitRouting();
    }

    @Test
    public void testApplyRouting_whenNfcEnabled_forcesUpdate() {
        // Set NFC state to ON
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        mNfcService.mIsReaderOptionEnabled = true;

        // applyRouting is package-private, can be called directly from test
        // This will cover the creation, start, and cancellation of mRoutingWatchDog
        mNfcService.applyRouting(true);

        // Verify that discovery methods on DeviceHost are called
        verify(mDeviceHost).enableDiscovery(any(NfcDiscoveryParameters.class), anyBoolean());
    }

    @Test
    public void cancelRoutingWatchDog_whenWatchdogIsNull_doesNotCrash() {
        // Should not crash when watchdog is null
        mNfcService.cancelRoutingWatchDog();
    }

    @Test
    public void testDeviceSupportsNfcSecure_HceAndSecureNfcCapable_ReturnsTrue() {
        // Arrange: HCE is capable and secure NFC is configured as capable
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))
                .thenReturn(true);
        when(mDeviceConfigFacade.isSecureNfcCapable()).thenReturn(true);

        // Act: Create a new NfcService instance to apply the new configuration
        createNfcService();

        // Assert: deviceSupportsNfcSecure should be true
        assertTrue(mNfcService.mNfcAdapter.deviceSupportsNfcSecure());
    }

    @Test
    public void testDeviceSupportsNfcSecure_HceCapableAndNotSecureNfcCapable_ReturnsFalse() {
        // Arrange: HCE is capable but secure NFC is not configured as capable
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))
                .thenReturn(true);
        when(mDeviceConfigFacade.isSecureNfcCapable()).thenReturn(false);

        // Act: Create a new NfcService instance to apply the new configuration
        createNfcService();

        // Assert: deviceSupportsNfcSecure should be false
        assertFalse(mNfcService.mNfcAdapter.deviceSupportsNfcSecure());
    }

    @Test
    public void testDeviceSupportsNfcSecure_NotHceCapableAndSecureNfcCapable_ReturnsFalse() {
        // Arrange: HCE is not capable but secure NFC is configured as capable
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))
                .thenReturn(false);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION_NFCF))
                .thenReturn(false);
        when(mDeviceConfigFacade.isSecureNfcCapable()).thenReturn(true);

        // Act: Create a new NfcService instance to apply the new configuration
        createNfcService();

        // Assert: deviceSupportsNfcSecure should be false
        assertFalse(mNfcService.mNfcAdapter.deviceSupportsNfcSecure());
    }

    @Test
    public void testDeviceSupportsNfcSecure_NotHceCapableAndNotSecureNfcCapable_ReturnsFalse() {
        // Arrange: HCE is not capable and secure NFC is not configured as capable
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION))
                .thenReturn(false);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION_NFCF))
                .thenReturn(false);
        when(mDeviceConfigFacade.isSecureNfcCapable()).thenReturn(false);

        // Act: Create a new NfcService instance to apply the new configuration
        createNfcService();

        // Assert: deviceSupportsNfcSecure should be false
        assertFalse(mNfcService.mNfcAdapter.deviceSupportsNfcSecure());
    }

    private DeviceHost.TagEndpoint setupMockTagEndpoint() {
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        return mockTagEndpoint;
    }

    @Test
    public void onRfDiscoveryEvent_discoveryStopped_stopsPresenceChecking() {
        // Arrange
        DeviceHost.TagEndpoint mockTagEndpoint = setupMockTagEndpoint();
        DeviceHost.DeviceHostListener listener = mDeviceHostListener.getValue();

        // Act
        listener.onRfDiscoveryEvent(false);
        mLooper.dispatchAll();

        // Assert
        verify(mockTagEndpoint, never()).stopPresenceChecking(anyBoolean());
    }

    @Test
    public void onRfDiscoveryEvent_discoveryStarted_doesNotStopPresenceChecking() {
        // Arrange
        DeviceHost.TagEndpoint mockTagEndpoint = setupMockTagEndpoint();
        DeviceHost.DeviceHostListener listener = mDeviceHostListener.getValue();

        // Act
        listener.onRfDiscoveryEvent(true);

        // Assert
        verify(mockTagEndpoint, never()).stopPresenceChecking(anyBoolean());
    }

    @Test
    public void onTagRfDiscovered_tagNotDiscovered_stopsPresenceChecking() {
        // Arrange
        DeviceHost.TagEndpoint mockTagEndpoint = setupMockTagEndpoint();
        DeviceHost.DeviceHostListener listener = mDeviceHostListener.getValue();

        // Act
        listener.onTagRfDiscovered(false);
        mLooper.dispatchAll();

        // Assert
        verify(mockTagEndpoint, never()).stopPresenceChecking(anyBoolean());
    }

    @Test
    public void onTagRfDiscovered_tagDiscovered_doesNotStopPresenceChecking() {
        // Arrange
        DeviceHost.TagEndpoint mockTagEndpoint = setupMockTagEndpoint();
        DeviceHost.DeviceHostListener listener = mDeviceHostListener.getValue();

        // Act
        listener.onTagRfDiscovered(true);

        // Assert
        verify(mockTagEndpoint, never()).stopPresenceChecking(anyBoolean());
    }

    private DeviceHost.TagEndpoint setupGestureExchangeTest(
            android.nfc.IReaderCallback gestureCallback) throws RemoteException {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mNfcAdapter.registerGestureExchangeCallback(gestureCallback);

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.ISO_DEP);
        when(tagEndpoint.getUid()).thenReturn(new byte[] {0x01, 0x02});
        when(tagEndpoint.getTechList()).thenReturn(new int[] {TagTechnology.ISO_DEP});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {new Bundle()});
        when(tagEndpoint.getHandle()).thenReturn(1);

        byte[] respData = new byte[] {(byte) 0x90, 0x00};
        when(tagEndpoint.transceive(any(), eq(false), any())).thenReturn(respData);

        mNfcService.mGestureExchangeEnabled = true;
        return tagEndpoint;
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_SdkAtLeastC() throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(true);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        DeviceHost.TagEndpoint tagEndpoint = setupGestureExchangeTest(gestureCallback);
        msg.obj = tagEndpoint;

        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_COMPONENT_SETTINGS_KEY)))
                .thenReturn("some_component");
        mNfcService.mCookieUpToDate = -1;

        handler.handleMessage(msg);

        Assert.assertNotEquals(-1, mNfcService.mCookieUpToDate);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        verify(gestureCallback).onTagDiscovered(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_CookieAlreadySet_SdkAtLeastC()
            throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(true);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        DeviceHost.TagEndpoint tagEndpoint = setupGestureExchangeTest(gestureCallback);
        msg.obj = tagEndpoint;

        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_COMPONENT_SETTINGS_KEY)))
                .thenReturn("some_component");
        mNfcService.mCookieUpToDate = 12345L;

        handler.handleMessage(msg);

        Assert.assertNotEquals(12345L, mNfcService.mCookieUpToDate);
        Assert.assertTrue(mNfcService.mCookieUpToDate >= 0);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        verify(gestureCallback).onTagDiscovered(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_SdkBelowC() throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(false);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        DeviceHost.TagEndpoint tagEndpoint = setupGestureExchangeTest(gestureCallback);
        msg.obj = tagEndpoint;

        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_COMPONENT_SETTINGS_KEY)))
                .thenReturn("some_component");
        mNfcService.mCookieUpToDate = -1;

        handler.handleMessage(msg);

        Assert.assertNotEquals(-1, mNfcService.mCookieUpToDate);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        verify(gestureCallback, never()).onTagDiscovered(any());
        verify(mNfcDispatcher).dispatchTag(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_Secondary_SdkAtLeastC() throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(true);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        DeviceHost.TagEndpoint tagEndpoint = setupGestureExchangeTest(gestureCallback);
        msg.obj = tagEndpoint;

        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_SECONDARY_AID_SETTINGS_KEY)))
                .thenReturn("A00000047609");
        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_COMPONENT_SETTINGS_KEY)))
                .thenReturn("some_component");
        mNfcService.mCookieUpToDate = -1;

        handler.handleMessage(msg);

        Assert.assertNotEquals(-1, mNfcService.mCookieUpToDate);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        verify(gestureCallback).onTagDiscovered(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_Secondary_SdkBelowC() throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(false);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        DeviceHost.TagEndpoint tagEndpoint = setupGestureExchangeTest(gestureCallback);
        msg.obj = tagEndpoint;

        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_SECONDARY_AID_SETTINGS_KEY)))
                .thenReturn("A00000047609");
        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_COMPONENT_SETTINGS_KEY)))
                .thenReturn("some_component");
        mNfcService.mCookieUpToDate = -1;

        handler.handleMessage(msg);

        Assert.assertNotEquals(-1, mNfcService.mCookieUpToDate);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        verify(gestureCallback, never()).onTagDiscovered(any());
        verify(mNfcDispatcher).dispatchTag(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_MultiProtocol_SwitchesToIsoDep()
            throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(true);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mNfcAdapter.registerGestureExchangeCallback(gestureCallback);

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.MIFARE_CLASSIC);
        when(tagEndpoint.getUid()).thenReturn(new byte[] {0x01, 0x02});
        when(tagEndpoint.getTechList())
                .thenReturn(new int[] {TagTechnology.MIFARE_CLASSIC, TagTechnology.ISO_DEP});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {new Bundle(), new Bundle()});
        when(tagEndpoint.getHandle()).thenReturn(1);
        when(tagEndpoint.connect(TagTechnology.ISO_DEP)).thenReturn(true);

        byte[] respData = new byte[] {(byte) 0x90, 0x00};
        when(tagEndpoint.transceive(any(), eq(false), any())).thenReturn(respData);

        mNfcService.mGestureExchangeEnabled = true;
        msg.obj = tagEndpoint;

        when(android.provider.Settings.Secure.getString(
                        any(), eq(NfcService.GESTURE_EXCHANGE_COMPONENT_SETTINGS_KEY)))
                .thenReturn("some_component");
        mNfcService.mCookieUpToDate = -1;

        handler.handleMessage(msg);

        verify(tagEndpoint).connect(TagTechnology.ISO_DEP);
        Assert.assertNotEquals(-1, mNfcService.mCookieUpToDate);
        verify(tagEndpoint, atLeastOnce()).startPresenceChecking(anyInt(), any());
        verify(gestureCallback).onTagDiscovered(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_MultiProtocol_ConnectIsoDepFails()
            throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(true);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        android.nfc.IReaderCallback gestureCallback = mock(android.nfc.IReaderCallback.class);
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mNfcAdapter.registerGestureExchangeCallback(gestureCallback);

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.MIFARE_CLASSIC);
        when(tagEndpoint.getUid()).thenReturn(new byte[] {0x01, 0x02});
        when(tagEndpoint.getTechList())
                .thenReturn(new int[] {TagTechnology.MIFARE_CLASSIC, TagTechnology.ISO_DEP});
        when(tagEndpoint.getTechExtras()).thenReturn(new Bundle[] {new Bundle(), new Bundle()});
        when(tagEndpoint.getHandle()).thenReturn(1);
        when(tagEndpoint.connect(TagTechnology.ISO_DEP)).thenReturn(false);

        mNfcService.mGestureExchangeEnabled = true;
        msg.obj = tagEndpoint;

        handler.handleMessage(msg);

        verify(tagEndpoint).connect(TagTechnology.ISO_DEP);
        verify(gestureCallback, never()).onTagDiscovered(any());
    }

    @Test
    public void testMsg_Ndef_Tag_GestureExchange_NullTechList_NoNpe() throws RemoteException {
        when(SdkLevel.isAtLeastC()).thenReturn(true);
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getTechList()).thenReturn(null);

        mNfcService.mGestureExchangeEnabled = true;
        msg.obj = tagEndpoint;

        handler.handleMessage(msg);

        verify(tagEndpoint, never()).connect(anyInt());
    }

    @Test
    public void testGetT4tNfceeAid() {
        byte[] aidBytes = {(byte) 0xD2, 0x76, 0x00, 0x00, (byte) 0x85, 0x01, 0x01};
        when(mDeviceHost.getT4tNfceeAid()).thenReturn(aidBytes);
        String aid = mNfcService.getT4tNfceeAid();
        assertThat(aid).isEqualTo("D2760000850101");

        when(mDeviceHost.getT4tNfceeAid()).thenReturn(null);
        aid = mNfcService.getT4tNfceeAid();
        assertThat(aid).isNull();
    }

    @Test
    public void testUpdateProvisioningMode_True() {
        clearInvocations(mNfcDispatcher, mScreenStateHelper, mDeviceHost);
        mNfcService.mInProvisionMode = false;

        when(mScreenStateHelper.checkScreenStateProvisionMode())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_LOCKED);

        mNfcService.updateProvisioningMode(true);
        mLooper.dispatchAll();

        assertTrue(mNfcService.mInProvisionMode);
        verify(mNfcDispatcher).setProvisioningMode(true);
        verify(mScreenStateHelper).checkScreenStateProvisionMode();
        verify(mDeviceHost)
                .doSetScreenState(eq(ScreenStateHelper.SCREEN_STATE_ON_LOCKED), anyBoolean());
    }

    @Test
    public void testUpdateProvisioningMode_False() {
        clearInvocations(mNfcDispatcher, mScreenStateHelper, mDeviceHost);
        mNfcService.mInProvisionMode = true;

        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);

        mNfcService.updateProvisioningMode(false);
        mLooper.dispatchAll();

        assertFalse(mNfcService.mInProvisionMode);
        verify(mNfcDispatcher).setProvisioningMode(false);
        verify(mScreenStateHelper).checkScreenState();
        verify(mDeviceHost)
                .doSetScreenState(
                        eq(
                                ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED
                                        | ScreenStateHelper.SCREEN_POLLING_TAG_MASK),
                        anyBoolean());
    }

    @Test
    public void testUpdateProvisioningMode_NoChange() {
        clearInvocations(mNfcDispatcher, mScreenStateHelper);
        mNfcService.mInProvisionMode = false;

        mNfcService.updateProvisioningMode(false);

        verify(mNfcDispatcher, never()).setProvisioningMode(anyBoolean());
    }

    @Test
    public void testDeviceProvisionedContentObserverRegistration() {
        NfcInjector mockNfcInjector = mock(NfcInjector.class);
        when(mockNfcInjector.getMainLooper()).thenReturn(mLooper.getLooper());
        when(mockNfcInjector.getNfcEventLog()).thenReturn(mNfcEventLog);
        when(mockNfcInjector.makeDeviceHost(any())).thenReturn(mDeviceHost);
        when(mockNfcInjector.getScreenStateHelper()).thenReturn(mScreenStateHelper);
        when(mockNfcInjector.getNfcDiagnostics()).thenReturn(mNfcDiagnostics);
        when(mockNfcInjector.getDeviceConfigFacade()).thenReturn(mDeviceConfigFacade);
        when(mockNfcInjector.getNfcManagerRegisterer()).thenReturn(mNfcManagerRegisterer);
        when(mockNfcInjector.getBackupManager()).thenReturn(mBackupManager);
        when(mockNfcInjector.getNfcDispatcher()).thenReturn(mNfcDispatcher);
        when(mockNfcInjector.getNfcUnlockManager()).thenReturn(mNfcUnlockManager);
        when(mockNfcInjector.isSatelliteModeSensitive()).thenReturn(true);
        when(mockNfcInjector.getCardEmulationManager()).thenReturn(mCardEmulationManager);
        when(mockNfcInjector.getNfcCharging(mDeviceHost)).thenReturn(mNfcCharging);
        when(mockNfcInjector.getNfcBroadcastLooper()).thenReturn(mLooper.getLooper());
        when(mockNfcInjector.isNfcProvisioningEnabled()).thenReturn(true);
        when(mockNfcInjector.isInProvisionMode()).thenReturn(false);

        ArgumentCaptor<ContentObserver> observerCaptor =
                ArgumentCaptor.forClass(ContentObserver.class);

        NfcService testNfcService = new NfcService(mApplication, mockNfcInjector);
        mLooper.dispatchAll();

        verify(mContentResolver)
                .registerContentObserver(
                        eq(
                                android.provider.Settings.Global.getUriFor(
                                        android.provider.Settings.Global.DEVICE_PROVISIONED)),
                        eq(false),
                        observerCaptor.capture());

        ContentObserver observer = observerCaptor.getValue();
        assertThat(observer).isNotNull();

        clearInvocations(mNfcDispatcher, mScreenStateHelper, mDeviceHost);
        when(mockNfcInjector.isInProvisionMode()).thenReturn(true);
        when(mScreenStateHelper.checkScreenStateProvisionMode())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_LOCKED);

        observer.onChange(false);
        mLooper.dispatchAll();

        assertTrue(testNfcService.mInProvisionMode);
        verify(mNfcDispatcher).setProvisioningMode(true);
        verify(mDeviceHost)
                .doSetScreenState(eq(ScreenStateHelper.SCREEN_STATE_ON_LOCKED), anyBoolean());
    }

    @Test
    public void testDeviceLockedStateChanged_duringWlc() throws Exception {
        when(SdkLevel.isAtLeastC()).thenCallRealMethod();
        if (!SdkLevel.isAtLeastC()) return;
        createNfcService();
        mNfcService.mIsWlcCapable = true;
        mNfcCharging.NfcChargingOnGoing = true;
        mNfcService.mPendingPowerStateUpdate = false;

        java.lang.reflect.Field field =
                NfcService.class.getDeclaredField("mDeviceLockedStateListener");
        field.setAccessible(true);
        android.app.KeyguardManager.DeviceLockedStateListener listener =
                (android.app.KeyguardManager.DeviceLockedStateListener) field.get(mNfcService);

        clearInvocations(mScreenStateHelper);

        listener.onDeviceLockedStateChanged(true);

        assertThat(mNfcService.mPendingPowerStateUpdate).isTrue();
        verify(mScreenStateHelper, never()).checkScreenState();
    }

    @Test
    public void testStoreNativeCrashLogs() {
        mNfcService.storeNativeCrashLogs();
    }

    @Test
    public void testConcurrentApplyRouting_threadSafe() throws Exception {
        enableAndVerify();
        int numThreads = 10;
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger successCount =
                new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newFixedThreadPool(numThreads);

        for (int i = 0; i < numThreads; i++) {
            final boolean force = (i % 2 == 0);
            executor.submit(
                    () -> {
                        try {
                            latch.await();
                            mNfcService.applyRouting(force);
                            successCount.incrementAndGet();
                        } catch (Exception e) {
                            // unexpected exception
                        }
                    });
        }

        latch.countDown();
        executor.shutdown();
        assertTrue(executor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(numThreads, successCount.get());
    }

    @Test
    public void testSetPollAOnlyDuringNdefWorkaround() throws Exception {
        enableAndVerify();
        mNfcService.setPollAOnlyDuringNdefWorkaround(true);
        assertTrue(mNfcService.isPollAOnlyDuringNdefWorkaround());
        // Redundant call (no-op branch)
        mNfcService.setPollAOnlyDuringNdefWorkaround(true);
        assertTrue(mNfcService.isPollAOnlyDuringNdefWorkaround());
        mNfcService.setPollAOnlyDuringNdefWorkaround(false);
        assertFalse(mNfcService.isPollAOnlyDuringNdefWorkaround());
    }

    @Test
    public void testSetPollAOnlyDuringNdefWorkaround_nfcDisabled() {
        mNfcService.mState.set(NfcAdapter.STATE_OFF);
        mNfcService.setPollAOnlyDuringNdefWorkaround(true);
        assertTrue(mNfcService.isPollAOnlyDuringNdefWorkaround());
        mNfcService.setPollAOnlyDuringNdefWorkaround(false);
        assertFalse(mNfcService.isPollAOnlyDuringNdefWorkaround());
    }

    @Test
    public void testSetPollAOnlyDuringNdefWorkaround_discoveryParameters() throws Exception {
        enableAndVerify();
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;

        // Non-reader mode with Poll A only workaround
        mNfcService.mReaderModeParams = null;
        mNfcService.setPollAOnlyDuringNdefWorkaround(true);
        assertTrue(mNfcService.isPollAOnlyDuringNdefWorkaround());
        mNfcService.applyRouting(true);

        // Reader mode enabled with Poll A only workaround
        NfcService.ReaderModeParams readerParams = mNfcService.new ReaderModeParams();
        readerParams.flags = NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B;
        mNfcService.mReaderModeParams = readerParams;
        mNfcService.applyRouting(true);

        // Turn off workaround
        mNfcService.setPollAOnlyDuringNdefWorkaround(false);
        assertFalse(mNfcService.isPollAOnlyDuringNdefWorkaround());
        mNfcService.applyRouting(true);
    }

    @Test
    public void testSetReaderMode_withPrimaryAnnotation_whenNotSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(false);

        Bundle extras = new Bundle();
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION, new byte[] {0x01, 0x02});
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNull(mNfcService.mReaderModeParams);
    }

    @Test
    public void testSetReaderMode_withVendorExtensionAnnotation_whenNotSupported()
            throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(false);

        Bundle extras = new Bundle();
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION_VENDOR_EXTENSION,
                new byte[] {0x03, 0x04});
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNull(mNfcService.mReaderModeParams);
    }

    @Test
    public void testSetReaderMode_withBothAnnotations_whenNotSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(false);

        Bundle extras = new Bundle();
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION, new byte[] {0x01, 0x02});
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION_VENDOR_EXTENSION,
                new byte[] {0x03, 0x04});
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNull(mNfcService.mReaderModeParams);
    }

    @Test
    public void testSetReaderMode_withPrimaryAnnotation_whenSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(true);

        byte[] primaryAnnotation = new byte[] {0x01, 0x02};
        Bundle extras = new Bundle();
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION, primaryAnnotation);
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNotNull(mNfcService.mReaderModeParams);
        Assert.assertArrayEquals(primaryAnnotation, mNfcService.mReaderModeParams.annotation);
        Assert.assertNull(mNfcService.mReaderModeParams.extra_annotation);
    }

    @Test
    public void testSetReaderMode_withVendorExtensionAnnotation_whenSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(true);

        byte[] vendorAnnotation = new byte[] {0x03, 0x04};
        Bundle extras = new Bundle();
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION_VENDOR_EXTENSION,
                vendorAnnotation);
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNotNull(mNfcService.mReaderModeParams);
        Assert.assertNull(mNfcService.mReaderModeParams.annotation);
        Assert.assertArrayEquals(vendorAnnotation, mNfcService.mReaderModeParams.extra_annotation);
    }

    @Test
    public void testSetReaderMode_withBothAnnotations_whenSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(true);

        byte[] primaryAnnotation = new byte[] {0x01, 0x02};
        byte[] vendorAnnotation = new byte[] {0x03, 0x04};
        Bundle extras = new Bundle();
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION, primaryAnnotation);
        extras.putByteArray(
                NfcAdapter.EXTRA_READER_TECH_A_POLLING_LOOP_ANNOTATION_VENDOR_EXTENSION,
                vendorAnnotation);
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNotNull(mNfcService.mReaderModeParams);
        Assert.assertArrayEquals(primaryAnnotation, mNfcService.mReaderModeParams.annotation);
        Assert.assertArrayEquals(vendorAnnotation, mNfcService.mReaderModeParams.extra_annotation);
    }

    @Test
    public void testSetReaderMode_withoutAnnotation_whenNotSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(false);

        Bundle extras = new Bundle();
        extras.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 500);
        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, extras, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNotNull(mNfcService.mReaderModeParams);
        Assert.assertEquals(500, mNfcService.mReaderModeParams.presenceCheckDelay);
        Assert.assertNull(mNfcService.mReaderModeParams.annotation);
        Assert.assertNull(mNfcService.mReaderModeParams.extra_annotation);
    }

    @Test
    public void testSetReaderMode_withNullExtras_whenNotSupported() throws Exception {
        enableAndVerify();
        when(mDeviceHost.isReaderModeAnnotationSupported()).thenReturn(false);

        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, null, PKG_NAME);
        mLooper.dispatchAll();

        Assert.assertNotNull(mNfcService.mReaderModeParams);
        Assert.assertNull(mNfcService.mReaderModeParams.annotation);
        Assert.assertNull(mNfcService.mReaderModeParams.extra_annotation);
    }

    @Test
    public void testComputeDiscoveryParameters_withReaderModeAnnotations() {
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        NfcService.ReaderModeParams readerParams = mNfcService.new ReaderModeParams();
        readerParams.flags = NfcAdapter.FLAG_READER_NFC_A;
        byte[] annotation = new byte[] {0x01, 0x02};
        byte[] extraAnnotation = new byte[] {0x03, 0x04};
        readerParams.annotation = annotation;
        readerParams.extra_annotation = extraAnnotation;
        mNfcService.mReaderModeParams = readerParams;

        mNfcService.applyRouting(true);

        ArgumentCaptor<NfcDiscoveryParameters> captor =
                ArgumentCaptor.forClass(NfcDiscoveryParameters.class);
        verify(mDeviceHost, atLeastOnce()).enableDiscovery(captor.capture(), anyBoolean());
        NfcDiscoveryParameters params = captor.getValue();
        Assert.assertNotNull(params);
        Assert.assertArrayEquals(annotation, params.techAPollingLoopAnnotation());
        Assert.assertArrayEquals(extraAnnotation, params.extraAnnotation());
    }

    @Test
    public void testSetReaderMode_whenGestureTagConnected_disconnectsTagAndAppliesRouting()
            throws Exception {
        enableAndVerify();
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mockTagEndpoint.isPresent()).thenReturn(true);
        when(mockTagEndpoint.getHandle()).thenReturn(1);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        mNfcService.mGestureTagConnected = true;
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;

        clearInvocations(mDeviceHost);

        IBinder token = new Binder();
        IAppCallback callback = mock(IAppCallback.class);
        int flags = NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B;

        mNfcService.mNfcAdapter.setReaderMode(token, callback, flags, null, PKG_NAME);

        verify(mockTagEndpoint).stopPresenceChecking(eq(false));
        verify(mockTagEndpoint).disconnect();
        assertFalse(mNfcService.mGestureTagConnected);
        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testSetReaderMode_whenGestureTagNotConnected_doesNotDisconnectTag()
            throws Exception {
        enableAndVerify();
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mockTagEndpoint.isPresent()).thenReturn(true);
        when(mockTagEndpoint.getHandle()).thenReturn(1);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        mNfcService.mGestureTagConnected = false;
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;

        clearInvocations(mDeviceHost);

        IBinder token = new Binder();
        IAppCallback callback = mock(IAppCallback.class);
        int flags = NfcAdapter.FLAG_READER_NFC_A;

        mNfcService.mNfcAdapter.setReaderMode(token, callback, flags, null, PKG_NAME);

        verify(mockTagEndpoint, never()).disconnect();
    }

    @Test
    public void testSetReaderMode_disableReaderMode_appliesPendingDiscoveryParameters()
            throws Exception {
        enableAndVerify();
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        mNfcService.mPendingDiscoveryParameters = true;

        clearInvocations(mDeviceHost);

        IBinder token = new Binder();
        mNfcService.mNfcAdapter.setReaderMode(token, null, 0, null, PKG_NAME);

        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testApplyRouting_whenTagConnected_defersDiscoveryUpdateUntilTagLoss()
            throws Exception {
        enableAndVerify();
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mockTagEndpoint.isPresent()).thenReturn(true);
        when(mockTagEndpoint.getHandle()).thenReturn(1);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;

        clearInvocations(mDeviceHost);

        // When tag is connected, applyRouting should defer update
        mNfcService.applyRouting(false);

        assertTrue(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());

        // When tag loss occurs, tag is no longer present
        when(mockTagEndpoint.isPresent()).thenReturn(false);
        mNfcService.StopPresenceChecking(false);

        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testApplyRouting_whenScreenLockedOrOff_doesNotDeferEvenIfTagPresent()
            throws Exception {
        enableAndVerify();
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mockTagEndpoint.isPresent()).thenReturn(true);
        when(mockTagEndpoint.getHandle()).thenReturn(1);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_LOCKED;
        mNfcService.mPendingDiscoveryParameters = true;

        clearInvocations(mDeviceHost);

        mNfcService.applyRouting(false);

        assertFalse(mNfcService.mPendingDiscoveryParameters);
        assertFalse(mNfcService.getHandler().hasMessages(NfcService.MSG_RESUME_POLLING));
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testApplyRouting_whenNoTagPresent_clearsPendingDiscoveryParams() throws Exception {
        enableAndVerify();
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        mNfcService.mPendingDiscoveryParameters = true;
        Handler handler = mNfcService.getHandler();
        handler.sendMessageDelayed(handler.obtainMessage(NfcService.MSG_RESUME_POLLING), 5000);
        assertTrue(handler.hasMessages(NfcService.MSG_RESUME_POLLING));

        clearInvocations(mDeviceHost);

        mNfcService.applyRouting(false);

        assertFalse(mNfcService.mPendingDiscoveryParameters);
        assertFalse(handler.hasMessages(NfcService.MSG_RESUME_POLLING));
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testOnTagDisconnected_appliesPendingDiscoveryParameters() throws Exception {
        enableAndVerify();
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mockTagEndpoint.isPresent()).thenReturn(true);
        when(mockTagEndpoint.getHandle()).thenReturn(42);
        mNfcService.mObjectMap.put(42, mockTagEndpoint);
        mNfcService.mGestureTagConnected = true;
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;

        clearInvocations(mDeviceHost);

        mNfcService.applyRouting(false);

        assertTrue(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());

        // When tag disconnect callback triggers, pending routing update is applied
        when(mockTagEndpoint.isPresent()).thenReturn(false);
        mNfcService.onTagDisconnectedInternal();

        assertFalse(mNfcService.mGestureTagConnected);
        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testOnTagDisconnectedInternal_resetsAllStateAndTriggersCallbacks()
            throws Exception {
        enableAndVerify();
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;
        mNfcService.mCookieUpToDate = 123;
        mNfcService.mDispatchedUid = 1000;
        mNfcService.mGestureTagConnected = true;

        INfcOemExtensionCallback mockOemCallback = mock(INfcOemExtensionCallback.class);
        when(mockOemCallback.asBinder()).thenReturn(mock(IBinder.class));
        doAnswer(
                        invocation -> {
                            ResultReceiver r = invocation.getArgument(0);
                            if (r != null) {
                                r.send(0, null);
                            }
                            return null;
                        })
                .when(mockOemCallback)
                .onApplyRouting(any());
        mNfcService.mNfcAdapter.registerOemExtensionCallback(mockOemCallback);

        NfcService.ReaderModeParams readerParams = mNfcService.new ReaderModeParams();
        IAppCallback mockReaderCallback = mock(IAppCallback.class);
        readerParams.callback = mockReaderCallback;
        readerParams.flags = NfcAdapter.FLAG_READER_NFC_A;
        mNfcService.mReaderModeParams = readerParams;

        Tag mockTag = mock(Tag.class);
        mNfcService.mTagObjectMap.put(1, mockTag);
        mNfcService.mCurrentDiscoveryParameters = NfcDiscoveryParameters.getNfcOffParameters();

        clearInvocations(mDeviceHost, mCardEmulationManager);

        mNfcService.onTagDisconnectedInternal();

        Assert.assertEquals(-1, mNfcService.mCookieUpToDate);
        Assert.assertEquals(Process.INVALID_UID, mNfcService.mDispatchedUid);
        Assert.assertFalse(mNfcService.mGestureTagConnected);
        verify(mockOemCallback).onTagConnected(false);
        verify(mockReaderCallback).onTagLost(eq(mockTag));
        verify(mCardEmulationManager).onTagDisconnected();
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testOnTagDisconnectedInternal_nullCardEmulationManager_andOemCallbackException()
            throws Exception {
        enableAndVerify();
        mNfcService.mCardEmulationManager = null;

        INfcOemExtensionCallback mockOemCallback = mock(INfcOemExtensionCallback.class);
        when(mockOemCallback.asBinder()).thenReturn(mock(IBinder.class));
        doAnswer(
                        invocation -> {
                            ResultReceiver r = invocation.getArgument(0);
                            if (r != null) {
                                r.send(0, null);
                            }
                            return null;
                        })
                .when(mockOemCallback)
                .onApplyRouting(any());
        doThrow(new RemoteException()).when(mockOemCallback).onTagConnected(anyBoolean());
        mNfcService.mNfcAdapter.registerOemExtensionCallback(mockOemCallback);

        mNfcService.onTagDisconnectedInternal();

        Assert.assertEquals(-1, mNfcService.mCookieUpToDate);
        Assert.assertEquals(Process.INVALID_UID, mNfcService.mDispatchedUid);
        Assert.assertFalse(mNfcService.mGestureTagConnected);
    }

    @Test
    public void testStopPresenceChecking_branches() throws Exception {
        enableAndVerify();

        // Branch: isShutdown == true, mPendingDiscoveryParameters == true
        mNfcService.mPendingDiscoveryParameters = true;
        clearInvocations(mDeviceHost);
        mNfcService.StopPresenceChecking(true);
        assertTrue(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());

        // Branch: isShutdown == true, mPendingDiscoveryParameters == false
        mNfcService.mPendingDiscoveryParameters = false;
        clearInvocations(mDeviceHost);
        mNfcService.StopPresenceChecking(true);
        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());

        // Branch: isShutdown == false, mPendingDiscoveryParameters == false
        mNfcService.mPendingDiscoveryParameters = false;
        clearInvocations(mDeviceHost);
        mNfcService.StopPresenceChecking(false);
        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());

        // Branch: isShutdown == false, mPendingDiscoveryParameters == true with object map
        // containing null, non-TagEndpoint, and TagEndpoint
        mNfcService.mPendingDiscoveryParameters = true;
        mNfcService.mCurrentDiscoveryParameters = NfcDiscoveryParameters.getNfcOffParameters();
        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        mNfcService.mObjectMap.put(1, null);
        mNfcService.mObjectMap.put(2, "non-TagEndpoint object");
        mNfcService.mObjectMap.put(3, tagEndpoint);
        clearInvocations(mDeviceHost);

        mNfcService.StopPresenceChecking(false);

        verify(tagEndpoint).stopPresenceChecking(eq(false));
        assertFalse(mNfcService.mPendingDiscoveryParameters);
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testMsg_Ndef_Tag_onTagDisconnectedCallback_triggersOnTagDisconnectedInternal()
            throws Exception {
        enableAndVerify();
        Handler handler = mNfcService.getHandler();
        Assert.assertNotNull(handler);
        Message msg = handler.obtainMessage(NfcService.MSG_NDEF_TAG);
        mNfcService.mState.set(NfcAdapter.STATE_ON);

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(TagTechnology.NDEF);
        NdefMessage ndefMessage = mock(NdefMessage.class);
        when(tagEndpoint.findAndReadNdef()).thenReturn(ndefMessage);
        msg.obj = tagEndpoint;

        mNfcService.mGestureTagConnected = true;
        mNfcService.mCookieUpToDate = 99;

        handler.handleMessage(msg);

        ArgumentCaptor<DeviceHost.TagDisconnectedCallback> callbackCaptor =
                ArgumentCaptor.forClass(DeviceHost.TagDisconnectedCallback.class);
        verify(tagEndpoint, atLeastOnce())
                .startPresenceChecking(anyInt(), callbackCaptor.capture());

        DeviceHost.TagDisconnectedCallback callback = callbackCaptor.getValue();
        Assert.assertNotNull(callback);

        mNfcService.mCurrentDiscoveryParameters = NfcDiscoveryParameters.getNfcOffParameters();
        clearInvocations(mCardEmulationManager, mDeviceHost);

        callback.onTagDisconnected();

        Assert.assertFalse(mNfcService.mGestureTagConnected);
        Assert.assertEquals(-1, mNfcService.mCookieUpToDate);
        verify(mCardEmulationManager).onTagDisconnected();
        verify(mDeviceHost).enableDiscovery(any(), anyBoolean());
    }

    @Test
    public void testApplyRouting_reproduction_blockedWhenTagConnectedWithoutPendingFlag()
            throws Exception {
        enableAndVerify();
        DeviceHost.TagEndpoint mockTagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mockTagEndpoint.isPresent()).thenReturn(true);
        when(mockTagEndpoint.getHandle()).thenReturn(1);
        mNfcService.mObjectMap.put(1, mockTagEndpoint);
        mNfcService.mScreenState = ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED;

        clearInvocations(mDeviceHost);

        // Verify that while tag is present, discovery update is deferred
        mNfcService.applyRouting(false);
        verify(mDeviceHost, never()).enableDiscovery(any(), anyBoolean());
        assertTrue(mNfcService.mPendingDiscoveryParameters);
    }

    @Test
    public void testNotifyPollingLoop_withAdminPermission() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        PollingFrame frame =
                new PollingFrame(
                        PollingFrame.POLLING_LOOP_TYPE_A, new byte[] {0x01, 0x02}, 0, 1000L, false);

        adapterService.notifyPollingLoop(frame);
    }

    @Test
    public void testNotifyPollingLoop_withoutAdminPermission() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        doThrow(new SecurityException("WRITE_SECURE_SETTINGS permission required"))
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(android.Manifest.permission.WRITE_SECURE_SETTINGS), anyString());
        PollingFrame frame =
                new PollingFrame(
                        PollingFrame.POLLING_LOOP_TYPE_A, new byte[] {0x01, 0x02}, 0, 1000L, false);

        assertThrows(SecurityException.class, () -> adapterService.notifyPollingLoop(frame));
    }

    @Test
    public void testNotifyTestHceData_withAdminPermission() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        byte[] data = new byte[] {0x01, 0x02, 0x03};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager).onHostCardEmulationData(1, data);
    }

    @Test
    public void testNotifyTestHceData_withoutAdminPermission() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        doThrow(new SecurityException("WRITE_SECURE_SETTINGS permission required"))
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(android.Manifest.permission.WRITE_SECURE_SETTINGS), anyString());

        assertThrows(
                SecurityException.class,
                () -> adapterService.notifyTestHceData(1, new byte[] {0x01}));
    }

    @Test
    public void testNotifyHceDeactivated_withAdminPermission() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();

        adapterService.notifyHceDeactivated();

        verify(mCardEmulationManager).onHostCardEmulationDeactivated(1);
    }

    @Test
    public void testNotifyHceDeactivated_withoutAdminPermission() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        doThrow(new SecurityException("WRITE_SECURE_SETTINGS permission required"))
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(android.Manifest.permission.WRITE_SECURE_SETTINGS), anyString());

        assertThrows(SecurityException.class, () -> adapterService.notifyHceDeactivated());
    }

    @Test
    public void testNotifyTestHceData_onUserBuild_withTestApp() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        int testUid = 10001;
        when(mNfcInjector.getCallingUid()).thenReturn(testUid);
        when(mPackageManager.getPackagesForUid(testUid)).thenReturn(new String[] {"com.test.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = ApplicationInfo.FLAG_TEST_ONLY;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.test.app"), eq(0), any()))
                .thenReturn(appInfo);
        byte[] data = new byte[] {0x01, 0x02, 0x03};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager).onHostCardEmulationData(1, data);
    }

    @Test
    public void testNotifyTestHceData_onUserBuild_withoutTestApp_dropsData() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        int nonTestUid = 10002;
        when(mNfcInjector.getCallingUid()).thenReturn(nonTestUid);
        when(mPackageManager.getPackagesForUid(nonTestUid))
                .thenReturn(new String[] {"com.normal.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = 0;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.normal.app"), eq(0), any()))
                .thenReturn(appInfo);
        byte[] data = new byte[] {0x01, 0x02, 0x03};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager, never()).onHostCardEmulationData(anyInt(), any());
    }

    @Test
    public void testNotifyPollingLoop_onUserBuild_withTestApp() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        int testUid = 10001;
        when(mNfcInjector.getCallingUid()).thenReturn(testUid);
        when(mPackageManager.getPackagesForUid(testUid)).thenReturn(new String[] {"com.test.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = ApplicationInfo.FLAG_TEST_ONLY;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.test.app"), eq(0), any()))
                .thenReturn(appInfo);
        PollingFrame frame =
                new PollingFrame(
                        PollingFrame.POLLING_LOOP_TYPE_A, new byte[] {0x01, 0x02}, 0, 1000L, false);

        adapterService.notifyPollingLoop(frame);
    }

    @Test
    public void testNotifyPollingLoop_onUserBuild_withoutTestApp_dropsData() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        int nonTestUid = 10002;
        when(mNfcInjector.getCallingUid()).thenReturn(nonTestUid);
        when(mPackageManager.getPackagesForUid(nonTestUid))
                .thenReturn(new String[] {"com.normal.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = 0;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.normal.app"), eq(0), any()))
                .thenReturn(appInfo);
        PollingFrame frame =
                new PollingFrame(
                        PollingFrame.POLLING_LOOP_TYPE_A, new byte[] {0x01, 0x02}, 0, 1000L, false);

        adapterService.notifyPollingLoop(frame);
    }

    @Test
    public void testNotifyHceDeactivated_onUserBuild_withTestApp() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        int testUid = 10001;
        when(mNfcInjector.getCallingUid()).thenReturn(testUid);
        when(mPackageManager.getPackagesForUid(testUid)).thenReturn(new String[] {"com.test.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = ApplicationInfo.FLAG_TEST_ONLY;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.test.app"), eq(0), any()))
                .thenReturn(appInfo);

        adapterService.notifyHceDeactivated();

        verify(mCardEmulationManager).onHostCardEmulationDeactivated(1);
    }

    @Test
    public void testNotifyHceDeactivated_onUserBuild_withoutTestApp_dropsData() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        int nonTestUid = 10002;
        when(mNfcInjector.getCallingUid()).thenReturn(nonTestUid);
        when(mPackageManager.getPackagesForUid(nonTestUid))
                .thenReturn(new String[] {"com.normal.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = 0;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.normal.app"), eq(0), any()))
                .thenReturn(appInfo);

        adapterService.notifyHceDeactivated();

        verify(mCardEmulationManager, never()).onHostCardEmulationDeactivated(anyInt());
    }

    @Test
    public void testNotifyTestHceData_callerShellUid_allowsData() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        when(mNfcInjector.getCallingUid()).thenReturn(Process.SHELL_UID);
        byte[] data = new byte[] {0x01, 0x02};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager).onHostCardEmulationData(1, data);
    }

    @Test
    public void testNotifyTestHceData_callerRootUid_allowsData() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        when(mNfcInjector.getCallingUid()).thenReturn(Process.ROOT_UID);
        byte[] data = new byte[] {0x01, 0x02};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager).onHostCardEmulationData(1, data);
    }

    @Test
    public void testNotifyTestHceData_userTestHarness_allowsData() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(true);
        when(mNfcInjector.getCallingUid()).thenReturn(10002);
        when(mPackageManager.getPackagesForUid(10002)).thenReturn(new String[] {"com.normal.app"});
        ApplicationInfo appInfo = new ApplicationInfo();
        appInfo.flags = 0;
        when(mPackageManager.getApplicationInfoAsUser(eq("com.normal.app"), eq(0), any()))
                .thenReturn(appInfo);
        byte[] data = new byte[] {0x01, 0x02};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager).onHostCardEmulationData(1, data);
    }

    @Test
    public void testNotifyTestHceData_nullPackages_dropsData() {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        when(mNfcInjector.getCallingUid()).thenReturn(10002);
        when(mPackageManager.getPackagesForUid(10002)).thenReturn(null);
        byte[] data = new byte[] {0x01, 0x02};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager, never()).onHostCardEmulationData(anyInt(), any());
    }

    @Test
    public void testNotifyTestHceData_packageNotFound_dropsData() throws Exception {
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        when(mNfcInjector.isDebuggable()).thenReturn(false);
        when(mNfcInjector.isRunningInUserTestHarness()).thenReturn(false);
        when(mNfcInjector.getCallingUid()).thenReturn(10002);
        when(mPackageManager.getPackagesForUid(10002)).thenReturn(new String[] {"com.unknown.app"});
        when(mPackageManager.getApplicationInfoAsUser(eq("com.unknown.app"), eq(0), any()))
                .thenThrow(new PackageManager.NameNotFoundException());
        byte[] data = new byte[] {0x01, 0x02};

        adapterService.notifyTestHceData(1, data);

        verify(mCardEmulationManager, never()).onHostCardEmulationData(anyInt(), any());
    }

    public void testExtractSelectAid() {
        // Valid SELECT PPSE APDU (CLA=00, INS=A4, P1=04, P2=00, Lc=0E, PPSE AID)
        byte[] ppseApdu =
                new byte[] {
                    (byte) 0x00, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x0E,
                    (byte) 0x32, (byte) 0x50, (byte) 0x41, (byte) 0x59, (byte) 0x2E,
                    (byte) 0x53, (byte) 0x59, (byte) 0x53, (byte) 0x2E, (byte) 0x44,
                    (byte) 0x44, (byte) 0x46, (byte) 0x30, (byte) 0x31
                };
        assertEquals("325041592E5359532E4444463031", NfcService.extractSelectAid(ppseApdu));

        // Valid SELECT with logical channel 1 (CLA=01)
        byte[] channel1Apdu =
                new byte[] {
                    (byte) 0x01, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x07,
                    (byte) 0xA0, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x03,
                    (byte) 0x10, (byte) 0x10
                };
        assertEquals("A0000000031010", NfcService.extractSelectAid(channel1Apdu));

        // Valid SELECT with logical channel 2 (CLA=02)
        byte[] channel2Apdu =
                new byte[] {
                    (byte) 0x02, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x07,
                    (byte) 0xA0, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x04,
                    (byte) 0x10, (byte) 0x10
                };
        assertEquals("A0000000041010", NfcService.extractSelectAid(channel2Apdu));

        // Valid SELECT with logical channel 3 (CLA=03) and trailing Le byte (0x00)
        byte[] channel3ApduWithLe =
                new byte[] {
                    (byte) 0x03, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x07,
                    (byte) 0xA0, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x03,
                    (byte) 0x10, (byte) 0x10, (byte) 0x00
                };
        assertEquals("A0000000031010", NfcService.extractSelectAid(channel3ApduWithLe));

        // Non-SELECT APDU (INS != A4, e.g. Get Processing Options INS=A8)
        byte[] getProcessingOptions =
                new byte[] {
                    (byte) 0x80,
                    (byte) 0xA8,
                    (byte) 0x00,
                    (byte) 0x00,
                    (byte) 0x02,
                    (byte) 0x83,
                    (byte) 0x00
                };
        Assert.assertNull(NfcService.extractSelectAid(getProcessingOptions));

        // SELECT by file ID instead of AID (P1 != 04)
        byte[] selectFile =
                new byte[] {
                    (byte) 0x00,
                    (byte) 0xA4,
                    (byte) 0x00,
                    (byte) 0x00,
                    (byte) 0x02,
                    (byte) 0x3F,
                    (byte) 0x00
                };
        Assert.assertNull(NfcService.extractSelectAid(selectFile));

        // Invalid CLA (CLA=04 not in logical channels 0-3 mask)
        byte[] invalidClaApdu =
                new byte[] {
                    (byte) 0x04,
                    (byte) 0xA4,
                    (byte) 0x04,
                    (byte) 0x00,
                    (byte) 0x07,
                    (byte) 0xA0,
                    (byte) 0x00,
                    (byte) 0x00,
                    (byte) 0x00,
                    (byte) 0x03,
                    (byte) 0x10,
                    (byte) 0x10
                };
        Assert.assertNull(NfcService.extractSelectAid(invalidClaApdu));

        // AID length too short (< 5 bytes per ISO 7816-4)
        byte[] shortAidLengthApdu =
                new byte[] {
                    (byte) 0x00,
                    (byte) 0xA4,
                    (byte) 0x04,
                    (byte) 0x00,
                    (byte) 0x04,
                    (byte) 0xA0,
                    (byte) 0x00,
                    (byte) 0x00,
                    (byte) 0x00
                };
        Assert.assertNull(NfcService.extractSelectAid(shortAidLengthApdu));

        // Truncated APDU (header too short < 10 bytes)
        byte[] truncatedHeader = new byte[] {(byte) 0x00, (byte) 0xA4, (byte) 0x04};
        Assert.assertNull(NfcService.extractSelectAid(truncatedHeader));

        // Truncated payload (data.length < 5 + aidLength)
        byte[] truncatedPayload =
                new byte[] {
                    (byte) 0x00,
                    (byte) 0xA4,
                    (byte) 0x04,
                    (byte) 0x00,
                    (byte) 0x0E,
                    (byte) 0x32,
                    (byte) 0x50,
                    (byte) 0x41,
                    (byte) 0x59,
                    (byte) 0x2E
                };
        Assert.assertNull(NfcService.extractSelectAid(truncatedPayload));

        // Empty and null inputs
        Assert.assertNull(NfcService.extractSelectAid(new byte[0]));
        Assert.assertNull(NfcService.extractSelectAid(null));
    }

    @Test
    public void testIsPaymentAid() {
        // Exact matches for configured payment AIDs
        assertTrue(mNfcService.isPaymentAid("325041592E5359532E4444463031"));
        assertTrue(mNfcService.isPaymentAid("A0000000031010"));

        // Case insensitivity
        assertTrue(mNfcService.isPaymentAid("325041592e5359532e4444463031"));
        assertTrue(mNfcService.isPaymentAid("a0000000031010"));

        // Prefix matching for payment AIDs with extended PIX
        assertTrue(mNfcService.isPaymentAid("A000000003101001"));
        assertTrue(mNfcService.isPaymentAid("325041592E5359532E444446303101"));
        assertTrue(mNfcService.isPaymentAid("a0000000031010abcd"));

        // Whitespace trimming
        assertTrue(mNfcService.isPaymentAid("  A0000000031010  "));
        assertTrue(mNfcService.isPaymentAid("\t325041592E5359532E4444463031\n"));

        // Non-payment AIDs
        assertFalse(mNfcService.isPaymentAid("A0000000041010"));
        assertFalse(mNfcService.isPaymentAid("F001020304"));
        assertFalse(mNfcService.isPaymentAid("A0000000651010"));
        assertFalse(mNfcService.isPaymentAid("D2760000850101"));

        // Partial shorter AID (prefix of payment AID, but shorter than defined payment AID)
        assertFalse(mNfcService.isPaymentAid("A000000003"));
        assertFalse(mNfcService.isPaymentAid("32504159"));

        // Empty and null inputs
        assertFalse(mNfcService.isPaymentAid(""));
        assertFalse(mNfcService.isPaymentAid("   "));
        assertFalse(mNfcService.isPaymentAid(null));
    }

    @Test
    public void testGetAidsForPaymentPermission_flagEnabled() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()).thenReturn(true);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        List<String> paymentAids = adapterService.getAidsForPaymentPermission();
        assertThat(paymentAids).isNotNull();
        assertThat(paymentAids).contains("325041592E5359532E4444463031");
        assertThat(paymentAids).contains("A0000000031010");
    }

    @Test
    public void testGetAidsForPaymentPermission_flagDisabled() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()).thenReturn(false);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        List<String> paymentAids = adapterService.getAidsForPaymentPermission();
        assertThat(paymentAids).isEmpty();
    }

    @Test
    public void testGetAidsForPaymentPermission_withoutPaymentPermissions() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(NfcPermissions.NFC_PAYMENT_AID_READER))
                .thenReturn(PackageManager.PERMISSION_DENIED);
        when(mApplication.checkCallingOrSelfPermission(NfcPermissions.NFC_PAYMENT_AID_CE))
                .thenReturn(PackageManager.PERMISSION_DENIED);
        NfcService.NfcAdapterService adapterService = mNfcService.new NfcAdapterService();
        List<String> paymentAids = adapterService.getAidsForPaymentPermission();
        assertThat(paymentAids).isNotNull();
        assertThat(paymentAids).contains("325041592E5359532E4444463031");
        assertThat(paymentAids).contains("A0000000031010");
    }

    @Test(expected = SecurityException.class)
    public void testTransceive_selectPaymentAid_noPermission() throws RemoteException {
        when(com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(NfcPermissions.NFC_PAYMENT_AID_READER))
                .thenReturn(PackageManager.PERMISSION_DENIED);
        doThrow(new SecurityException("NFC_PAYMENT_AID_READER permission required"))
                .when(mApplication)
                .enforceCallingOrSelfPermission(
                        eq(NfcPermissions.NFC_PAYMENT_AID_READER), anyString());

        NfcService.TagService tagService = mNfcService.new TagService();
        byte[] ppseApdu =
                new byte[] {
                    (byte) 0x00, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x0E,
                    (byte) 0x32, (byte) 0x50, (byte) 0x41, (byte) 0x59, (byte) 0x2E,
                    (byte) 0x53, (byte) 0x59, (byte) 0x53, (byte) 0x2E, (byte) 0x44,
                    (byte) 0x44, (byte) 0x46, (byte) 0x30, (byte) 0x31
                };
        tagService.transceive(1, ppseApdu, false);
    }

    @Test
    public void testTransceive_selectPaymentAid_withPermission() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(NfcPermissions.NFC_PAYMENT_AID_READER))
                .thenReturn(PackageManager.PERMISSION_GRANTED);

        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mDeviceHost.getMaxTransceiveLength(anyInt())).thenReturn(100);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(Ndef.NDEF);
        when(tagEndpoint.transceive(any(), anyBoolean(), any()))
                .thenReturn(new byte[] {(byte) 0x90, 0x00});
        mNfcService.mObjectMap.put(1, tagEndpoint);

        byte[] ppseApdu =
                new byte[] {
                    (byte) 0x00, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x0E,
                    (byte) 0x32, (byte) 0x50, (byte) 0x41, (byte) 0x59, (byte) 0x2E,
                    (byte) 0x53, (byte) 0x59, (byte) 0x53, (byte) 0x2E, (byte) 0x44,
                    (byte) 0x44, (byte) 0x46, (byte) 0x30, (byte) 0x31
                };
        TransceiveResult result = tagService.transceive(1, ppseApdu, false);
        assertThat(result).isNotNull();
        assertThat(result.getResponseOrThrow()).isNotNull();
    }

    @Test
    public void testTransceive_selectNonPaymentAid_noPermission() throws Exception {
        when(com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()).thenReturn(true);
        when(mApplication.checkCallingOrSelfPermission(NfcPermissions.NFC_PAYMENT_AID_READER))
                .thenReturn(PackageManager.PERMISSION_DENIED);

        NfcService.TagService tagService = mNfcService.new TagService();
        mNfcService.mState.set(NfcAdapter.STATE_ON);
        mNfcService.mIsReaderOptionEnabled = true;
        mNfcService.mCookieUpToDate = 12345L;
        mNfcService.mDispatchedUid = Process.INVALID_UID;

        DeviceHost.TagEndpoint tagEndpoint = mock(DeviceHost.TagEndpoint.class);
        when(mDeviceHost.getMaxTransceiveLength(anyInt())).thenReturn(100);
        when(tagEndpoint.getConnectedTechnology()).thenReturn(Ndef.NDEF);
        when(tagEndpoint.transceive(any(), anyBoolean(), any()))
                .thenReturn(new byte[] {(byte) 0x90, 0x00});
        mNfcService.mObjectMap.put(1, tagEndpoint);

        // Non-payment AID (F001020304)
        byte[] nonPaymentApdu =
                new byte[] {
                    (byte) 0x00, (byte) 0xA4, (byte) 0x04, (byte) 0x00, (byte) 0x05,
                    (byte) 0xF0, (byte) 0x01, (byte) 0x02, (byte) 0x03, (byte) 0x04
                };
        TransceiveResult result = tagService.transceive(1, nonPaymentApdu, false);
        assertThat(result).isNotNull();
        assertThat(result.getResponseOrThrow()).isNotNull();
    }

    @Test
    public void testServiceCreated_observesKeyguardOfCurrentUser() throws Exception {
        when(SdkLevel.isAtLeastC()).thenCallRealMethod();
        if (!SdkLevel.isAtLeastC()) return;
        when(ActivityManager.getCurrentUser()).thenReturn(10);
        Context userContext = mock(Context.class);
        KeyguardManager userKeyguardManager = mock(KeyguardManager.class);
        when(mApplication.createContextAsUser(eq(UserHandle.of(10)), anyInt()))
                .thenReturn(userContext);
        when(userContext.getSystemService(KeyguardManager.class)).thenReturn(userKeyguardManager);
        when(userContext.getSystemService(UserManager.class)).thenReturn(mUserManager);

        createNfcService();

        verify(userKeyguardManager).addDeviceLockedStateListener(any(), any());
        verify(userKeyguardManager).addKeyguardLockedStateListener(any(), any());
    }

    @Test
    public void testUserSwitched_refreshesKeyguardListeners() throws Exception {
        when(SdkLevel.isAtLeastC()).thenCallRealMethod();
        if (!SdkLevel.isAtLeastC()) return;
        createNfcService();

        int newUserId = 10;
        when(ActivityManager.getCurrentUser()).thenReturn(newUserId);
        KeyguardManager newKeyguardManager = mock(KeyguardManager.class);
        when(newKeyguardManager.isKeyguardLocked()).thenReturn(false);
        when(mApplication.getSystemService(KeyguardManager.class)).thenReturn(newKeyguardManager);

        BroadcastReceiver receiver = mGlobalReceiver.getValue();
        Assert.assertNotNull(receiver);
        Intent intent = new Intent(Intent.ACTION_USER_SWITCHED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, newUserId);

        receiver.onReceive(mApplication, intent);
        mLooper.dispatchAll();

        verify(mKeyguardManager).removeDeviceLockedStateListener(any());
        verify(mKeyguardManager).removeKeyguardLockedStateListener(any());
        verify(mApplication, atLeastOnce())
                .createContextAsUser(eq(UserHandle.of(newUserId)), anyInt());
        verify(newKeyguardManager).addDeviceLockedStateListener(any(), any());
        verify(newKeyguardManager).addKeyguardLockedStateListener(any(), any());
        verify(newKeyguardManager, atLeastOnce()).isKeyguardLocked();
    }

    @Test
    public void testUserSwitched_handledAfterNextSwitch_observesKeyguardOfCurrentUser()
            throws Exception {
        createNfcService();
        when(ActivityManager.getCurrentUser()).thenReturn(11);
        clearInvocations(mApplication);
        Context currentUserContext = mock(Context.class);
        KeyguardManager currentUserKeyguardManager = mock(KeyguardManager.class);
        when(mApplication.createContextAsUser(eq(UserHandle.of(11)), anyInt()))
                .thenReturn(currentUserContext);
        when(currentUserContext.getSystemService(KeyguardManager.class))
                .thenReturn(currentUserKeyguardManager);
        when(currentUserContext.getSystemService(UserManager.class)).thenReturn(mUserManager);

        Intent intent = new Intent(Intent.ACTION_USER_SWITCHED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, 10);
        mGlobalReceiver.getValue().onReceive(mApplication, intent);
        mLooper.dispatchAll();

        verify(currentUserKeyguardManager).addKeyguardLockedStateListener(any(), any());
    }

    @Test
    public void testUserSwitched_refreshesKeyguardListeners_sdkBelowC() throws Exception {
        when(SdkLevel.isAtLeastC()).thenReturn(false);
        createNfcService();

        int newUserId = 10;
        when(ActivityManager.getCurrentUser()).thenReturn(newUserId);
        KeyguardManager newKeyguardManager = mock(KeyguardManager.class);
        when(newKeyguardManager.isKeyguardLocked()).thenReturn(false);
        when(mApplication.getSystemService(KeyguardManager.class)).thenReturn(newKeyguardManager);

        BroadcastReceiver receiver = mGlobalReceiver.getValue();
        Assert.assertNotNull(receiver);
        Intent intent = new Intent(Intent.ACTION_USER_SWITCHED);
        intent.putExtra(Intent.EXTRA_USER_HANDLE, newUserId);

        receiver.onReceive(mApplication, intent);
        mLooper.dispatchAll();

        verify(mKeyguardManager, never()).removeDeviceLockedStateListener(any());
        verify(mKeyguardManager).removeKeyguardLockedStateListener(any());
        verify(mApplication, atLeastOnce())
                .createContextAsUser(eq(UserHandle.of(newUserId)), anyInt());
        verify(newKeyguardManager, never()).addDeviceLockedStateListener(any(), any());
        verify(newKeyguardManager).addKeyguardLockedStateListener(any(), any());
        verify(newKeyguardManager, atLeastOnce()).isKeyguardLocked();
    }

    @Test
    public void testApplyScreenState_onUnlocked_keyguardLocked_pollingDisabled() {
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        mNfcService.mIsKeyguardLocked = true;
        clearInvocations(mDeviceHost);

        mNfcService.sendMessage(
                NfcService.MSG_APPLY_SCREEN_STATE, ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        mLooper.dispatchAll();

        verify(mDeviceHost)
                .doSetScreenState(eq(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED), anyBoolean());
    }

    @Test
    public void testApplyScreenState_onUnlocked_keyguardUnlocked_pollingEnabled() {
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(false);
        clearInvocations(mDeviceHost);

        mNfcService.sendMessage(
                NfcService.MSG_APPLY_SCREEN_STATE, ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        mLooper.dispatchAll();

        verify(mDeviceHost)
                .doSetScreenState(
                        eq(
                                ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED
                                        | ScreenStateHelper.SCREEN_POLLING_TAG_MASK),
                        anyBoolean());
    }

    @Test
    public void testKeyguardLockedStateChanged_triggersApplyScreenState() throws Exception {
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(false);
        clearInvocations(mDeviceHost);

        java.lang.reflect.Field field =
                NfcService.class.getDeclaredField("mIKeyguardLockedStateListener");
        field.setAccessible(true);
        KeyguardManager.KeyguardLockedStateListener listener =
                (KeyguardManager.KeyguardLockedStateListener) field.get(mNfcService);

        mNfcService.mIsKeyguardLocked = true;
        listener.onKeyguardLockedStateChanged(false);
        mLooper.dispatchAll();

        assertThat(mNfcService.mIsKeyguardLocked).isFalse();
        verify(mDeviceHost)
                .doSetScreenState(
                        eq(
                                ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED
                                        | ScreenStateHelper.SCREEN_POLLING_TAG_MASK),
                        anyBoolean());
    }

    @Test
    public void testKeyguardUnlocked_keyguardManagerUpdatedLater_pollingEnabled() throws Exception {
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        clearInvocations(mDeviceHost);

        java.lang.reflect.Field field =
                NfcService.class.getDeclaredField("mIKeyguardLockedStateListener");
        field.setAccessible(true);
        KeyguardManager.KeyguardLockedStateListener listener =
                (KeyguardManager.KeyguardLockedStateListener) field.get(mNfcService);

        mNfcService.mIsKeyguardLocked = true;
        listener.onKeyguardLockedStateChanged(false);
        mLooper.dispatchAll();

        assertThat(mNfcService.mIsKeyguardLocked).isFalse();
        verify(mDeviceHost)
                .doSetScreenState(
                        eq(
                                ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED
                                        | ScreenStateHelper.SCREEN_POLLING_TAG_MASK),
                        anyBoolean());
    }

    @Test
    public void testEnable_onUnlocked_keyguardLocked_pollingDisabled() throws Exception {
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(true);
        mNfcService.mIsKeyguardLocked = true;
        clearInvocations(mDeviceHost);

        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();

        verify(mDeviceHost)
                .doSetScreenState(eq(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED), anyBoolean());
    }

    @Test
    public void testEnable_onUnlocked_keyguardUnlocked_pollingEnabled() throws Exception {
        when(android.app.Flags.deviceUnlockListener()).thenReturn(true);
        when(mDeviceHost.initialize()).thenReturn(true);
        when(mPreferences.getBoolean(eq(PREF_NFC_ON), anyBoolean())).thenReturn(true);
        when(mScreenStateHelper.checkScreenState())
                .thenReturn(ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED);
        when(mKeyguardManager.isKeyguardLocked()).thenReturn(false);
        clearInvocations(mDeviceHost);

        mNfcService.mNfcAdapter.enable(PKG_NAME);
        mLooper.dispatchAll();

        verify(mDeviceHost)
                .doSetScreenState(
                        eq(
                                ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED
                                        | ScreenStateHelper.SCREEN_POLLING_TAG_MASK),
                        anyBoolean());
    }

    @Test
    public void testIsCardEmulationActivated() {
        createNfcServiceWithoutStatsdUtils();
        when(mCardEmulationManager.isCardEmulationActivated()).thenReturn(false);
        mNfcService.onEeListenActivated(false);
        assertThat(mNfcService.isCardEmulationActivated()).isFalse();

        when(mCardEmulationManager.isCardEmulationActivated()).thenReturn(true);
        assertThat(mNfcService.isCardEmulationActivated()).isTrue();

        when(mCardEmulationManager.isCardEmulationActivated()).thenReturn(false);
        mNfcService.onEeListenActivated(true);
        assertThat(mNfcService.isCardEmulationActivated()).isTrue();
    }

    @Test
    public void testSetReaderMode_disablePolling_whenCardEmulationActivated_ignored()
            throws Exception {
        when(NfcInjector.isPrivileged(anyInt())).thenReturn(true);
        enableAndVerify();
        when(mCardEmulationManager.isCardEmulationActivated()).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        mNfcService.mPollingDisableAllowed = true;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, null, NfcService.DISABLE_POLLING_FLAGS, null, PKG_NAME);
        mLooper.dispatchAll();

        assertThat(mNfcService.mPollingDisableDeathRecipients.containsKey(Process.myPid()))
                .isFalse();
        verify(mCardEmulationManager, never()).resetToIdleState();
    }

    @Test
    public void testSetReaderMode_normalPolling_whenCardEmulationActivated_proceeds()
            throws Exception {
        enableAndVerify();
        when(mCardEmulationManager.isCardEmulationActivated()).thenReturn(true);

        IBinder binder = mock(IBinder.class);
        android.nfc.IAppCallback callback = mock(android.nfc.IAppCallback.class);

        mNfcService.mReaderModeParams = null;
        mNfcService.mNfcAdapter.setReaderMode(
                binder, callback, NfcAdapter.FLAG_READER_NFC_A, null, PKG_NAME);
        mLooper.dispatchAll();

        assertThat(mNfcService.mReaderModeParams).isNotNull();
        assertThat(mNfcService.mReaderModeParams.flags).isEqualTo(NfcAdapter.FLAG_READER_NFC_A);
    }
}
