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

import static com.android.nfc.cardemulation.AidRoutingManager.AID_MATCHING_EXACT_ONLY;
import static com.android.nfc.cardemulation.AidRoutingManager.AID_MATCHING_EXACT_OR_PREFIX;
import static com.android.nfc.cardemulation.AidRoutingManager.AID_MATCHING_EXACT_OR_SUBSET_OR_PREFIX;
import static com.android.nfc.cardemulation.AidRoutingManager.AID_MATCHING_PREFIX_ONLY;
import static com.android.nfc.cardemulation.AidRoutingManager.CONFIGURE_ROUTING_FAILURE_TABLE_FULL;
import static com.android.nfc.cardemulation.AidRoutingManager.CONFIGURE_ROUTING_SUCCESS;
import static com.android.nfc.cardemulation.AidRoutingManager.ROUTE_HOST;

import static com.google.common.truth.Truth.assertThat;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.test.runner.AndroidJUnit4;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.nfc.NfcService;
import com.android.nfc.NfcStatsLog;
import com.android.nfc.cardemulation.AidRoutingManager.AidEntry;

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
import java.util.HashMap;
import java.util.HashSet;

@RunWith(AndroidJUnit4.class)
public class AidRoutingManagerTest {

    private AidRoutingManager mManager;
    private MockitoSession mStaticMockSession;

    @Mock private RoutingOptionManager mRoutingOptionManager;
    @Mock private NfcService mNfcService;
    @Mock private PrintWriter mPw;

    @Captor private ArgumentCaptor<String> mRoutedAidsCaptor;
    @Captor private ArgumentCaptor<Integer> mRouteCaptor;
    @Captor private ArgumentCaptor<Integer> mAidTypeCaptor;
    @Captor private ArgumentCaptor<Integer> mPowerCaptor;
    @Captor private ArgumentCaptor<Integer> mCodeCaptor;
    @Captor private ArgumentCaptor<Integer> mArg1Captor;
    @Captor private ArgumentCaptor<Integer> mArg2Captor;
    @Captor private ArgumentCaptor<Integer> mArg3Captor;

    private static final int DEFAULT_ROUTE = 0;
    private static final int OVERRIDE_DEFAULT_ROUTE = 10;
    private static final int DEFAULT_OFFHOST_ROUTE = 20;
    private static final int OVERRIDE_ISODEP_ROUTE = 30;
    private static final byte[] OFFHOST_ROUTE_UICC = new byte[] {5, 6, 7, 8};
    private static final byte[] OFFHOST_ROUTE_ESE = new byte[] {1, 2, 3, 4};
    private static final int FIRST_AID_ENTRY_POWER = 1;
    private static final int FIRST_AID_ENTRY_AID_INFO = 2;
    private static final int SECOND_AID_ENTRY_POWER = 3;
    private static final int SECOND_AID_ENTRY_AID_INFO = 4;
    private static final int THIRD_AID_ENTRY_POWER = 5;
    private static final int THIRD_AID_ENTRY_AID_INFO = 6;
    private static final int FOURTH_AID_ENTRY_POWER = 7;
    private static final int FOURTH_AID_ENTRY_AID_INFO = 8;

    @Before
    public void setUp() {
        mStaticMockSession =
                ExtendedMockito.mockitoSession()
                        .mockStatic(RoutingOptionManager.class)
                        .mockStatic(NfcService.class)
                        .mockStatic(NfcStatsLog.class)
                        .strictness(Strictness.LENIENT)
                        .startMocking();
        MockitoAnnotations.initMocks(this);
        when(RoutingOptionManager.getInstance()).thenReturn(mRoutingOptionManager);
        when(NfcService.getInstance()).thenReturn(mNfcService);
    }

    @After
    public void tearDown() {
        mStaticMockSession.finishMocking();
    }

    @Test
    public void testConstructor() {
        mManager = new AidRoutingManager();
    }

    @Test
    public void testSupportsAidPrefixRouting_ReturnsTrue() {
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_PREFIX);
        mManager = new AidRoutingManager();

        boolean result = mManager.supportsAidPrefixRouting();

        assertThat(result).isTrue();
    }

    @Test
    public void testSupportsAidPrefixRouting_ReturnsFalse() {
        when(mRoutingOptionManager.getAidMatchingSupport()).thenReturn(AID_MATCHING_EXACT_ONLY);
        mManager = new AidRoutingManager();

        boolean result = mManager.supportsAidPrefixRouting();

        assertThat(result).isFalse();
    }

    @Test
    public void testSupportsAidSubsetRouting_ReturnsTrue() {
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_SUBSET_OR_PREFIX);
        mManager = new AidRoutingManager();

        boolean result = mManager.supportsAidSubsetRouting();

        assertThat(result).isTrue();
    }

    @Test
    public void testSupportsAidSubsetRouting_ReturnsFalse() {
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_PREFIX);
        mManager = new AidRoutingManager();

        boolean result = mManager.supportsAidSubsetRouting();

        assertThat(result).isFalse();
    }

    @Test
    public void testCalculateAidRouteSizeWithEmptyCache() {
        mManager = new AidRoutingManager();

        int result = mManager.calculateAidRouteSize(new HashMap<String, AidEntry>());

        assertThat(result).isEqualTo(0);
    }

    @Test
    public void testCalculateAidRouteSizeWithNonEmptyCache() {
        String firstAidEntry = "0000000000";
        String secondAidEntry = "000000000000000";
        HashMap<String, AidEntry> cache = new HashMap<>();
        cache.put(firstAidEntry + "*", null);
        cache.put(secondAidEntry, null);
        mManager = new AidRoutingManager();

        int result = mManager.calculateAidRouteSize(cache);

        int expected = (firstAidEntry.length() / 2) + 4 + (secondAidEntry.length() / 2) + 4;
        assertThat(result).isEqualTo(expected);
    }

    @Test
    public void testConfigureRoutingWithEmptyMap_ReturnsFalse() {
        mManager = new AidRoutingManager();

        int result =
                mManager.configureRouting(
                        /* aidMap= */ new HashMap<String, AidEntry>(),
                        /* force= */ false,
                        /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is overridden to the value OVERRIDE_DEFAULT_ROUTE.
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are non-null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_PREFIX_ONLY
     *  (4) mDefaultIsoDepRoute is equal to ROUTE_HOST (so that the default route is registered)
     *  (5) NCI Version 2 is used.
     *
     *  Ultimately, the contents of aidMap should be committed.
     */
    @Test
    public void testConfigureRoutingTestCase1_CommitsCache() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(true);
        when(mRoutingOptionManager.getDefaultOffHostRoute()).thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultRoute()).thenReturn(OVERRIDE_DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(OFFHOST_ROUTE_UICC);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(OFFHOST_ROUTE_ESE);
        when(mRoutingOptionManager.getAidMatchingSupport()).thenReturn(AID_MATCHING_PREFIX_ONLY);
        when(mRoutingOptionManager.getDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(OFFHOST_ROUTE_ESE[1] & 0xFF);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(OFFHOST_ROUTE_UICC[0] & 0xFF);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_2_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);
        mManager = new AidRoutingManager();
        mManager.mRouteForAid.put("first*", 0);
        mManager.mRouteForAid.put("second#", 0);
        mManager.mRouteForAid.put("third", 0);

        int result =
                mManager.configureRouting(
                        getAidMap(), /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService, times(3))
                .routeAids(
                        mRoutedAidsCaptor.capture(),
                        mRouteCaptor.capture(),
                        mAidTypeCaptor.capture(),
                        mPowerCaptor.capture());
        assertThat(mRoutedAidsCaptor.getAllValues().get(0)).isEqualTo("");
        assertThat(mRoutedAidsCaptor.getAllValues().get(1)).isEqualTo("firstAidEntry");
        assertThat(mRoutedAidsCaptor.getAllValues().get(2)).isEqualTo("fourthAidEntry");
        assertThat(mRouteCaptor.getAllValues().get(0)).isEqualTo(OVERRIDE_DEFAULT_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(1)).isEqualTo(OFFHOST_ROUTE_ESE[1]);
        assertThat(mRouteCaptor.getAllValues().get(2)).isEqualTo(OFFHOST_ROUTE_UICC[0]);
        assertThat(mAidTypeCaptor.getAllValues().get(0))
                .isEqualTo(RegisteredAidCache.AID_ROUTE_QUAL_PREFIX);
        assertThat(mAidTypeCaptor.getAllValues().get(1)).isEqualTo(FIRST_AID_ENTRY_AID_INFO);
        assertThat(mAidTypeCaptor.getAllValues().get(2)).isEqualTo(FOURTH_AID_ENTRY_AID_INFO);
        assertThat(mPowerCaptor.getAllValues().get(0))
                .isEqualTo(RegisteredAidCache.POWER_STATE_ALL);
        assertThat(mPowerCaptor.getAllValues().get(1)).isEqualTo(FIRST_AID_ENTRY_POWER);
        assertThat(mPowerCaptor.getAllValues().get(2)).isEqualTo(FOURTH_AID_ENTRY_POWER);
        verify(mNfcService).commitRouting(anyBoolean());
        assertThat(mManager.mDefaultRoute).isEqualTo(OVERRIDE_DEFAULT_ROUTE);
        assertThat(mManager.mRouteForAid.size()).isEqualTo(3);
        assertThat(mManager.mPowerForAid.size()).isEqualTo(3);
        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(3);
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is unmodified (DEFAULT_ROUTE).
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are non-null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_PREFIX_ONLY
     *  (4) mDefaultIsoDepRoute is equal to ROUTE_HOST (so that the default route is registered)
     *  (5) NCI Version 1 is used.
     *
     *  Ultimately, nothing is committed and an error message is written to NfcStatsLog.
     */
    @Test
    public void testConfigureRoutingTestCase2_WritesError() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(false);
        when(mRoutingOptionManager.getDefaultOffHostRoute()).thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getDefaultRoute()).thenReturn(DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(OFFHOST_ROUTE_UICC);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(OFFHOST_ROUTE_ESE);
        when(mRoutingOptionManager.getAidMatchingSupport()).thenReturn(AID_MATCHING_PREFIX_ONLY);
        when(mRoutingOptionManager.getDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.isAutoChangeEnabled()).thenReturn(true);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(OFFHOST_ROUTE_ESE[1] & 0xFF);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(OFFHOST_ROUTE_UICC[0] & 0xFF);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_1_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);
        mManager = new AidRoutingManager();

        int result =
                mManager.configureRouting(
                        getAidMap(), /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_FAILURE_TABLE_FULL);
        verify(mNfcService, never()).unrouteAids(anyString());
        verify(mNfcService, never()).routeAids(anyString(), anyInt(), anyInt(), anyInt());
        verify(mNfcService, never()).commitRouting(anyBoolean());
        ExtendedMockito.verify(
                () ->
                        NfcStatsLog.write(
                                mCodeCaptor.capture(),
                                mArg1Captor.capture(),
                                mArg2Captor.capture(),
                                mArg3Captor.capture()));
        assertThat(mCodeCaptor.getValue()).isEqualTo(NfcStatsLog.NFC_ERROR_OCCURRED);
        assertThat(mArg1Captor.getValue())
                .isEqualTo(NfcStatsLog.NFC_ERROR_OCCURRED__TYPE__AID_OVERFLOW);
        assertThat(mArg2Captor.getValue()).isEqualTo(0);
        assertThat(mArg3Captor.getValue()).isEqualTo(0);
        assertThat(mManager.mDefaultRoute).isEqualTo(OFFHOST_ROUTE_ESE[1]);
        assertThat(mManager.mRouteForAid.size()).isEqualTo(3);
        assertThat(mManager.mPowerForAid.size()).isEqualTo(3);
        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(3);
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is unmodified (DEFAULT_ROUTE).
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are non-null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_ONLY
     *  (4) mDefaultIsoDepRoute is equal to OVERRIDE_ISODEP_ROUTE (so that the default route is not
     *  registered)
     *  (5) NCI Version 2 is used.
     *
     *  Ultimately, the routing table is not updated and no other action is taken.
     */
    @Test
    public void testConfigureRoutingTestCase3_DoNothing() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(false);
        when(mRoutingOptionManager.getDefaultOffHostRoute()).thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getDefaultRoute()).thenReturn(DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(OFFHOST_ROUTE_UICC);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(OFFHOST_ROUTE_ESE);
        when(mRoutingOptionManager.getAidMatchingSupport()).thenReturn(AID_MATCHING_EXACT_ONLY);
        when(mRoutingOptionManager.getDefaultIsoDepRoute()).thenReturn(OVERRIDE_ISODEP_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(OFFHOST_ROUTE_ESE[1] & 0xFF);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_1_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);
        mManager = new AidRoutingManager();
        mManager.mRouteForAid.put("first*", 0);
        mManager.mRouteForAid.put("second#", 0);
        mManager.mRouteForAid.put("third", 0);
        // Create a HashMap with only one AidEntry
        HashMap<String, AidEntry> aidMap = new HashMap<>();
        AidEntry aidEntry = mManager.new AidEntry();
        aidEntry.isOnHost = false;
        aidEntry.offHostSE = "eSE2";
        aidEntry.power = 1;
        aidEntry.aidInfo = 2;
        aidMap.put("firstAidEntry*", aidEntry);

        int result =
                mManager.configureRouting(
                        aidMap, /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);

        ExtendedMockito.verify(
                () -> NfcStatsLog.write(anyInt(), anyInt(), anyInt(), anyInt()), times(0));
        assertThat(mManager.mDefaultRoute).isEqualTo(DEFAULT_ROUTE);
        assertThat(mManager.mRouteForAid.size()).isEqualTo(1);
        assertThat(mManager.mPowerForAid.size()).isEqualTo(1);
        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(1);
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is unmodified (DEFAULT_ROUTE).
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are non-null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_ONLY
     *  (4) mDefaultIsoDepRoute is equal to OVERRIDE_ISODEP_ROUTE (so that the default route is not
     *  registered)
     *  (5) NCI Version 2 is used.
     *
     *  This case is identical to Test Case 3, with the exception of the value of the force
     *  variable, which causes the cache to be committed.
     */
    @Test
    public void testConfigureRoutingTestCase4_CommitsCache() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(false);
        when(mRoutingOptionManager.getDefaultOffHostRoute()).thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getDefaultRoute()).thenReturn(DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(OFFHOST_ROUTE_UICC);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(OFFHOST_ROUTE_ESE);
        when(mRoutingOptionManager.getAidMatchingSupport()).thenReturn(AID_MATCHING_EXACT_ONLY);
        when(mRoutingOptionManager.getDefaultIsoDepRoute()).thenReturn(OVERRIDE_ISODEP_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(OFFHOST_ROUTE_ESE[1] & 0xFF);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_1_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);
        mManager = new AidRoutingManager();
        mManager.mRouteForAid.put("first*", 0);
        mManager.mRouteForAid.put("second#", 0);
        mManager.mRouteForAid.put("third", 0);
        // Create a HashMap with only one AidEntry
        HashMap<String, AidEntry> aidMap = new HashMap<>();
        AidEntry aidEntry = mManager.new AidEntry();
        aidEntry.isOnHost = false;
        aidEntry.offHostSE = "eSE2";
        aidEntry.power = 1;
        aidEntry.aidInfo = 2;
        aidMap.put("firstAidEntry*", aidEntry);

        int result =
                mManager.configureRouting(
                        aidMap, /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService).commitRouting(anyBoolean());
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is overridden to the value OVERRIDE_DEFAULT_ROUTE.
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_EXACT_OR_PREFIX
     *  (4) mDefaultIsoDepRoute is equal to ROUTE_HOST (so that the default route is registered)
     *  (5) NCI Version 2 is used.
     *
     *  Ultimately, the contents of aidMap should be committed.
     */
    @Test
    public void testConfigureRoutingTestCase5_CommitsCache() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(true);
        when(mRoutingOptionManager.getOverrideDefaultRoute()).thenReturn(OVERRIDE_DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultOffHostRoute())
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(null);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(null);
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_PREFIX);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_2_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);
        mManager = new AidRoutingManager();
        mManager.mRouteForAid.put("first*", 0);
        mManager.mRouteForAid.put("second#", 0);
        mManager.mRouteForAid.put("third", 0);

        int result =
                mManager.configureRouting(
                        getAidMap(), /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService, times(3))
                .routeAids(
                        mRoutedAidsCaptor.capture(),
                        mRouteCaptor.capture(),
                        mAidTypeCaptor.capture(),
                        mPowerCaptor.capture());
        assertThat(mRoutedAidsCaptor.getAllValues().get(0)).isEqualTo("");
        assertThat(mRoutedAidsCaptor.getAllValues().get(1)).isEqualTo("fourthAidEntry");
        assertThat(mRoutedAidsCaptor.getAllValues().get(2)).isEqualTo("firstAidEntry");
        assertThat(mRouteCaptor.getAllValues().get(0)).isEqualTo(OVERRIDE_DEFAULT_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(1)).isEqualTo(DEFAULT_OFFHOST_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(2)).isEqualTo(DEFAULT_OFFHOST_ROUTE);
        assertThat(mAidTypeCaptor.getAllValues().get(0))
                .isEqualTo(RegisteredAidCache.AID_ROUTE_QUAL_PREFIX);
        assertThat(mAidTypeCaptor.getAllValues().get(1)).isEqualTo(FOURTH_AID_ENTRY_AID_INFO);
        assertThat(mAidTypeCaptor.getAllValues().get(2)).isEqualTo(FIRST_AID_ENTRY_AID_INFO);
        assertThat(mPowerCaptor.getAllValues().get(0))
                .isEqualTo(RegisteredAidCache.POWER_STATE_ALL);
        assertThat(mPowerCaptor.getAllValues().get(1)).isEqualTo(FOURTH_AID_ENTRY_POWER);
        assertThat(mPowerCaptor.getAllValues().get(2)).isEqualTo(FIRST_AID_ENTRY_POWER);
        verify(mNfcService).commitRouting(anyBoolean());
        assertThat(mManager.mDefaultRoute).isEqualTo(OVERRIDE_DEFAULT_ROUTE);
        assertThat(mManager.mRouteForAid.size()).isEqualTo(3);
        assertThat(mManager.mPowerForAid.size()).isEqualTo(3);
        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(2);
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is overridden to the value OVERRIDE_DEFAULT_ROUTE.
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_EXACT_OR_SUBSET_OR_PREFIX
     *  (4) mDefaultIsoDepRoute is equal to ROUTE_HOST (so that the default route is registered)
     *  (5) NCI Version 2 is used.
     *
     *  Ultimately, the contents of aidMap should be committed.
     */
    @Test
    public void testConfigureRoutingTestCase6_CommitsCache() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(true);
        when(mRoutingOptionManager.getOverrideDefaultRoute()).thenReturn(OVERRIDE_DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultOffHostRoute())
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(null);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(null);
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_SUBSET_OR_PREFIX);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_2_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);
        mManager = new AidRoutingManager();
        mManager.mRouteForAid.put("first*", 0);
        mManager.mRouteForAid.put("second#", 0);
        mManager.mRouteForAid.put("third", 0);

        int result =
                mManager.configureRouting(
                        getAidMap(), /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService, times(4))
                .routeAids(
                        mRoutedAidsCaptor.capture(),
                        mRouteCaptor.capture(),
                        mAidTypeCaptor.capture(),
                        mPowerCaptor.capture());
        assertThat(mRoutedAidsCaptor.getAllValues().get(0)).isEqualTo("");
        assertThat(mRoutedAidsCaptor.getAllValues().get(1)).isEqualTo("secondAidEntry");
        assertThat(mRoutedAidsCaptor.getAllValues().get(2)).isEqualTo("fourthAidEntry");
        assertThat(mRoutedAidsCaptor.getAllValues().get(3)).isEqualTo("firstAidEntry");
        assertThat(mRouteCaptor.getAllValues().get(0)).isEqualTo(OVERRIDE_DEFAULT_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(1)).isEqualTo(DEFAULT_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(2)).isEqualTo(DEFAULT_OFFHOST_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(3)).isEqualTo(DEFAULT_OFFHOST_ROUTE);
        assertThat(mAidTypeCaptor.getAllValues().get(0))
                .isEqualTo(RegisteredAidCache.AID_ROUTE_QUAL_PREFIX);
        assertThat(mAidTypeCaptor.getAllValues().get(1)).isEqualTo(SECOND_AID_ENTRY_AID_INFO);
        assertThat(mAidTypeCaptor.getAllValues().get(2)).isEqualTo(FOURTH_AID_ENTRY_AID_INFO);
        assertThat(mAidTypeCaptor.getAllValues().get(3)).isEqualTo(FIRST_AID_ENTRY_AID_INFO);
        assertThat(mPowerCaptor.getAllValues().get(0))
                .isEqualTo(RegisteredAidCache.POWER_STATE_ALL);
        assertThat(mPowerCaptor.getAllValues().get(1)).isEqualTo(SECOND_AID_ENTRY_POWER);
        assertThat(mPowerCaptor.getAllValues().get(2)).isEqualTo(FOURTH_AID_ENTRY_POWER);
        assertThat(mPowerCaptor.getAllValues().get(3)).isEqualTo(FIRST_AID_ENTRY_POWER);
        verify(mNfcService).commitRouting(anyBoolean());
        assertThat(mManager.mDefaultRoute).isEqualTo(OVERRIDE_DEFAULT_ROUTE);
        assertThat(mManager.mRouteForAid.size()).isEqualTo(3);
        assertThat(mManager.mPowerForAid.size()).isEqualTo(3);
        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(2);
    }

    /**
     * Tests the case wherein:
     *  (1) The default route (mDefaultRoute) is unmodified (DEFAULT_ROUTE).
     *  (2) Both mOffHostRouteUicc and mOffHostRouteEse are null.
     *  (3) mAidMatchingSupport is equal to AID_MATCHING_PREFIX_ONLY
     *  (4) mDefaultIsoDepRoute is equal to ROUTE_HOST (so that the default route is registered)
     *  (5) NCI Version 1 is used.
     *
     *  Ultimately, due to the value of mAidRoutingTableSize, the contents of the cache are
     *  committed.
     */
    @Test
    public void testConfigureRoutingTestCase7_CommitsCache() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(false);
        when(mRoutingOptionManager.getDefaultOffHostRoute()).thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getDefaultRoute()).thenReturn(DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOffHostRouteUicc()).thenReturn(null);
        when(mRoutingOptionManager.getOffHostRouteEse()).thenReturn(null);
        when(mRoutingOptionManager.getAidMatchingSupport()).thenReturn(AID_MATCHING_PREFIX_ONLY);
        when(mRoutingOptionManager.getDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_1_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(100);
        mManager = new AidRoutingManager();

        int result =
                mManager.configureRouting(
                        getAidMap(), /* force= */ false, /* isOverrideOrRecover= */ false);

        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService, never()).unrouteAids(anyString());
        verify(mNfcService, times(2))
                .routeAids(
                        mRoutedAidsCaptor.capture(),
                        mRouteCaptor.capture(),
                        mAidTypeCaptor.capture(),
                        mPowerCaptor.capture());
        assertThat(mRoutedAidsCaptor.getAllValues().get(0)).isEqualTo("fourthAidEntry");
        assertThat(mRoutedAidsCaptor.getAllValues().get(1)).isEqualTo("firstAidEntry");
        assertThat(mRouteCaptor.getAllValues().get(0)).isEqualTo(DEFAULT_OFFHOST_ROUTE);
        assertThat(mRouteCaptor.getAllValues().get(1)).isEqualTo(DEFAULT_OFFHOST_ROUTE);
        assertThat(mAidTypeCaptor.getAllValues().get(0)).isEqualTo(FOURTH_AID_ENTRY_AID_INFO);
        assertThat(mAidTypeCaptor.getAllValues().get(1)).isEqualTo(FIRST_AID_ENTRY_AID_INFO);
        assertThat(mPowerCaptor.getAllValues().get(0)).isEqualTo(FOURTH_AID_ENTRY_POWER);
        assertThat(mPowerCaptor.getAllValues().get(1)).isEqualTo(FIRST_AID_ENTRY_POWER);
        verify(mNfcService).commitRouting(anyBoolean());
        assertThat(mManager.mDefaultRoute).isEqualTo(DEFAULT_ROUTE);
        assertThat(mManager.mRouteForAid.size()).isEqualTo(3);
        assertThat(mManager.mPowerForAid.size()).isEqualTo(3);
        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(2);
    }

    @Test
    public void testOnNfccRoutingTableCleared() {
        mManager = new AidRoutingManager();
        mManager.mAidRoutingTable.put(0, new HashSet<String>());
        mManager.mRouteForAid.put("", 0);
        mManager.mPowerForAid.put("", 0);

        mManager.onNfccRoutingTableCleared();

        assertThat(mManager.mAidRoutingTable.size()).isEqualTo(0);
        assertThat(mManager.mRouteForAid.isEmpty()).isTrue();
        assertThat(mManager.mPowerForAid.isEmpty()).isTrue();
    }

    @Test
    public void testDump() {
        mManager = new AidRoutingManager();
        HashSet<String> routingTableSet = new HashSet<>();
        routingTableSet.add("");
        mManager.mAidRoutingTable.put(0, routingTableSet);

        mManager.dump(/* fd= */ null, mPw, /* args= */ null);

        verify(mPw, times(4)).println(anyString());
    }

    @Test
    public void testConfigureRouting_SecureNfcStateChanged_ForcesCommit() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(true);
        when(mRoutingOptionManager.getOverrideDefaultRoute()).thenReturn(OVERRIDE_DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultOffHostRoute())
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_PREFIX);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_2_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);

        mManager = new AidRoutingManager();
        HashMap<String, AidEntry> aidMap = getAidMap();

        // First call to establish routing state
        int result =
                mManager.configureRouting(
                        aidMap, /* force= */ true, /* isOverrideOrRecover= */ false);
        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService).commitRouting(anyBoolean());

        // Reset mock
        clearInvocations(mNfcService);

        // Mock Secure NFC state changed
        when(mNfcService.getAndClearSecureNfcStateChange()).thenReturn(true);

        // Second call with force = false, but Secure NFC state changed should force it
        int result2 =
                mManager.configureRouting(
                        aidMap, /* force= */ false, /* isOverrideOrRecover= */ false);
        assertThat(result2).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService).commitRouting(anyBoolean());
    }

    @Test
    public void testConfigureRouting_SecureNfcStateNotChanged_SkipsCommit() {
        when(mRoutingOptionManager.isRoutingTableOverrided()).thenReturn(true);
        when(mRoutingOptionManager.getOverrideDefaultRoute()).thenReturn(OVERRIDE_DEFAULT_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultOffHostRoute())
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getOverrideDefaultIsoDepRoute()).thenReturn(ROUTE_HOST);
        when(mRoutingOptionManager.getAidMatchingSupport())
                .thenReturn(AID_MATCHING_EXACT_OR_PREFIX);
        when(mRoutingOptionManager.getRouteForSecureElement("eSE2"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mRoutingOptionManager.getRouteForSecureElement("SIM1"))
                .thenReturn(DEFAULT_OFFHOST_ROUTE);
        when(mNfcService.getNciVersion()).thenReturn(NfcService.NCI_VERSION_2_0);
        when(mNfcService.getAidRoutingTableSize()).thenReturn(0);

        mManager = new AidRoutingManager();
        HashMap<String, AidEntry> aidMap = getAidMap();

        // First call to establish routing state
        int result =
                mManager.configureRouting(
                        aidMap, /* force= */ true, /* isOverrideOrRecover= */ false);
        assertThat(result).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService).commitRouting(anyBoolean());

        // Reset mock
        clearInvocations(mNfcService);

        // Mock Secure NFC state NOT changed
        when(mNfcService.getAndClearSecureNfcStateChange()).thenReturn(false);

        // Second call with force = false, and Secure NFC state NOT changed should skip it
        int result2 =
                mManager.configureRouting(
                        aidMap, /* force= */ false, /* isOverrideOrRecover= */ false);
        assertThat(result2).isEqualTo(CONFIGURE_ROUTING_SUCCESS);
        verify(mNfcService, never()).commitRouting(anyBoolean());
    }

    private HashMap<String, AidEntry> getAidMap() {
        HashMap<String, AidEntry> aidMap = new HashMap<>();
        AidEntry firstAidEntry = mManager.new AidEntry();
        firstAidEntry.isOnHost = false;
        firstAidEntry.offHostSE = "eSE2";
        firstAidEntry.power = FIRST_AID_ENTRY_POWER;
        firstAidEntry.aidInfo = FIRST_AID_ENTRY_AID_INFO;
        aidMap.put("firstAidEntry*", firstAidEntry);

        AidEntry secondAidEntry = mManager.new AidEntry();
        secondAidEntry.isOnHost = true;
        secondAidEntry.power = SECOND_AID_ENTRY_POWER;
        secondAidEntry.aidInfo = SECOND_AID_ENTRY_AID_INFO;
        aidMap.put("secondAidEntry#", secondAidEntry);

        AidEntry thirdAidEntry = mManager.new AidEntry();
        thirdAidEntry.isOnHost = false;
        thirdAidEntry.offHostSE = "invalid SE";
        thirdAidEntry.power = THIRD_AID_ENTRY_POWER;
        thirdAidEntry.aidInfo = THIRD_AID_ENTRY_AID_INFO;
        aidMap.put("thirdAidEntry", thirdAidEntry);

        AidEntry fourthAidEntry = mManager.new AidEntry();
        fourthAidEntry.isOnHost = false;
        fourthAidEntry.offHostSE = "SIM1";
        fourthAidEntry.power = FOURTH_AID_ENTRY_POWER;
        fourthAidEntry.aidInfo = FOURTH_AID_ENTRY_AID_INFO;
        aidMap.put("fourthAidEntry", fourthAidEntry);

        return aidMap;
    }
}
