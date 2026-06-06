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
package com.android.nfc.reader;


import android.app.Instrumentation;
import android.content.Intent;
import android.nfc.NfcAdapter;

import androidx.test.platform.app.InstrumentationRegistry;

import com.android.nfc.service.NdefService;
import com.android.nfc.service.PaymentService1;
import com.android.nfc.service.TransportService1;
import com.android.nfc.utils.CommandApdu;
import com.android.nfc.utils.HceUtils;
import com.android.nfc.utils.NfcSnippet;

import com.google.android.mobly.snippet.rpc.AsyncRpc;
import com.google.android.mobly.snippet.rpc.Rpc;

public class NfcReaderDeviceSnippet extends NfcSnippet {
    protected static final String TAG = "NfcSnippet";

    private NfcAdapter.ReaderCallback mGestureExchangeCallback;

    /** Opens NFC reader for single non-payment test */
    @Rpc(description = "Open simple reader activity for single non-payment test")
    public void startSingleNonPaymentReaderActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildReaderIntentWithApduSequence(
                        instrumentation,
                        HceUtils.COMMAND_APDUS_BY_SERVICE.get(TransportService1.class.getName()),
                        HceUtils.RESPONSE_APDUS_BY_SERVICE.get(TransportService1.class.getName()));
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens simple reader activity for NDEF test */
    @Rpc(description = "Open simple reader activity for NDEF test")
    public void startNdefReaderActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildReaderIntentWithApduSequence(
                        instrumentation,
                        HceUtils.COMMAND_APDUS_BY_SERVICE.get(NdefService.class.getName()),
                        HceUtils.RESPONSE_APDUS_BY_SERVICE.get(NdefService.class.getName()));
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens simple reader activity for NDEF conflict test */
    @Rpc(description = "Open simple reader activity for NDEF conflict test")
    public void startNdefConflictReaderActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildReaderIntentWithApduSequence(
                        instrumentation,
                        new CommandApdu[] {
                            HceUtils.COMMAND_APDUS_BY_SERVICE.get(NdefService.class.getName())[0]
                        },
                        new String[] {"6A82"});
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open simple reader activity for polling loop annotation test */
    @Rpc(description = "Open simple reader activity for polling loop annotation test")
    public void startPollingLoopAnnotationReaderActivity() throws InterruptedException {
        startPollingLoopAnnotationReaderActivityWithAid(null);
    }

    /** Open simple reader activity for polling loop annotation test with AID */
    @Rpc(description = "Open simple reader activity for polling loop annotation test with AID")
    public void startPollingLoopAnnotationReaderActivityWithAid(String aid)
            throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                instrumentation.getTargetContext(),
                PollingLoopAnnotationReaderActivity.class.getName());
        if (aid != null) {
            intent.putExtra(PollingLoopAnnotationReaderActivity.EXTRA_AID, aid);
        }
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }
    /** Open simple reader activity for single payment test */
    @Rpc(description = "Open simple reader activity for single payment test")
    public void startSinglePaymentReaderActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildReaderIntentWithApduSequence(
                        instrumentation,
                        HceUtils.COMMAND_APDUS_BY_SERVICE.get(PaymentService1.class.getName()),
                        HceUtils.RESPONSE_APDUS_BY_SERVICE.get(PaymentService1.class.getName()));
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Registers receiver for Test Pass event */
    @AsyncRpc(description = "Waits for Test Pass event")
    public void asyncWaitForTestPass(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, BaseReaderActivity.ACTION_TEST_PASSED);
    }

    /** Opens reader activity for gesture exchange test */
    @Rpc(description = "Open reader activity for gesture exchange test")
    public void startGestureExchangeReaderActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildReaderIntentWithApduSequence(
                        instrumentation,
                        new CommandApdu[] {
                                HceUtils.buildSelectApduWithLeBytes(
                                        HceUtils.GESTURE_EXCHANGE_AID, true)
                        },
                        new String[] {"9000"});
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Closes reader activity between tests */
    @Rpc(description = "Close activity if one was opened.")
    public void closeActivity() {
        BaseReaderActivity activity = BaseReaderActivity.getInstance();
        if (activity != null) {
            activity.finish();
            try {
                com.android.compatibility.common.util.CommonTestUtils.waitUntil(
                        "Activity didn't finish in 5 seconds",
                        5,
                        () -> activity.isDestroyed()
                );
            } catch (InterruptedException | AssertionError e) {
            }
        }
    }

    /** Gets the URL received by the NDEF URL reader activity. */
    @Rpc(description = "Gets the URL received by the NDEF URL reader activity.")
    public String getReceivedUrl() {
        return NdefUrlReaderActivity.getReceivedUrl();
    }

    /** Checks if reader mode annotation is supported. */
    @Rpc(description = "Checks if reader mode annotation is supported.")
    public boolean isReaderModeAnnotationSupported() {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        return adapter.isReaderModeAnnotationSupported();
    }

    /** Gets the gesture exchange AID. */
    @Rpc(description = "Gets the gesture exchange AID.")
    public String getGestureExchangeAid() {
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .adoptShellPermissionIdentity();
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        String aid = adapter.getGestureExchangeAid();
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .dropShellPermissionIdentity();
        return aid;
    }

    /** Registers gesture exchange callback and sends Test Passed broadcast on trigger. */
    @Rpc(description = "Registers Gesture Exchange callback")
    public void registerGestureExchangeCallback() {
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .adoptShellPermissionIdentity();
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        mGestureExchangeCallback = tag -> {
            Intent intent = new Intent(BaseReaderActivity.ACTION_TEST_PASSED);
            mContext.sendBroadcast(intent);
        };
        adapter.registerGestureExchangeReaderCallback(
                mContext.getMainExecutor(), mGestureExchangeCallback);
    }

    /** Unregisters gesture exchange callback. */
    @Rpc(description = "Unregisters Gesture Exchange callback")
    public void unregisterGestureExchangeCallback() {
        if (mGestureExchangeCallback != null) {
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
            adapter.unregisterGestureExchangeReaderCallback(mGestureExchangeCallback);
            InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .dropShellPermissionIdentity();
            mGestureExchangeCallback = null;
        }
    }

    /** Opens reader activity for NDEF ACTION_VIEW test */
    @Rpc(description = "Open reader activity for NDEF ACTION_VIEW test")
    public void startNdefActionViewReaderActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                instrumentation.getTargetContext(), NdefUrlReaderActivity.class.getName());
        mContext.startActivity(intent);
        BaseReaderActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    private Intent buildReaderIntentWithApduSequence(
            Instrumentation instrumentation, CommandApdu[] commandApdus, String[] responseApdus) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                instrumentation.getTargetContext(), SimpleReaderActivity.class.getName());
        intent.putExtra(SimpleReaderActivity.EXTRA_APDUS, commandApdus);
        intent.putExtra(SimpleReaderActivity.EXTRA_RESPONSES, responseApdus);
        return intent;
    }
}
