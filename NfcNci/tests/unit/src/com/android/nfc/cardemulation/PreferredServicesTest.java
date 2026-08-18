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

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.ContentObserver;
import android.net.Uri;
import android.nfc.ComponentNameAndUser;
import android.nfc.Constants;
import android.nfc.PackageAndUser;
import android.nfc.cardemulation.ApduServiceInfo;
import android.nfc.cardemulation.CardEmulation;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.nfc.ForegroundUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;
import org.mockito.quality.Strictness;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class PreferredServicesTest {

    private PreferredServices mServices;
    private MockitoSession mStaticMockSession;
    private Context mContext;

    @Mock private RegisteredServicesCache mServicesCache;
    @Mock private PreferredServices.Callback mCallback;
    @Mock private RegisteredAidCache mAidCache;
    @Mock private WalletRoleObserver mObserver;
    @Mock private ForegroundUtils mForegroundUtils;
    @Mock private ContentResolver mContentResolver;
    @Mock private UserManager mUserManager;
    @Mock private ActivityManager mActivityManager;
    @Mock private ApduServiceInfo mServiceInfoPayment;
    @Mock private ApduServiceInfo mServiceInfoNonPayment;
    @Mock private UserHandle mUserHandle;
    @Mock private PrintWriter mPrintWriter;
    @Mock private RegisteredAidCache.AidResolveInfo mResolveInfo;

    @Captor private ArgumentCaptor<ComponentNameAndUser> mCandidateCaptor;
    @Captor private ArgumentCaptor<ContentObserver> mSettingsObserverCaptor;

    private static final String WALLET_HOLDER_PACKAGE_NAME = "com.android.test.walletroleholder";
    private static final ComponentName TEST_COMPONENT =
            new ComponentName(
                    WALLET_HOLDER_PACKAGE_NAME,
                    "com.android.test.walletroleholder.WalletRoleHolderApduService");
    private static final int USER_ID = 1;
    private static final int USER_ID_2 = 2;
    private static final int FOREGROUND_UID = 7;

    @Before
    public void setUp() throws Exception {
        mStaticMockSession =
                ExtendedMockito.mockitoSession()
                        .mockStatic(ForegroundUtils.class)
                        .mockStatic(ActivityManager.class)
                        .mockStatic(UserHandle.class)
                        .mockStatic(Settings.Secure.class)
                        .mockStatic(ComponentName.class)
                        .strictness(Strictness.LENIENT)
                        .startMocking();
        MockitoAnnotations.initMocks(this);
        mContext =
                new ContextWrapper(
                        InstrumentationRegistry.getInstrumentation().getTargetContext()) {
                    @Override
                    public Object getSystemService(String name) {
                        if (Context.ACTIVITY_SERVICE.equals(name)) {
                            return (ActivityManager) mActivityManager;
                        } else if (Context.USER_SERVICE.equals(name)) {
                            return (UserManager) mUserManager;
                        } else {
                            return null;
                        }
                    }

                    @Override
                    public Context createContextAsUser(UserHandle user, int flags) {
                        return mContext;
                    }

                    @Override
                    public ContentResolver getContentResolver() {
                        return mContentResolver;
                    }
                };

        when(ForegroundUtils.getInstance(any(ActivityManager.class))).thenReturn(mForegroundUtils);
        when(ActivityManager.getCurrentUser()).thenReturn(USER_ID);
        doNothing()
                .when(mContentResolver)
                .registerContentObserverAsUser(
                        any(Uri.class), anyBoolean(), any(), any(UserHandle.class));
        doNothing().when(mCallback).onPreferredPaymentServiceChanged(any());
        when(Settings.Secure.getString(any(ContentResolver.class), anyString()))
                .thenReturn(
                        "com.android.test.walletroleholder/com.android"
                                + ".test.walletroleholder.WalletRoleHolderApduService");
        when(Settings.Secure.getInt(any(ContentResolver.class), anyString())).thenReturn(USER_ID);
        when(UserHandle.getUserHandleForUid(anyInt())).thenReturn(mUserHandle);
        when(UserHandle.of(anyInt())).thenReturn(mUserHandle);
        when(mUserHandle.getIdentifier()).thenReturn(FOREGROUND_UID);
        when(mObserver.getDefaultWalletRoleHolder(anyInt()))
                .thenReturn(new PackageAndUser(USER_ID, null));
        when(mServiceInfoPayment.getComponent()).thenReturn(TEST_COMPONENT);
        when(mServiceInfoPayment.getAids()).thenReturn(getAids());
        when(mServiceInfoPayment.getCategoryForAid(anyString()))
                .thenReturn(CardEmulation.CATEGORY_PAYMENT);
        when(mServiceInfoPayment.hasCategory(eq(CardEmulation.CATEGORY_PAYMENT))).thenReturn(true);
        when(mServiceInfoNonPayment.hasCategory(eq(CardEmulation.CATEGORY_PAYMENT)))
                .thenReturn(false);
        when(mServiceInfoNonPayment.getAids()).thenReturn(getAids());
        when(mAidCache.resolveAid(anyString())).thenReturn(mResolveInfo);
        when(mUserManager.getEnabledProfiles()).thenReturn(getUserHandles());
        // Wallet role feature is enabled by default; several test cases set this value to false
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(true);
    }

    @After
    public void tearDown() {
        mStaticMockSession.finishMocking();
    }

    @Test
    public void testConstructorWhenWalletRoleFeatureIsNotEnabled() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(false);

        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        assertThat(mServices.mContext).isEqualTo(mContext);
        assertThat(mServices.mWalletRoleObserver).isEqualTo(mObserver);
        assertThat(mServices.mForegroundUtils).isEqualTo(mForegroundUtils);
        assertThat(mServices.mServiceCache).isEqualTo(mServicesCache);
        assertThat(mServices.mAidCache).isEqualTo(mAidCache);
        assertThat(mServices.mCallback).isEqualTo(mCallback);
        assertThat(mServices.mSettingsObserver).isNotNull();
        verify(mContentResolver, times(2))
                .registerContentObserverAsUser(any(), anyBoolean(), any(), any(UserHandle.class));
        verify(mUserManager).getEnabledProfiles();
        verify(mObserver, never()).getDefaultWalletRoleHolder(anyInt());
    }

    @Test
    public void testConstructorWhenWalletRoleFeatureIsEnabled() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        assertThat(mServices.mContext).isEqualTo(mContext);
        assertThat(mServices.mWalletRoleObserver).isEqualTo(mObserver);
        assertThat(mServices.mForegroundUtils).isEqualTo(mForegroundUtils);
        assertThat(mServices.mServiceCache).isEqualTo(mServicesCache);
        assertThat(mServices.mAidCache).isEqualTo(mAidCache);
        assertThat(mServices.mCallback).isEqualTo(mCallback);
        assertThat(mServices.mSettingsObserver).isNotNull();
        verify(mContentResolver, times(2))
                .registerContentObserverAsUser(any(), anyBoolean(), any(), any(UserHandle.class));
        verify(mUserManager).getEnabledProfiles();
        verify(mObserver).getDefaultWalletRoleHolder(anyInt());
        assertThat(mServices.mDefaultWalletHolderPaymentService).isNull();
        verify(mCallback).onPreferredPaymentServiceChanged(any());
    }

    @Test
    public void testOnWalletRoleHolderChangedWithNullPackageName() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mUserIdDefaultWalletHolder = 42;
        mServices.mDefaultWalletHolderPaymentService = TEST_COMPONENT;

        mServices.onWalletRoleHolderChanged(null, USER_ID);

        verify(mCallback, times(2)).onPreferredPaymentServiceChanged(mCandidateCaptor.capture());
        List<ComponentNameAndUser> candidates = mCandidateCaptor.getAllValues();
        assertThat(candidates.get(0).getUserId()).isEqualTo(USER_ID);
        assertThat(candidates.get(1).getUserId()).isEqualTo(USER_ID);
        assertThat(candidates.get(1).getComponentName()).isNull();
    }

    @Test
    public void testOnWalletRoleHolderChangedWithNullPackageNameRepeatedly() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mUserIdDefaultWalletHolder = 42;
        mServices.mDefaultWalletHolderPaymentService = TEST_COMPONENT;

        mServices.onWalletRoleHolderChanged(null, USER_ID);
        // This second call should NOT trigger the callback
        mServices.onWalletRoleHolderChanged(null, USER_ID);

        verify(mCallback, times(2)).onPreferredPaymentServiceChanged(any());
    }

    @Test
    public void testOnWalletRoleHolderChangedWithExistingPackageNameAndExistingServiceInfos() {
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(getPaymentServices());
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        mServices.onWalletRoleHolderChanged(WALLET_HOLDER_PACKAGE_NAME, USER_ID);

        assertThat(mServices.mUserIdDefaultWalletHolder).isEqualTo(USER_ID);
        verify(mCallback, times(2)).onPreferredPaymentServiceChanged(mCandidateCaptor.capture());
        List<ComponentNameAndUser> candidates = mCandidateCaptor.getAllValues();
        assertThat(candidates.get(0).getUserId()).isEqualTo(USER_ID);
        assertThat(candidates.get(1).getUserId()).isEqualTo(USER_ID);

        assertThat(candidates.get(0).getComponentName()).isNull();
        assertThat(candidates.get(1).getComponentName()).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mDefaultWalletHolderPaymentService).isEqualTo(TEST_COMPONENT);
    }

    @Test
    public void testOnWalletRoleHolderChangedWithExistingPackageNameAndNoServiceInfo() {
        ArrayList<ApduServiceInfo> emptyList = new ArrayList<>();
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(emptyList);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        mServices.onWalletRoleHolderChanged(WALLET_HOLDER_PACKAGE_NAME, USER_ID);

        assertThat(mServices.mUserIdDefaultWalletHolder).isEqualTo(USER_ID);
        verify(mCallback).onPreferredPaymentServiceChanged(any());
        assertThat(mServices.mDefaultWalletHolderPaymentService).isNull();
    }

    @Test
    public void testOnWalletRoleHolderChangedWithIncorrectPackageName() {
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(getPaymentServices());
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        mServices.onWalletRoleHolderChanged(/* defaultWalletHolderPackageName= */ "", USER_ID);

        assertThat(mServices.mUserIdDefaultWalletHolder).isEqualTo(USER_ID);
        verify(mCallback).onPreferredPaymentServiceChanged(any());
        assertThat(mServices.mDefaultWalletHolderPaymentService).isNull();
    }

    @Test
    public void testOnWalletRoleHolderChangedSamePackageDifferentUser() {
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(getPaymentServices());
        when(mServicesCache.getInstalledServices(eq(USER_ID_2))).thenReturn(getPaymentServices());

        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        mServices.onWalletRoleHolderChanged(WALLET_HOLDER_PACKAGE_NAME, USER_ID);
        mServices.onWalletRoleHolderChanged(WALLET_HOLDER_PACKAGE_NAME, USER_ID_2);

        assertThat(mServices.mUserIdDefaultWalletHolder).isEqualTo(USER_ID_2);

        verify(mCallback, times(3)).onPreferredPaymentServiceChanged(mCandidateCaptor.capture());
        List<ComponentNameAndUser> candidates = mCandidateCaptor.getAllValues();
        assertThat(candidates.get(0).getUserId()).isEqualTo(USER_ID);
        assertThat(candidates.get(1).getUserId()).isEqualTo(USER_ID);
        assertThat(candidates.get(2).getUserId()).isEqualTo(USER_ID_2);

        assertThat(candidates.get(0).getComponentName()).isNull();
        assertThat(candidates.get(1).getComponentName()).isEqualTo(TEST_COMPONENT);
        assertThat(candidates.get(2).getComponentName()).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mDefaultWalletHolderPaymentService).isEqualTo(TEST_COMPONENT);
    }

    @Test
    public void testSetDefaultForNextTapWithNonNullService_NotifyChange() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;

        boolean result = mServices.setDefaultForNextTap(USER_ID, TEST_COMPONENT);

        assertThat(result).isTrue();
        assertThat(mServices.mNextTapDefault).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mNextTapDefaultUserId).isEqualTo(USER_ID);
        assertThat(mServices.mForegroundCurrent).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(FOREGROUND_UID);
        verify(mCallback).onPreferredForegroundServiceChanged(mCandidateCaptor.capture());
        assertThat(mCandidateCaptor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(mCandidateCaptor.getValue().getComponentName()).isEqualTo(TEST_COMPONENT);
    }

    @Test
    public void testSetDefaultForNextTapWithNullService_NoChange() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;
        mServices.mForegroundRequested = null;
        mServices.mForegroundCurrent = null;

        boolean result = mServices.setDefaultForNextTap(USER_ID, /* service= */ null);

        assertThat(result).isTrue();
        assertThat(mServices.mNextTapDefault).isNull();
        assertThat(mServices.mNextTapDefaultUserId).isEqualTo(USER_ID);
        assertThat(mServices.mForegroundCurrent).isEqualTo(null);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(0);
        verify(mCallback, never()).onPreferredForegroundServiceChanged(any());
    }

    @Test
    public void testSetDefaultForNextTapWithNonNullService_NoChange() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundCurrent = TEST_COMPONENT;

        boolean result = mServices.setDefaultForNextTap(FOREGROUND_UID, TEST_COMPONENT);

        assertThat(result).isTrue();
        assertThat(mServices.mNextTapDefault).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mNextTapDefaultUserId).isEqualTo(FOREGROUND_UID);
        assertThat(mServices.mForegroundCurrent).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(0);
        verify(mCallback, never()).onPreferredForegroundServiceChanged(any());
    }

    @Test
    public void testSetDefaultForNextTapWithNullService_NotifyChange() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;
        mServices.mForegroundRequested = null;
        mServices.mForegroundCurrent = TEST_COMPONENT;

        boolean result = mServices.setDefaultForNextTap(USER_ID, /* service= */ null);

        assertThat(result).isTrue();
        assertThat(mServices.mNextTapDefault).isNull();
        assertThat(mServices.mNextTapDefaultUserId).isEqualTo(USER_ID);
        assertThat(mServices.mForegroundCurrent).isEqualTo(null);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(FOREGROUND_UID);
        verify(mCallback).onPreferredForegroundServiceChanged(mCandidateCaptor.capture());
        assertThat(mCandidateCaptor.getValue().getUserId()).isEqualTo(FOREGROUND_UID);
        assertThat(mCandidateCaptor.getValue().getComponentName()).isNull();
    }

    @Test
    public void testOnServicesUpdatedWithNullForeground_NoChange() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundCurrent = null;

        mServices.onServicesUpdated();

        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(0);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(0);
    }

    @Test
    public void testOnServicesUpdatedWithNonNullForegroundAndPaymentServiceInfo_CommitsChange() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(true);
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(getPaymentServices());
        when(mServicesCache.getService(anyInt(), any())).thenReturn(mServiceInfoPayment);
        when(mObserver.getDefaultWalletRoleHolder(eq(USER_ID)))
                .thenReturn(new PackageAndUser(USER_ID, WALLET_HOLDER_PACKAGE_NAME));
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mUserIdDefaultWalletHolder = USER_ID;
        mServices.mForegroundCurrent = TEST_COMPONENT;
        mServices.mForegroundCurrentUid = FOREGROUND_UID;
        mServices.mPaymentDefaults.currentPreferred = null;
        mServices.mPaymentDefaults.preferForeground = false;

        mServices.onServicesUpdated();

        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(Process.INVALID_UID);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(Process.INVALID_UID);
        assertWalletRoleHolderUpdated();
    }

    @Test
    public void testOnServicesUpdatedWithNonNullForegroundAndNonPaymentServiceInfo_CommitsChange() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(true);
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(getPaymentServices());
        when(mServicesCache.getService(anyInt(), any())).thenReturn(mServiceInfoNonPayment);
        when(mObserver.getDefaultWalletRoleHolder(eq(USER_ID)))
                .thenReturn(new PackageAndUser(USER_ID, WALLET_HOLDER_PACKAGE_NAME));
        mResolveInfo.category = CardEmulation.CATEGORY_PAYMENT;
        mResolveInfo.defaultService = mServiceInfoNonPayment;
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mUserIdDefaultWalletHolder = USER_ID;
        mServices.mForegroundCurrent = TEST_COMPONENT;
        mServices.mForegroundCurrentUid = FOREGROUND_UID;
        mServices.mPaymentDefaults.currentPreferred = null;
        mServices.mPaymentDefaults.mUserHandle = mUserHandle;
        mServices.mPaymentDefaults.preferForeground = false;

        mServices.onServicesUpdated();

        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(Process.INVALID_UID);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(Process.INVALID_UID);
        assertWalletRoleHolderUpdated();
    }

    @Test
    public void testOnServicesUpdatedWithNonNullForegroundAndNonPaymentServiceInfo_NoChange() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(true);
        when(mServicesCache.getInstalledServices(eq(USER_ID))).thenReturn(getPaymentServices());
        when(mServicesCache.getService(anyInt(), any())).thenReturn(mServiceInfoNonPayment);
        when(mObserver.getDefaultWalletRoleHolder(eq(USER_ID)))
                .thenReturn(new PackageAndUser(USER_ID, WALLET_HOLDER_PACKAGE_NAME));
        mResolveInfo.category = CardEmulation.CATEGORY_PAYMENT;
        mResolveInfo.defaultService = null;
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mUserIdDefaultWalletHolder = USER_ID;
        mServices.mForegroundCurrent = TEST_COMPONENT;
        mServices.mForegroundCurrentUid = FOREGROUND_UID;
        mServices.mPaymentDefaults.currentPreferred = null;
        mServices.mPaymentDefaults.mUserHandle = mUserHandle;
        mServices.mPaymentDefaults.preferForeground = false;

        mServices.onServicesUpdated();

        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(0);
        assertThat(mServices.mForegroundCurrentUid).isEqualTo(FOREGROUND_UID);
        assertWalletRoleHolderUpdated();
    }

    @Test
    public void testRegisterPreferredForegroundServiceWithSuccess() {
        when(mForegroundUtils.registerUidToBackgroundCallback(any(), anyInt())).thenReturn(true);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mPaymentDefaults.currentPreferred = TEST_COMPONENT;

        boolean result = mServices.registerPreferredForegroundService(TEST_COMPONENT, USER_ID);

        assertThat(result).isTrue();
        assertThat(mServices.mForegroundRequested).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mForegroundUid).isEqualTo(USER_ID);
    }

    @Test
    public void testRegisterPreferredForegroundServiceWithFailure() {
        when(mForegroundUtils.registerUidToBackgroundCallback(any(), anyInt())).thenReturn(false);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mPaymentDefaults.currentPreferred = TEST_COMPONENT;

        boolean result = mServices.registerPreferredForegroundService(TEST_COMPONENT, USER_ID);

        assertThat(result).isFalse();
        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(0);
    }

    @Test
    public void testUnregisteredPreferredForegroundServiceInForeground_ReturnsSuccess() {
        when(mForegroundUtils.isInForeground(anyInt())).thenReturn(true);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;

        boolean result = mServices.unregisteredPreferredForegroundService(FOREGROUND_UID);

        assertThat(result).isTrue();
        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(Process.INVALID_UID);
    }

    @Test
    public void testUnregisteredPreferredForegroundServiceInForeground_ReturnsFailure() {
        when(mForegroundUtils.isInForeground(anyInt())).thenReturn(true);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;

        boolean result = mServices.unregisteredPreferredForegroundService(USER_ID);

        assertThat(result).isFalse();
        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(FOREGROUND_UID);
    }

    @Test
    public void testUnregisteredPreferredForegroundServiceNotInForeground_ReturnsFailure() {
        when(mForegroundUtils.isInForeground(anyInt())).thenReturn(false);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        boolean result = mServices.unregisteredPreferredForegroundService(USER_ID);

        assertThat(result).isFalse();
        assertThat(mServices.mForegroundRequested).isNull();
        assertThat(mServices.mForegroundUid).isEqualTo(0);
    }

    @Test
    public void testOnUidToBackground_SuccessfullyUnregistersService() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;

        mServices.onUidToBackground(FOREGROUND_UID);

        assertThat(mServices.mForegroundUid).isEqualTo(Process.INVALID_UID);
    }

    @Test
    public void testOnUidToBackground_FailsToUnregisterService() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;

        mServices.onUidToBackground(USER_ID);

        assertThat(mServices.mForegroundUid).isEqualTo(FOREGROUND_UID);
    }

    @Test
    public void testOnHostEmulationActivated() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mNextTapDefault = TEST_COMPONENT;

        mServices.onHostEmulationActivated();

        assertThat(mServices.mClearNextTapDefault).isTrue();
    }

    @Test
    public void testOnHostEmulationDeactivated() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mClearNextTapDefault = true;
        mServices.mNextTapDefault = TEST_COMPONENT;

        mServices.onHostEmulationDeactivated();

        assertThat(mServices.mNextTapDefault).isNull();
        assertThat(mServices.mClearNextTapDefault).isFalse();
    }

    @Test
    public void testOnUserSwitchedWithChange() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(false);
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mPaymentDefaults.preferForeground = false;
        mServices.mPaymentDefaults.currentPreferred = TEST_COMPONENT;

        mServices.onUserSwitched(USER_ID);

        assertThat(mServices.mPaymentDefaults.preferForeground).isTrue();
        assertThat(mServices.mPaymentDefaults.settingsDefault).isEqualTo(null);
        assertThat(mServices.mPaymentDefaults.currentPreferred).isEqualTo(null);
        assertThat(mServices.mPaymentDefaults.mUserHandle).isEqualTo(mUserHandle);
        verify(mCallback).onPreferredPaymentServiceChanged(mCandidateCaptor.capture());
        assertThat(mCandidateCaptor.getValue().getUserId()).isEqualTo(FOREGROUND_UID);
        assertThat(mCandidateCaptor.getValue().getComponentName()).isEqualTo(null);
    }

    @Test
    public void testOnUserSwitchedWithNoChange() throws Exception {
        when(mUserManager.getEnabledProfiles()).thenReturn(getUserHandles());
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mPaymentDefaults.preferForeground = false;
        mServices.mPaymentDefaults.currentPreferred = null;
        verify(mCallback).onPreferredPaymentServiceChanged(any());

        mServices.onUserSwitched(USER_ID);

        assertThat(mServices.mPaymentDefaults.preferForeground).isTrue();
        assertThat(mServices.mPaymentDefaults.settingsDefault).isEqualTo(null);
        assertThat(mServices.mPaymentDefaults.currentPreferred).isEqualTo(null);
        assertThat(mServices.mPaymentDefaults.mUserHandle).isEqualTo(null);
        verifyNoMoreInteractions(mCallback);
    }

    @Test
    public void testPackageHasPreferredServiceWithNullPackageName_ReturnsFalse() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        boolean result = mServices.packageHasPreferredService(/* packageName= */ null);

        assertThat(result).isFalse();
    }

    @Test
    public void testPackageHasPreferredServiceWithMatchingPackageName_ReturnsTrue() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mPaymentDefaults.currentPreferred = TEST_COMPONENT;

        boolean result = mServices.packageHasPreferredService(WALLET_HOLDER_PACKAGE_NAME);

        assertThat(result).isTrue();
    }

    @Test
    public void testPackageHasPreferredServiceWithNonMatchingPackageName_ReturnsFalse() {
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        boolean result = mServices.packageHasPreferredService(WALLET_HOLDER_PACKAGE_NAME);

        assertThat(result).isFalse();
    }

    @Test
    public void testDump() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(false);
        when(mUserManager.getUserName()).thenReturn("");
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        mServices.dump(null, mPrintWriter, null);

        verify(mPrintWriter, times(8)).println(anyString());
    }

    @Test
    public void testDump_withWalletRole() {
        when(mObserver.isWalletRoleFeatureEnabled()).thenReturn(true);
        when(mUserManager.getUserName()).thenReturn("");
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);

        mServices.dump(null, mPrintWriter, null);

        verify(mPrintWriter, times(7)).println(anyString());
    }

    private void assertWalletRoleHolderUpdated() {
        verify(mObserver, times(4)).isWalletRoleFeatureEnabled();
        verify(mObserver, times(2)).getDefaultWalletRoleHolder(eq(USER_ID));
        assertThat(mServices.mUserIdDefaultWalletHolder).isEqualTo(USER_ID);
        verify(mCallback).onPreferredPaymentServiceChanged(mCandidateCaptor.capture());
        List<ComponentNameAndUser> candidates = mCandidateCaptor.getAllValues();
        assertThat(candidates.get(0).getUserId()).isEqualTo(USER_ID);

        assertThat(candidates.get(0).getComponentName()).isEqualTo(TEST_COMPONENT);
        assertThat(mServices.mDefaultWalletHolderPaymentService).isEqualTo(TEST_COMPONENT);
    }

    private ArrayList<String> getAids() {
        ArrayList<String> aids = new ArrayList<>();
        aids.add("aid");
        return aids;
    }

    private ArrayList<ApduServiceInfo> getPaymentServices() {
        ArrayList<ApduServiceInfo> serviceInfos = new ArrayList<>();
        serviceInfos.add(mServiceInfoPayment);
        return serviceInfos;
    }

    private ArrayList<UserHandle> getUserHandles() {
        ArrayList<UserHandle> list = new ArrayList<>();
        list.add(mUserHandle);
        return list;
    }

    @Test
    public void testSettingObserverOnChange() {
        when(mUserManager.getUserName()).thenReturn("");
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        verify(mContentResolver, times(2))
                .registerContentObserverAsUser(
                        any(), anyBoolean(), mSettingsObserverCaptor.capture(), any());
        Uri uri =
                Settings.Secure.getUriFor(Constants.SETTINGS_SECURE_NFC_PAYMENT_DEFAULT_COMPONENT);
        mSettingsObserverCaptor.getValue().onChange(true, uri);
        verify(mObserver, atLeast(1)).isWalletRoleFeatureEnabled();
        assertTrue(mServices.mPaymentDefaults.preferForeground);
    }

    @Test
    public void testSettingObserverOnChange_compute() {
        when(mUserManager.getUserName()).thenReturn("");
        mServices =
                new PreferredServices(
                        mContext, mServicesCache, mAidCache, mObserver, mCallback);
        mServices.mForegroundUid = FOREGROUND_UID;
        boolean result = mServices.setDefaultForNextTap(USER_ID, TEST_COMPONENT);
        assertThat(result).isTrue();
        verify(mContentResolver, times(2))
                .registerContentObserverAsUser(
                        any(), anyBoolean(), mSettingsObserverCaptor.capture(), any());
        Uri uri =
                Settings.Secure.getUriFor(Constants.SETTINGS_SECURE_NFC_PAYMENT_DEFAULT_COMPONENT);
        mSettingsObserverCaptor.getValue().onChange(true, uri);
        verify(mObserver, atLeast(1)).isWalletRoleFeatureEnabled();
        assertTrue(mServices.mPaymentDefaults.preferForeground);
        verify(mCallback).onPreferredForegroundServiceChanged(any());
    }
}
