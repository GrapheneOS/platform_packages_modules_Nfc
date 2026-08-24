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

package com.android.nfc.cardemulation;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.when;

import android.app.StatsManager;
import android.util.StatsEvent;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.android.dx.mockito.inline.extended.ExtendedMockito;
import com.android.nfc.NfcStatsLog;
import com.android.nfc.cardemulation.RegisteredAidCache.RegisteredAidEntry;

import com.android.nfc.cardemulation.util.StatsdUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.MockitoSession;

import java.util.ArrayList;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class NfcAidPullAtomCallbackTest {

    @Mock private RegisteredAidCache mRegisteredAidCache;

    private AutoCloseable mMockSession;
    private NfcAidPullAtomCallback mCallback;

    @Before
    public void setUp() {
        mMockSession = MockitoAnnotations.openMocks(this);
        mCallback = new NfcAidPullAtomCallback(mRegisteredAidCache);
    }

    @After
    public void tearDown() throws Exception {
        if (mMockSession != null) {
            mMockSession.close();
        }
    }

    @Test
    public void testOnPullAtom_returnsSuccessAndFormatsAtoms() {
        MockitoSession session =
                ExtendedMockito.mockitoSession().spyStatic(NfcStatsLog.class).startMocking();
        try {
            List<RegisteredAidEntry> entries = new ArrayList<>();
            entries.add(
                    new RegisteredAidEntry(
                            10001,
                            "A0000000041010",
                            StatsdUtils.AID_FILTER_TYPE_EXACT,
                            StatsdUtils.AID_CATEGORY_PAYMENT,
                            true));
            entries.add(
                    new RegisteredAidEntry(
                            10002,
                            "F001020304*",
                            StatsdUtils.AID_FILTER_TYPE_PREFIX,
                            StatsdUtils.AID_CATEGORY_OTHER,
                            false));
            when(mRegisteredAidCache.getRegisteredAidEntries()).thenReturn(entries);

            List<StatsEvent> data = new ArrayList<>();
            int result = mCallback.onPullAtom(NfcStatsLog.NFC_REGISTERED_AID_ENTRY, data);

            assertEquals(StatsManager.PULL_SUCCESS, result);
            assertEquals(2, data.size());
            ExtendedMockito.verify(
                    () ->
                            NfcStatsLog.buildStatsEvent(
                                    NfcStatsLog.NFC_REGISTERED_AID_ENTRY,
                                    10001,
                                    "A0000000041010",
                                    StatsdUtils.AID_FILTER_TYPE_EXACT,
                                    StatsdUtils.AID_CATEGORY_PAYMENT,
                                    true));
            ExtendedMockito.verify(
                    () ->
                            NfcStatsLog.buildStatsEvent(
                                    NfcStatsLog.NFC_REGISTERED_AID_ENTRY,
                                    10002,
                                    "F001020304*",
                                    StatsdUtils.AID_FILTER_TYPE_PREFIX,
                                    StatsdUtils.AID_CATEGORY_OTHER,
                                    false));
        } finally {
            session.finishMocking();
        }
    }

    @Test
    public void testOnPullAtom_emptyCache_returnsSuccessWithNoAtoms() {
        when(mRegisteredAidCache.getRegisteredAidEntries()).thenReturn(new ArrayList<>());

        List<StatsEvent> data = new ArrayList<>();
        int result = mCallback.onPullAtom(NfcStatsLog.NFC_REGISTERED_AID_ENTRY, data);

        assertEquals(StatsManager.PULL_SUCCESS, result);
        assertEquals(0, data.size());
    }

    @Test
    public void testOnPullAtom_skipsUnrecognizedAtomTag() {
        List<StatsEvent> data = new ArrayList<>();
        int result = mCallback.onPullAtom(-1, data);

        assertEquals(StatsManager.PULL_SKIP, result);
        assertEquals(0, data.size());
    }
}
