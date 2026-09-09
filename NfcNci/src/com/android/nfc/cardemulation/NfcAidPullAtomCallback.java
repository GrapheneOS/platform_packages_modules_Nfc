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

import android.app.StatsManager;
import android.util.StatsEvent;

import com.android.nfc.NfcStatsLog;
import com.android.nfc.cardemulation.RegisteredAidCache.RegisteredAidEntry;

import java.util.List;

/** Callback for pulling NFC registered AID routing table entries for statsd. */
public class NfcAidPullAtomCallback implements StatsManager.StatsPullAtomCallback {
    private final RegisteredAidCache mRegisteredAidCache;

    public NfcAidPullAtomCallback(RegisteredAidCache registeredAidCache) {
        mRegisteredAidCache = registeredAidCache;
    }

    public RegisteredAidCache getRegisteredAidCache() {
        return mRegisteredAidCache;
    }

    @Override
    public int onPullAtom(int atomTag, List<StatsEvent> data) {
        if (atomTag != NfcStatsLog.NFC_REGISTERED_AID_ENTRY) {
            return StatsManager.PULL_SKIP;
        }
        List<RegisteredAidEntry> entries = mRegisteredAidCache.getRegisteredAidEntries();
        for (RegisteredAidEntry entry : entries) {
            StatsEvent event =
                    NfcStatsLog.buildStatsEvent(
                            NfcStatsLog.NFC_REGISTERED_AID_ENTRY,
                            entry.uid,
                            entry.aid,
                            entry.aidFilterType,
                            entry.category,
                            entry.isDynamic);
            data.add(event);
        }
        return StatsManager.PULL_SUCCESS;
    }
}
