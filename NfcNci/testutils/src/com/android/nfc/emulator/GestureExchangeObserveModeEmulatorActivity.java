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
package com.android.nfc.emulator;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.nfc.cardemulation.PollingFrame;
import android.os.Bundle;

import com.android.nfc.service.GestureExchangeService;
import com.android.nfc.service.PollingLoopService;

import java.util.HexFormat;
import java.util.List;

public class GestureExchangeObserveModeEmulatorActivity extends BaseEmulatorActivity {
    private static final String TAG = "GestureExchangeObserveMode";
    public static final String NFC_CUSTOM_FRAME_KEY = "NFC_CUSTOM_FRAME";
    public static final String AUTO_TRANSACT_KEY = "AUTO_TRANSACT";
    public static final String SEEN_CORRECT_POLLING_LOOP_ACTION =
            PACKAGE_NAME + ".SEEN_CORRECT_POLLING_LOOP_ACTION";

    private String mCustomFrame = null;
    private boolean mAutoTransact = false;
    private boolean mSentBroadcast = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupServices(GestureExchangeService.COMPONENT, PollingLoopService.COMPONENT);
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(PollingLoopService.POLLING_FRAME_ACTION);
        registerReceiver(mPollingLoopReceiver, filter, RECEIVER_EXPORTED);

        mCustomFrame = getIntent().getStringExtra(NFC_CUSTOM_FRAME_KEY);
        mAutoTransact = getIntent().getBooleanExtra(AUTO_TRANSACT_KEY, false);
        mSentBroadcast = false;

        mCardEmulation.setPreferredService(this, GestureExchangeService.COMPONENT);
        waitForPreferredService();

        if (mAutoTransact && mCustomFrame != null) {
            mCardEmulation.registerPollingLoopPatternFilterForService(
                    GestureExchangeService.COMPONENT, mCustomFrame, true);
        }

        mCardEmulation.setShouldDefaultToObserveModeForService(
                GestureExchangeService.COMPONENT, true);
        waitForObserveModeEnabled(true);
    }

    @Override
    public void onPause() {
        super.onPause();
        unregisterReceiver(mPollingLoopReceiver);
        if (mAutoTransact && mCustomFrame != null) {
            mCardEmulation.removePollingLoopPatternFilterForService(
                    GestureExchangeService.COMPONENT, mCustomFrame);
        }
        mCardEmulation.unsetPreferredService(this);
    }

    @Override
    protected void onApduSequenceComplete(ComponentName component, long duration) {
        if (component.equals(GestureExchangeService.COMPONENT)) {
            setTestPassed();
        }
    }

    @Override
    public ComponentName getPreferredServiceComponent() {
        return GestureExchangeService.COMPONENT;
    }

    final BroadcastReceiver mPollingLoopReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent.getAction();
                    if (action.equals(PollingLoopService.POLLING_FRAME_ACTION)) {
                        List<PollingFrame> frames =
                                intent.getParcelableArrayListExtra(
                                        PollingLoopService.POLLING_FRAME_EXTRA, PollingFrame.class);
                        for (PollingFrame frame : frames) {
                            if (frame.getType() == PollingFrame.POLLING_LOOP_TYPE_UNKNOWN) {
                                String data = HexFormat.of().formatHex(frame.getData());
                                if (mCustomFrame != null && data.equalsIgnoreCase(mCustomFrame)) {
                                    if (!mSentBroadcast) {
                                        mSentBroadcast = true;
                                        Intent bcast = new Intent(SEEN_CORRECT_POLLING_LOOP_ACTION);
                                        sendBroadcast(bcast);
                                    }
                                }
                            }
                        }
                    }
                }
            };
}
