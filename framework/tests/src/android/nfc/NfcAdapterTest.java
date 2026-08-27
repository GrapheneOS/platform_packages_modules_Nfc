/*
 * Copyright (C) 2025 The Android Open Source Project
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

package android.nfc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.IBinder;
import android.os.RemoteException;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.platform.test.flag.junit.CheckFlagsRule;
import android.platform.test.flag.junit.DeviceFlagsValueProvider;

import com.android.dx.mockito.inline.extended.ExtendedMockito;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;
import org.mockito.internal.util.reflection.FieldSetter;
import org.mockito.quality.Strictness;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

public class NfcAdapterTest {
    @Rule
    public final CheckFlagsRule mCheckFlagsRule = DeviceFlagsValueProvider.createCheckFlagsRule();

    @Mock
    private IT4tNdefNfcee mockService;
    @Mock
    private Context mMockContext;
    @Mock
    private PackageManager mPackageManager;
    @Mock
    private NfcServiceManager mNfcServiceManager;
    @Mock
    private NfcServiceManager.ServiceRegisterer mServiceRegisterer;
    @Mock
    private IBinder mIBinder;
    @Mock
    private INfcAdapter mINfcAdapterServices;
    @Mock
    private INfcTag mTag;
    @Mock
    private INfcFCardEmulation mNfcFCardEmulation;
    @Mock
    private INfcCardEmulation mINfcCardEmulation;
    private MockitoSession mMockitoSession;

    @Before
    public void setUp() {
        mMockitoSession = ExtendedMockito.mockitoSession()
                .mockStatic(NfcFrameworkInitializer.class)
                .strictness(Strictness.LENIENT)
                .startMocking();
        MockitoAnnotations.initMocks(this);
    }

    @After
    public void tearDown() {
        mMockitoSession.finishMocking();
    }

    private NfcAdapter createNfcInstance() throws RemoteException {
        try {
            java.lang.reflect.Field isInit = NfcAdapter.class.getDeclaredField("sIsInitialized");
            isInit.setAccessible(true);
            isInit.set(null, false);

            java.lang.reflect.Field service = NfcAdapter.class.getDeclaredField("sService");
            service.setAccessible(true);
            service.set(null, null);

            java.lang.reflect.Field adapters = NfcAdapter.class.getDeclaredField("sNfcAdapters");
            adapters.setAccessible(true);
            java.util.HashMap map = (java.util.HashMap) adapters.get(null);
            if (map != null) {
                map.clear();
            }
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }
        when(mMockContext.getPackageName()).thenReturn("com.android.test");
        when(mMockContext.getPackageManager()).thenReturn(mPackageManager);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC)).thenReturn(true);
        when(mPackageManager.hasSystemFeature(
                PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)).thenReturn(true);
        when(mPackageManager.hasSystemFeature(PackageManager.FEATURE_NFC_CHARGING)).thenReturn(
                true);
        when(NfcFrameworkInitializer.getNfcServiceManager()).thenReturn(mNfcServiceManager);
        when(mNfcServiceManager.getNfcManagerServiceRegisterer()).thenReturn(mServiceRegisterer);
        when(mServiceRegisterer.get()).thenReturn(mIBinder);
        when(mIBinder.queryLocalInterface(any())).thenReturn(mINfcAdapterServices);
        when(mINfcAdapterServices.getNfcTagInterface()).thenReturn(mTag);
        when(mINfcAdapterServices.getNfcFCardEmulationInterface()).thenReturn(mNfcFCardEmulation);
        when(mINfcAdapterServices.getNfcCardEmulationInterface()).thenReturn(mINfcCardEmulation);
        when(mINfcAdapterServices.getT4tNdefNfceeInterface()).thenReturn(mockService);

        NfcAdapter adapter = NfcAdapter.getNfcAdapter(mMockContext);
        try {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("sService"),
                    mINfcAdapterServices);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        return adapter;
    }

    @Test
    public void testGetNfcAdapterInstance() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        assertNotNull(nfcAdapter);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testDisableForegroundNdefPush() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        try {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        adapter.disableForegroundDispatch(mock(Activity.class));
    }

    @Test
    public void testDisableNdefPush() throws RemoteException {
        assertFalse(createNfcInstance().disableNdefPush());
    }

    @Test(expected = NullPointerException.class)
    public void testDispatchWithNullTag() throws RemoteException {
        createNfcInstance().dispatch(null);
    }

    @Test
    public void testDispatch() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        Tag tag = mock(Tag.class);

        adapter.dispatch(tag);
        verify(mINfcAdapterServices).dispatch(tag);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testEnableForegroundNdefPush() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        try {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        adapter.enableForegroundNdefPush(mock(Activity.class), mock(NdefMessage.class));
    }

    @Test
    public void testEnableNdefPush() throws RemoteException {
        assertFalse(createNfcInstance().enableNdefPush());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetDefaultAdapterWithNullContext() {
        NfcAdapter.getDefaultAdapter(null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetDefaultAdapterWithNoApplicationContext() {
        when(mMockContext.getApplicationContext()).thenReturn(null);

        NfcAdapter.getDefaultAdapter(mMockContext);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testGetNfcAdapterExtrasInterfaceWithNullContext() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter, nfcAdapter.getClass().getDeclaredField("mContext"),
                    null);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.getNfcAdapterExtrasInterface();
    }

    @Test
    public void testGetNfcAdapterExtrasInterface() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        try {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("mContext"),
                    mMockContext);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mMockContext.getPackageName()).thenReturn("android.nfc");

        adapter.getNfcAdapterExtrasInterface();
        verify(mINfcAdapterServices).getNfcAdapterExtrasInterface("android.nfc");
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testGetNfcDtaInterfaceWithNullContext() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter, nfcAdapter.getClass().getDeclaredField("mContext"),
                    null);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        nfcAdapter.getNfcDtaInterface();
    }

    @Test
    public void testGetNfcDtaInterface() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        try {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("mContext"),
                    mMockContext);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mMockContext.getPackageName()).thenReturn("android.nfc");

        adapter.getNfcDtaInterface();
        verify(mINfcAdapterServices).getNfcDtaInterface("android.nfc");
    }

    @Test
    public void testGetNfcFCardEmulationService() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sTagService"),
                    mTag);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasCeFeature"),
                    true);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sCardEmulationService"),
                    mINfcCardEmulation);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sNfcFCardEmulationService"),
                    mNfcFCardEmulation);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.getState()).thenReturn(NfcAdapter.STATE_ON);

        nfcAdapter.getNfcFCardEmulationService();
        verify(mINfcAdapterServices, atLeastOnce()).getState();
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testGetSupportedOffHostSecureElementsWithNullContext() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter, nfcAdapter.getClass().getDeclaredField("mContext"),
                    null);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        nfcAdapter.getSupportedOffHostSecureElements();

    }

    @Test
    public void testGetSupportedOffHostSecureElementsWithNoPackageManager() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        Context context = mock(Context.class);
        try {
            FieldSetter.setField(nfcAdapter, nfcAdapter.getClass().getDeclaredField("mContext"),
                    context);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(context.getPackageManager()).thenReturn(null);

        nfcAdapter.getSupportedOffHostSecureElements();
        verify(context).getPackageManager();
    }

    @Test
    public void testGetSupportedOffHostSecureElementsWithPackageManager() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        Context context = mock(Context.class);
        PackageManager packageManager = mock(PackageManager.class);
        try {
            FieldSetter.setField(nfcAdapter, nfcAdapter.getClass().getDeclaredField("mContext"),
                    context);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(packageManager.hasSystemFeature(
                PackageManager.FEATURE_NFC_OFF_HOST_CARD_EMULATION_UICC)).thenReturn(true);
        when(packageManager.hasSystemFeature(
                PackageManager.FEATURE_NFC_OFF_HOST_CARD_EMULATION_ESE)).thenReturn(true);
        when(context.getPackageManager()).thenReturn(packageManager);

        List<String> hostList = nfcAdapter.getSupportedOffHostSecureElements();
        verify(context).getPackageManager();
        assertTrue(hostList.contains("SIM"));
        assertTrue(hostList.contains("eSE"));
    }

    @Test
    public void testGetTagIntentAppPreferenceForUser() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int userId = 123;
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.isTagIntentAppPreferenceSupported()).thenReturn(true);

        nfcAdapter.getTagIntentAppPreferenceForUser(userId);
        verify(mINfcAdapterServices).getTagIntentAppPreferenceForUser(userId);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testGetTagIntentAppPreferenceForUserWithoutNfcFeature()
            throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int userId = 123;
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.getTagIntentAppPreferenceForUser(userId);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testGetTagIntentAppPreferenceForUserWithDeviceNotsupportedNfc()
            throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int userId = 123;
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.isTagIntentAppPreferenceSupported()).thenReturn(false);

        nfcAdapter.getTagIntentAppPreferenceForUser(userId);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testGetWlcListenerDeviceInfoWithoutNfcWlcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.getWlcListenerDeviceInfo();
    }

    @Test
    public void testGetWlcListenerDeviceInfo() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.getWlcListenerDeviceInfo();
        verify(mINfcAdapterServices).getWlcListenerDeviceInfo();
    }

    @Test
    public void testGetTagService() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sTagService"),
                    mTag);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasCeFeature"),
                    true);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sCardEmulationService"),
                    mINfcCardEmulation);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sNfcFCardEmulationService"),
                    mNfcFCardEmulation);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.getState()).thenReturn(NfcAdapter.STATE_ON);

        nfcAdapter.getTagService();
        verify(mINfcAdapterServices, atLeastOnce()).getState();
    }

    @Test
    public void testIndicateDataMigration() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        String pkgName = "android.nfc";
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mContext"),
                    mMockContext);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mMockContext.getPackageName()).thenReturn(pkgName);

        nfcAdapter.indicateDataMigration(true);
        verify(mINfcAdapterServices).indicateDataMigration(true, pkgName);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testInvokeBeamWithoutNfcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.invokeBeam(mock(Activity.class));
    }

    @Test
    public void testInvokeBeam() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        assertFalse(nfcAdapter.invokeBeam(mock(Activity.class)));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testIsNdefPushEnabledWithoutNfcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.isNdefPushEnabled();
    }

    @Test
    public void testIsNdefPushEnabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        assertFalse(nfcAdapter.isNdefPushEnabled());
    }

    @Test
    public void testIsObserveModeEnabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();

        nfcAdapter.isObserveModeEnabled();
        verify(mINfcAdapterServices).isObserveModeEnabled();
    }

    @Test
    public void testIsWlcEnabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.isWlcEnabled();
        verify(mINfcAdapterServices).isWlcEnabled();
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testIsWlcEnabledWithoutNfcWlcEnabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.isWlcEnabled();
    }

    @Test
    public void testNotifyTestHceData() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int tech = 1;
        byte[] data = "data".getBytes();

        nfcAdapter.notifyTestHceData(tech, data);
        verify(mINfcAdapterServices).notifyTestHceData(tech, data);
    }

    @Test
    public void testPausePolling() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int timeoutInMs = 100;

        nfcAdapter.pausePolling(timeoutInMs);
        verify(mINfcAdapterServices).pausePolling(timeoutInMs);
    }

    @Test
    public void testRegisterControllerAlwaysOnListener() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        NfcControllerAlwaysOnListener nfcControllerAlwaysOnListener = mock(
                NfcControllerAlwaysOnListener.class);
        Executor executor = mock(Executor.class);
        NfcAdapter.ControllerAlwaysOnListener controllerAlwaysOnListener = mock(
                NfcAdapter.ControllerAlwaysOnListener.class);
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mControllerAlwaysOnListener"),
                    nfcControllerAlwaysOnListener);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.registerControllerAlwaysOnListener(executor, controllerAlwaysOnListener);
        verify(nfcControllerAlwaysOnListener).register(executor, controllerAlwaysOnListener);
    }

    @Test
    public void testRegisterWlcStateListener() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        Executor executor = mock(Executor.class);
        NfcAdapter.WlcStateListener listener = mock(NfcAdapter.WlcStateListener.class);
        NfcWlcStateListener mNfcWlcStateListener = mock(NfcWlcStateListener.class);
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mNfcWlcStateListener"),
                    mNfcWlcStateListener);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.registerWlcStateListener(executor, listener);
        verify(mNfcWlcStateListener).register(executor, listener);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testRegisterWlcStateListenerWithoutNfcWlcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        Executor executor = mock(Executor.class);
        NfcAdapter.WlcStateListener listener = mock(NfcAdapter.WlcStateListener.class);
        NfcWlcStateListener mNfcWlcStateListener = mock(NfcWlcStateListener.class);
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mNfcWlcStateListener"),
                    mNfcWlcStateListener);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.registerWlcStateListener(executor, listener);
    }

    @Test
    public void testResumePolling() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();

        nfcAdapter.resumePolling();
        verify(mINfcAdapterServices).resumePolling();
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetBeamPushUris() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        Uri[] uris = new Uri[]{};
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setBeamPushUris(uris, mock(Activity.class));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetBeamPushUrisCallback() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setBeamPushUrisCallback(mock(NfcAdapter.CreateBeamUrisCallback.class),
                mock(Activity.class));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetControllerAlwaysOnWithoutNfcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasCeFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setControllerAlwaysOn(true);
    }

    @Test
    public void testSetControllerAlwaysOnWithControllerAlwaysEnabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasCeFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        assertTrue(nfcAdapter.setControllerAlwaysOn(true));
        verify(mINfcAdapterServices).setControllerAlwaysOn(
                NfcAdapter.CONTROLLER_ALWAYS_ON_MODE_DEFAULT);
    }

    @Test
    public void testSetControllerAlwaysOnWithControllerAlwaysDisabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasCeFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        assertTrue(nfcAdapter.setControllerAlwaysOn(false));
        verify(mINfcAdapterServices).setControllerAlwaysOn(NfcAdapter.CONTROLLER_ALWAYS_ON_DISABLE);
    }

    @Test(expected = IllegalStateException.class)
    public void testEnforceResumedWhenActivityIsPaused() throws RemoteException {
        Activity activity = mock(Activity.class);
        when(activity.isResumed()).thenReturn(false);

        createNfcInstance().enforceResumed(activity);
    }

    @Test
    public void testGetSdkVersionForNoContext() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mContext"),
                    null);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        assertEquals(android.os.Build.VERSION_CODES.GINGERBREAD, nfcAdapter.getSdkVersion());
    }

    @Test
    public void testGetSdkVersion() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        ApplicationInfo appInfo = mock(ApplicationInfo.class);
        appInfo.targetSdkVersion = android.os.Build.VERSION_CODES.S;
        when(mMockContext.getApplicationInfo()).thenReturn(appInfo);

        assertEquals(android.os.Build.VERSION_CODES.S, nfcAdapter.getSdkVersion());
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetNdefPushMessageWithoutNfcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setNdefPushMessage(mock(NdefMessage.class), mock(Activity.class),
                mock(Activity.class));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetNdefPushMessageWithoutNfcFeatureWithFlag() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setNdefPushMessage(mock(NdefMessage.class), mock(Activity.class), 1);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetNdefPushMessageCallbackWithoutNfcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setNdefPushMessageCallback(mock(NfcAdapter.CreateNdefMessageCallback.class),
                mock(Activity.class), mock(Activity.class));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetOnNdefPushCompleteCallbackWithoutNfcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setOnNdefPushCompleteCallback(mock(NfcAdapter.OnNdefPushCompleteCallback.class),
                mock(Activity.class), mock(Activity.class));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testSetTagIntentAppPreferenceForUserWithoutAppPreferenceSupport()
            throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int userId = 123;
        String pkg = "example.nfc";
        boolean allow = false;
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.isTagIntentAppPreferenceSupported()).thenReturn(false);

        nfcAdapter.setTagIntentAppPreferenceForUser(userId, pkg, allow);
    }

    @Test
    public void testSetTagIntentAppPreferenceForUserWithAppPreferenceSupport()
            throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        int userId = 123;
        String pkg = "example.nfc";
        boolean allow = true;
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.isTagIntentAppPreferenceSupported()).thenReturn(true);
        when(mINfcAdapterServices.setTagIntentAppPreferenceForUser(userId, pkg, allow)).thenReturn(
                NfcAdapter.TAG_INTENT_APP_PREF_RESULT_SUCCESS);

        assertEquals(NfcAdapter.TAG_INTENT_APP_PREF_RESULT_SUCCESS,
                nfcAdapter.setTagIntentAppPreferenceForUser(userId, pkg, allow));
    }

    @Test
    public void testSetWlcEnabled() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        when(mINfcAdapterServices.setWlcEnabled(true)).thenReturn(true);

        nfcAdapter.setWlcEnabled(true);
        verify(mINfcAdapterServices).setWlcEnabled(true);
    }

    @Test
    public void testSetWlcEnabledWithoutNfcWlcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.setWlcEnabled(true);
    }

    @Test
    public void testUnregisterControllerAlwaysOnListener() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        NfcControllerAlwaysOnListener mControllerAlwaysOnListener = mock(
                NfcControllerAlwaysOnListener.class);
        NfcAdapter.ControllerAlwaysOnListener listener = mock(
                NfcAdapter.ControllerAlwaysOnListener.class);
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mControllerAlwaysOnListener"),
                    mControllerAlwaysOnListener);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.unregisterControllerAlwaysOnListener(listener);
        verify(mControllerAlwaysOnListener).unregister(listener);
    }

    @Test
    public void testUnregisterWlcStateListener() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        NfcWlcStateListener mNfcWlcStateListener = mock(NfcWlcStateListener.class);
        NfcAdapter.WlcStateListener listener = mock(NfcAdapter.WlcStateListener.class);
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("mNfcWlcStateListener"),
                    mNfcWlcStateListener);
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    true);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.unregisterWlcStateListener(listener);
        verify(mNfcWlcStateListener).unregister(listener);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void testUnregisterWlcStateListenerWithoutNFcWlcFeature() throws RemoteException {
        NfcAdapter nfcAdapter = createNfcInstance();
        NfcAdapter.WlcStateListener listener = mock(NfcAdapter.WlcStateListener.class);
        try {
            FieldSetter.setField(nfcAdapter,
                    nfcAdapter.getClass().getDeclaredField("sHasNfcWlcFeature"),
                    false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }

        nfcAdapter.unregisterWlcStateListener(listener);
    }

    @Test(expected = IllegalArgumentException.class)
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testSetDiscoveryTechnology_invalidPollReset() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        adapter.setDiscoveryTechnology(null,
                NfcAdapter.FLAG_RESET_DEFAULT_TECH | NfcAdapter.FLAG_READER_NFC_A,
                NfcAdapter.FLAG_LISTEN_KEEP);
    }

    @Test(expected = IllegalArgumentException.class)
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testSetDiscoveryTechnology_invalidListenReset() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        adapter.setDiscoveryTechnology(null,
                NfcAdapter.FLAG_READER_KEEP,
                NfcAdapter.FLAG_RESET_DEFAULT_TECH | NfcAdapter.FLAG_LISTEN_NFC_PASSIVE_A);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testSetDiscoveryTechnology_validResetBoth_nullActivity() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        int flags = NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH;
        adapter.setDiscoveryTechnology(null, flags, flags);
        verify(mINfcAdapterServices).updateDiscoveryTechnology(
                any(), eq(flags), eq(flags), any());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testSetDiscoveryTechnology_validResetPollOnly() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        int pollFlags = NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH;
        adapter.setDiscoveryTechnology(null, pollFlags, NfcAdapter.FLAG_LISTEN_KEEP);
        verify(mINfcAdapterServices).updateDiscoveryTechnology(
                any(), eq(pollFlags), eq(NfcAdapter.FLAG_LISTEN_KEEP), any());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testSetDiscoveryTechnology_validResetListenOnly() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        int listenFlags = NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH;
        adapter.setDiscoveryTechnology(null, NfcAdapter.FLAG_READER_KEEP, listenFlags);
        verify(mINfcAdapterServices).updateDiscoveryTechnology(
                any(), eq(NfcAdapter.FLAG_READER_KEEP), eq(listenFlags), any());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFCSTACK_26Q4_UPDATES)
    public void testSetDiscoveryTechnology_validResetWithActivity() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        Activity activity = mock(Activity.class);
        int flags = NfcAdapter.FLAG_SET_DEFAULT_TECH | NfcAdapter.FLAG_RESET_DEFAULT_TECH;
        adapter.setDiscoveryTechnology(activity, flags, flags);
        verify(mINfcAdapterServices).updateDiscoveryTechnology(
                any(), eq(flags), eq(flags), any());
    }

    @Test
    public void testSetRetailDemoModeEnabled() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        NfcOemExtension oemExtension = adapter.getNfcOemExtension();
        assertNotNull(oemExtension);

        oemExtension.setRetailDemoModeEnabled(true);
        verify(mINfcAdapterServices).setRetailDemoModeEnabled(true);

        when(mINfcAdapterServices.isRetailDemoModeEnabled()).thenReturn(true);
        assertTrue(oemExtension.isRetailDemoModeEnabled());

        oemExtension.setRetailDemoModeEnabled(false);
        verify(mINfcAdapterServices).setRetailDemoModeEnabled(false);

        when(mINfcAdapterServices.isRetailDemoModeEnabled()).thenReturn(false);
        assertFalse(oemExtension.isRetailDemoModeEnabled());
    }

    @Test
    public void testSetReaderModeOverwriteBlocked() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        NfcOemExtension oemExtension = adapter.getNfcOemExtension();
        assertNotNull(oemExtension);

        oemExtension.setReaderModeOverwriteBlocked(true);
        verify(mINfcAdapterServices).setReaderModeOverwriteBlocked(true);

        when(mINfcAdapterServices.isReaderModeOverwriteBlocked()).thenReturn(true);
        assertTrue(oemExtension.isReaderModeOverwriteBlocked());

        oemExtension.setReaderModeOverwriteBlocked(false);
        verify(mINfcAdapterServices).setReaderModeOverwriteBlocked(false);

        when(mINfcAdapterServices.isReaderModeOverwriteBlocked()).thenReturn(false);
        assertFalse(oemExtension.isReaderModeOverwriteBlocked());
    }

    @Test
    public void testIsReaderModeAllowed() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        when(mINfcAdapterServices.isReaderModeAllowed()).thenReturn(true);
        assertTrue(adapter.isReaderModeAllowed());

        when(mINfcAdapterServices.isReaderModeAllowed()).thenReturn(false);
        assertFalse(adapter.isReaderModeAllowed());
    }

    @Test
    public void testIsReaderModeAllowed_noNfcFeature() throws Exception {
        NfcAdapter adapter = createNfcInstance();
        try {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("sHasNfcFeature"),
                    false);
            assertThrows(UnsupportedOperationException.class,
                    () -> adapter.isReaderModeAllowed());
        } finally {
            FieldSetter.setField(adapter, adapter.getClass().getDeclaredField("sHasNfcFeature"),
                    true);
        }
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testGetAidsForPaymentPermission() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        when(mINfcAdapterServices.getAidsForPaymentPermission())
                .thenReturn(List.of("325041592E5359532E4444463031", "A0000000031010"));
        List<String> aids = adapter.getAidsForPaymentPermission();
        assertNotNull(aids);
        assertEquals(2, aids.size());
        assertTrue(aids.contains("325041592E5359532E4444463031"));
        assertTrue(aids.contains("A0000000031010"));
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testGetAidsForPaymentPermission_emptyList() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        when(mINfcAdapterServices.getAidsForPaymentPermission())
                .thenReturn(Collections.emptyList());
        List<String> aids = adapter.getAidsForPaymentPermission();
        assertNotNull(aids);
        assertTrue(aids.isEmpty());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testGetAidsForPaymentPermission_remoteException() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        when(mINfcAdapterServices.getAidsForPaymentPermission()).thenThrow(new RemoteException());
        List<String> aids = adapter.getAidsForPaymentPermission();
        assertNotNull(aids);
        assertTrue(aids.isEmpty());
    }

    @Test(expected = UnsupportedOperationException.class)
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testGetAidsForPaymentPermission_unsupportedDevice() throws RemoteException {
        NfcAdapter adapter = createNfcInstance();
        try {
            FieldSetter.setField(
                    adapter, adapter.getClass().getDeclaredField("sHasNfcFeature"), false);
            FieldSetter.setField(
                    adapter, adapter.getClass().getDeclaredField("sHasCeFeature"), false);
        } catch (NoSuchFieldException nsfe) {
            throw new RuntimeException(nsfe);
        }
        adapter.getAidsForPaymentPermission();
    }
}
