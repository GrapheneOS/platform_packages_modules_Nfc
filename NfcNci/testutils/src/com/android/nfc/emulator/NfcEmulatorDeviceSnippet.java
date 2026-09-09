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
package com.android.nfc.emulator;

import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.cardemulation.CardEmulation;
import android.nfc.cardemulation.PollingFrame;
import android.os.Build;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiObject;
import androidx.test.uiautomator.UiObjectNotFoundException;
import androidx.test.uiautomator.UiScrollable;
import androidx.test.uiautomator.UiSelector;

import com.android.compatibility.common.util.CommonTestUtils;
import com.android.nfc.service.AccessServiceTurnObserveModeOnProcessApdu;
import com.android.nfc.service.NdefService;
import com.android.nfc.utils.CommandApdu;
import com.android.nfc.utils.HceUtils;
import com.android.nfc.utils.NfcSnippet;

import com.google.android.mobly.snippet.rpc.AsyncRpc;
import com.google.android.mobly.snippet.rpc.Rpc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class NfcEmulatorDeviceSnippet extends NfcSnippet {

    static String sRfOnAction = "com.android.nfc_extras.action.RF_FIELD_ON_DETECTED";

    private static final long TIMEOUT_MS = 10_000L;
    private NfcAdapter.ReaderCallback mGestureExchangeCallback;

    /**
     * Starts emulator activity for simple multidevice tests
     *
     * @param serviceClassNames - service class names to enable
     * @param testPassClassName - class name of service that should handle the APDUs
     * @param isPaymentActivity - whether or not it is a payment activity
     * @param shouldDisableServicesOnDestroy - whether or not to disable services on destroy
     */
    @Rpc(description = "Start simple emulator activity")
    public void startSimpleEmulatorActivity(
            String[] serviceClassNames,
            String testPassClassName,
            boolean isPaymentActivity,
            boolean shouldDisableServicesOnDestroy)
            throws InterruptedException {
        Intent intent =
                buildSimpleEmulatorActivityIntent(
                        serviceClassNames,
                        testPassClassName,
                        testPassClassName,
                        isPaymentActivity,
                        shouldDisableServicesOnDestroy);
        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /**
     * Starts emulator activity for simple multidevice tests
     *
     * @param serviceClassNames - services to enable
     * @param testPassClassName - service that should handle the APDU
     * @param preferredServiceClassName - preferred service to set
     * @param isPaymentActivity - whether or not this is a payment activity
     */
    @Rpc(description = "Start simple emulator activity with preferred service")
    public void startSimpleEmulatorActivityWithPreferredService(
            String[] serviceClassNames,
            String testPassClassName,
            String preferredServiceClassName,
            boolean isPaymentActivity)
            throws InterruptedException {
        Intent intent =
                buildSimpleEmulatorActivityIntent(
                        serviceClassNames,
                        testPassClassName,
                        preferredServiceClassName,
                        isPaymentActivity,
                        true);
        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Starts emulator activity for NDEF test */
    @Rpc(description = "Start emulator activity for NDEF test")
    public void startNdefEmulatorActivity() throws InterruptedException {
        startSimpleEmulatorActivity(
                new String[] {NdefService.class.getName()},
                NdefService.class.getName(),
                false,
                true);
    }

    /** Starts emulator activity for gesture exchange test */
    @Rpc(description = "Start emulator activity for gesture exchange test")
    public void startGestureExchangeEmulatorActivity(String aid) throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                instrumentation.getTargetContext(),
                GestureExchangeEmulatorActivity.class.getName());
        intent.putExtra("com.android.nfc.emulator.AID", aid);
        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Starts emulator activity for gesture exchange observe mode test */
    @Rpc(description = "Start emulator activity for gesture exchange observe mode test")
    public void startGestureExchangeObserveModeEmulatorActivity(
            String customFrame, boolean autoTransact) throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                instrumentation.getTargetContext(),
                GestureExchangeObserveModeEmulatorActivity.class.getName());
        intent.putExtra(
                GestureExchangeObserveModeEmulatorActivity.NFC_CUSTOM_FRAME_KEY, customFrame);
        intent.putExtra(GestureExchangeObserveModeEmulatorActivity.AUTO_TRANSACT_KEY, autoTransact);
        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens emulator activity with Access Service that turns on observe mode. */
    @Rpc(description = "Opens emulator activity with Access Service that turns on observe mode")
    public void startAccessServiceObserveModeEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                mContext,
                AccessServiceTurnObserveModeOnProcessApduEmulatorActivity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens dynamic AID emulator activity */
    @Rpc(description = "Opens dynamic AID emulator activity")
    public void startDynamicAidEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, DynamicAidEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens prefix payment emulator activity */
    @Rpc(description = "Opens prefix payment emulator activity")
    public void startPrefixPaymentEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PrefixPaymentEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens prefix payment emulator 2 activity */
    @Rpc(description = "Opens prefix payment emulator 2 activity")
    public void startPrefixPaymentEmulator2Activity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PrefixPaymentEmulator2Activity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens dual non payment activity */
    @Rpc(description = "Opens dual non-payment prefix emulator activity")
    public void startDualNonPaymentPrefixEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, DualNonPaymentPrefixEmulatorActivity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens off host emulator activity */
    @Rpc(description = "Open off host emulator activity")
    public void startOffHostEmulatorActivity(boolean enableObserveMode)
            throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, OffHostEmulatorActivity.class.getName());
        intent.putExtra(OffHostEmulatorActivity.EXTRA_ENABLE_OBSERVE_MODE, enableObserveMode);

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens screen on only off host emulator activity */
    @Rpc(description = "Open screen-on only off host emulator activity")
    public void startScreenOnOnlyOffHostEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, ScreenOnOnlyOffHostEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens on and off host emulator activity */
    @Rpc(description = "Open on and off host emulator activity")
    public void startOnAndOffHostEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, OnAndOffHostEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens throughput emulator activity */
    @Rpc(description = "Opens throughput emulator activity")
    public void startThroughputEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, ThroughputEmulatorActivity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens polling frame emulator activity */
    @Rpc(description = "Opens polling frame emulator activity")
    public void startPollingFrameEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PollingFrameEmulatorActivity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens large num AIDs emulator activity */
    @Rpc(description = "Opens large num AIDs emulator activity")
    public void startLargeNumAidsEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, LargeNumAidsEmulatorActivity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens screen off emulator activity */
    @Rpc(description = "Opens screen off emulator activity")
    public void startScreenOffPaymentEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, ScreenOffPaymentEmulatorActivity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens conflicting non-payment prefix emulator activity */
    @Rpc(description = "Opens conflicting non-payment prefix emulator activity")
    public void startConflictingNonPaymentPrefixEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, ConflictingNonPaymentPrefixEmulatorActivity.class.getName());
        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens protocol params emulator activity */
    @Rpc(description = "Opens protocol params emulator activity")
    public void startProtocolParamsEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, ProtocolParamsEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Checks if AID prefix registration is supported */
    @Rpc(description = "Checks if AID prefix registration is supported")
    public boolean isAidPrefixRegistrationSupported() {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        if (adapter == null) {
            return false;
        }
        CardEmulation cardEmulation = CardEmulation.getInstance(adapter);
        if (cardEmulation == null) {
            return false;
        }
        return cardEmulation.supportsAidPrefixRegistration();
    }

    /** Returns a list of supported off-host secure elements */
    @Rpc(description = "Returns a list of supported off-host secure elements")
    public List<String> getSupportedOffHostSecureElements() {
        List<String> offHostSE = new ArrayList<>();
        PackageManager pm = mContext.getPackageManager();
        if (pm == null) {
            return offHostSE;
        }
        if (pm.hasSystemFeature(PackageManager.FEATURE_NFC_OFF_HOST_CARD_EMULATION_UICC)) {
            offHostSE.add("SIM");
        }
        if (pm.hasSystemFeature(PackageManager.FEATURE_NFC_OFF_HOST_CARD_EMULATION_ESE)) {
            offHostSE.add("eSE");
        }
        return offHostSE;
    }

    /** Returns if observe mode is supported. */
    @Rpc(description = "Returns if observe mode is supported.")
    public boolean isObserveModeSupported() {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        if (adapter == null) {
            return false;
        }
        return adapter.isObserveModeSupported();
    }

    /** Returns if HCE-F is supported. */
    @Rpc(description = "Returns if HCE-F is supported.")
    public boolean isHceFSupported() {
        PackageManager pm = mContext.getPackageManager();
        return pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION_NFCF);
    }

    /** Returns if exit frame is supported. */
    @Rpc(description = "Returns if exit frame is supported.")
    public boolean isExitFramesSupported() {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        if (adapter == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT_FULL < Build.VERSION_CODES_FULL.BAKLAVA_1) {
            return false;
        }
        return adapter.isExitFramesSupported();
    }

    /** Returns if observe mode is enabled. */
    @Rpc(description = "Returns if observe mode is enabled.")
    public boolean isObserveModeEnabled() {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        return activity != null && activity.isObserveModeEnabled();
    }

    /** Set observe mode. */
    @Rpc(description = "Set observe mode.")
    public boolean setObserveModeEnabled(boolean enable) {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity != null && isObserveModeSupported()) {
            return activity.setObserveModeEnabled(enable);
        }
        return false;
    }

    /** Open polling and off host emulator activity */
    @Rpc(description = "Open polling and off host emulator activity")
    public void startPollingAndOffHostEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PollingAndOffHostEmulatorActivity.class.getName());
        intent.putExtra(PollingLoopEmulatorActivity.NFC_TECH_KEY, NfcAdapter.FLAG_READER_NFC_A);
        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open polling loop annotation emulator activity. */
    @Rpc(description = "Open polling loop annotation emulator activity")
    public void startPollingLoopAnnotationEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PollingLoopAnnotationEmulatorActivity.class.getName());
        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open polling loop emulator activity for Type A. */
    @Rpc(description = "Open polling loop emulator activity for Type A")
    public void startPollingLoopAEmulatorActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildPollingLoopEmulatorIntent(instrumentation, NfcAdapter.FLAG_READER_NFC_A);
        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open polling loop emulator activity for Type B */
    @Rpc(description = "Open polling loop emulator activity for polling loop B test")
    public void startPollingLoopBEmulatorActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildPollingLoopEmulatorIntent(instrumentation, NfcAdapter.FLAG_READER_NFC_B);
        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open polling loop emulator activity for Type A and B */
    @Rpc(description = "Open polling loop emulator activity for polling loop A/B test")
    public void startPollingLoopABEmulatorActivity() throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildPollingLoopEmulatorIntent(
                        instrumentation,
                        NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B);
        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open polling loop emulator activity for Type A and B */
    @Rpc(description = "Open polling loop emulator activity for custom polling frame test")
    public void startCustomPollingFrameEmulatorActivity(String customFrame)
            throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent intent =
                buildPollingLoopEmulatorIntent(
                        instrumentation,
                        NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B);
        intent.putExtra(PollingLoopEmulatorActivity.NFC_CUSTOM_FRAME_KEY, customFrame);
        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Open two polling frame emulator activity for two readers test. */
    @Rpc(description = "Open two polling frame emulator activity for two readers test")
    public void startTwoPollingFrameEmulatorActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, TwoPollingFrameEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens PN532 Activity. */
    @Rpc(description = "Opens PN532 Activity")
    public void startPN532Activity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PN532Activity.class.getName());

        instrumentation.startActivitySync(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens PN532 Activity with TagLoss stress loop enabled. */
    @Rpc(description = "Opens PN532 Activity with TagLoss stress loop enabled")
    public void startPN532ActivityForTagLoss() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, PN532Activity.class.getName());
        intent.putExtra("stress_test_tag_loss", true);

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens the Event Listener Activity. */
    @Rpc(description = "Opens the Event Listener Activity")
    public void startEventListenerActivity() throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, EventListenerEmulatorActivity.class.getName());

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Opens the Exit Frame Activity. */
    @Rpc(description = "Opens the Exit Frame Activity")
    public void startExitFrameActivity(
            String intendedExitFrame, String[] plpfs, boolean waitForTransaction)
            throws InterruptedException {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(mContext, ExitFrameEmulatorActivity.class.getName());
        intent.putExtra(ExitFrameEmulatorActivity.EXIT_FRAME_KEY, intendedExitFrame);
        intent.putStringArrayListExtra(
                ExitFrameEmulatorActivity.REGISTER_PATTERNS_KEY,
                new ArrayList<>(Arrays.asList(plpfs)));
        intent.putExtra(ExitFrameEmulatorActivity.WAIT_FOR_TRANSACTION_KEY, waitForTransaction);

        mContext.startActivity(intent);
        BaseEmulatorActivity.waitResumed(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Registers receiver that waits for RF field broadcast */
    @AsyncRpc(description = "Waits for RF field detected broadcast")
    public void asyncWaitForRfOnBroadcast(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(callbackId, eventName, sRfOnAction);
    }

    /** Registers receiver that waits for RF field broadcast */
    @AsyncRpc(description = "Waits for RF field detected broadcast")
    public void asyncWaitsForTagDiscovered(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, PN532Activity.ACTION_TAG_DISCOVERED);
    }

    /** Registers receiver that waits for TagLostException broadcast from Activity. */
    @AsyncRpc(description = "Waits for TagLostException broadcast")
    public void asyncWaitForTagLostException(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, PN532Activity.ACTION_TAG_LOST_CATCH);
    }

    /**
     * Writes NDEF message to the discovered tag over a background thread and signals python client
     * on success.
     */
    @AsyncRpc(description = "Writes NDEF message to the discovered tag")
    public void asyncWriteNdefMessage(String callbackId, String eventName, String ndefMessageHex) {
        new Thread(
                        () -> {
                            try {
                                BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
                                if (activity == null || !(activity instanceof PN532Activity)) {
                                    Log.e(TAG, "Activity not available or not PN532Activity");
                                    return;
                                }
                                Tag tag = ((PN532Activity) activity).getDiscoveredTag();
                                if (tag == null) {
                                    Log.e(TAG, "No tag discovered to write to");
                                    return;
                                }
                                android.nfc.tech.Ndef ndef = android.nfc.tech.Ndef.get(tag);
                                if (ndef == null) {
                                    Log.e(TAG, "Tag does not support NDEF");
                                    return;
                                }
                                ndef.connect();
                                byte[] msgBytes = HceUtils.hexStringToBytes(ndefMessageHex);
                                android.nfc.NdefMessage ndefMessage =
                                        new android.nfc.NdefMessage(msgBytes);
                                ndef.writeNdefMessage(ndefMessage);
                                ndef.close();

                                Log.d(TAG, "NDEF Write Success");
                                com.google.android.mobly.snippet.event.SnippetEvent event =
                                        new com.google.android.mobly.snippet.event.SnippetEvent(
                                                callbackId, eventName);
                                com.google.android.mobly.snippet.event.EventCache.getInstance()
                                        .postEvent(event);
                            } catch (Exception e) {
                                Log.e(TAG, "Write NDEF failed", e);
                            }
                        })
                .start();
    }

    /** Enable reader mode with given flags. */
    @Rpc(description = "Enable reader mode with given flags")
    public void enableReaderMode(int flags) {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity == null || !(activity instanceof PN532Activity)) {
            return;
        }
        ((PN532Activity) activity).enableReaderMode(flags);
    }

    /** Returns a list of collected polling frames */
    @Rpc(description = "Get polling frames")
    public PollingFrame[] getPollingFrames() {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity == null || !(activity instanceof PollingFrameEmulatorActivity)) {
            Log.e(TAG, "Activity is null.");
            return new PollingFrame[] {};
        }
        Log.e(TAG, "Activity is not null.");
        return ((PollingFrameEmulatorActivity) activity).getPollingFrames();
    }

    /** Registers receiver that waits for OFF polling frame */
    @AsyncRpc(description = "Waits for OFF polling frame")
    public void asyncWaitForPollingFrameOff(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, PollingFrameEmulatorActivity.POLLING_FRAME_OFF_DETECTED);
        Log.i("PollingFrameEmulatorActivity", "register for polling frame off");
    }

    /** Registers receiver for polling loop action */
    @AsyncRpc(description = "Waits for seen correct polling loop")
    public void asyncWaitsForSeenCorrectPollingLoop(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId,
                eventName,
                PollingLoopEmulatorActivity.SEEN_CORRECT_POLLING_LOOP_ACTION);
    }

    /** Registers receiver for Test Pass event */
    @AsyncRpc(description = "Waits for Test Pass event")
    public void asyncWaitForTestPass(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, BaseEmulatorActivity.ACTION_TEST_PASSED);
    }

    /** Registers gesture exchange callback on emulator */
    @Rpc(description = "Registers Gesture Exchange callback on emulator")
    public void registerGestureExchangeCallback() {
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .adoptShellPermissionIdentity();
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(mContext);
        mGestureExchangeCallback =
                tag -> {
                    Intent intent = new Intent(BaseEmulatorActivity.ACTION_TEST_PASSED);
                    mContext.sendBroadcast(intent);
                };
        adapter.registerGestureExchangeReaderCallback(
                mContext.getMainExecutor(), mGestureExchangeCallback);
    }

    /** Unregisters gesture exchange callback on emulator */
    @Rpc(description = "Unregisters Gesture Exchange callback on emulator")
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

    /** Registers receiver for GESTURE_NDEF_CONFLICT broadcast */
    @AsyncRpc(description = "Waits for GESTURE_NDEF_CONFLICT broadcast")
    public void asyncWaitForGestureNdefConflict(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, "android.nfc.action.GESTURE_NDEF_CONFLICT");
    }

    /** Registers receiver for Role Held event */
    @AsyncRpc(description = "Waits for Role Held event")
    public void asyncWaitForRoleHeld(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, BaseEmulatorActivity.ACTION_ROLE_HELD);
    }

    /** Registers receiver for Screen Off event */
    @AsyncRpc(description = "Waits for Screen Off event")
    public void asyncWaitForScreenOff(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(callbackId, eventName, Intent.ACTION_SCREEN_OFF);
    }

    /** Registers receiver for Screen On event */
    @AsyncRpc(description = "Waits for Screen On event")
    public void asyncWaitForScreenOn(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(callbackId, eventName, Intent.ACTION_SCREEN_ON);
    }

    /** Waits for Observe Mode False. */
    @AsyncRpc(description = "Waits for Observe Mode False")
    public void asyncWaitForObserveModeFalse(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId,
                eventName,
                AccessServiceTurnObserveModeOnProcessApdu.OBSERVE_MODE_FALSE);
    }

    /** Waits for off host aid selected event. */
    @AsyncRpc(description = "Waits for off host aid selected event")
    public void asyncWaitForOffHostAidSelected(String callbackId, String eventName) {
        registerSnippetBroadcastReceiver(
                callbackId, eventName, BaseEmulatorActivity.ACTION_OFFHOST_AID_SELECTED);
    }

    /** Sets the listen tech for the active emulator activity */
    @Rpc(description = "Set the listen tech for the emulator")
    public void setListenTech(Integer listenTech) {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity == null) {
            Log.e(TAG, "Activity is null.");
            return;
        }
        activity.setListenTech(listenTech);
    }

    /** Resets the listen tech for the active emulator activity */
    @Rpc(description = "Reset the listen tech for the emulator")
    public void resetListenTech() {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity == null) {
            Log.e(TAG, "Activity is null.");
            return;
        }
        activity.resetListenTech();
    }

    /** Automatically selects TransportService2 from list of services. */
    @Rpc(description = "Automatically selects TransportService2 from list of services.")
    public void selectItem() {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

        String text = instrumentation.getTargetContext().getString(R.string.transportService2);
        Log.d(TAG, text);
        try {
            UiScrollable listView = new UiScrollable(new UiSelector());
            listView.waitForExists(TIMEOUT_MS);
            listView.scrollTextIntoView(text);
            UiObject listViewItem =
                    listView.getChildByText(
                            new UiSelector().className(android.widget.TextView.class.getName()),
                            "" + text + "");
            if (listViewItem.exists()) {
                listViewItem.clickAndWaitForNewWindow();
                Log.d(TAG, text + " ListView item was clicked.");
                // Wait for NFC to update services.
                Thread.currentThread().sleep(1_000);
            } else {
                Log.e(TAG, "UI Object does not exist.");
            }
        } catch (UiObjectNotFoundException | InterruptedException e) {
            Log.e(TAG, "Ui Object not found.", e);
        }
    }

    /** Closes emulator activity */
    @Rpc(description = "Close activity if one was opened.")
    public void closeActivity() {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity != null) {
            activity.finish();
            try {
                CommonTestUtils.waitUntil(
                        "Activity didn't finish in 5 seconds", 5, () -> activity.isDestroyed());
            } catch (InterruptedException | AssertionError e) {
            }
        }
    }

    /** Wait for preferred service to be set */
    @Rpc(description = "Waits for preferred service to be set")
    public void waitForPreferredService() {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity != null) {
            activity.waitForPreferredService();
        }
    }

    /** Wait for preferred service to be set */
    @Rpc(description = "Waits for preferred service to be set")
    public void waitForService(String serviceName) {
        BaseEmulatorActivity activity = BaseEmulatorActivity.getInstance();
        if (activity != null) {
            activity.waitForService(new ComponentName(HceUtils.EMULATOR_PACKAGE_NAME, serviceName));
        }
    }

    /** Gets command apdus. */
    @Rpc(description = "Gets command apdus")
    public String[] getCommandApdus(String serviceClassName) {
        CommandApdu[] commandApdus = HceUtils.COMMAND_APDUS_BY_SERVICE.get(serviceClassName);
        return Arrays.stream(commandApdus)
                .map(commandApdu -> new String(commandApdu.getApdu()))
                .toArray(String[]::new);
    }

    /** Gets response apdus. */
    @Rpc(description = "Gets response apdus")
    public String[] getResponseApdus(String serviceClassName) {
        return HceUtils.RESPONSE_APDUS_BY_SERVICE.get(serviceClassName);
    }

    /** Resets the wallet role holder before tests. */
    @Rpc(description = "Resets the wallet role holder before tests")
    public void resetWalletRoleHolder() {
        HceUtils.setDefaultWalletRoleHolder(mContext, null);
    }

    /** Builds intent to launch polling loop emulators */
    private Intent buildPollingLoopEmulatorIntent(Instrumentation instrumentation, int nfcTech) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                instrumentation.getTargetContext(), PollingLoopEmulatorActivity.class.getName());
        intent.putExtra(PollingLoopEmulatorActivity.NFC_TECH_KEY, nfcTech);
        return intent;
    }

    /** Builds intent to launch simple emulator activity */
    private Intent buildSimpleEmulatorActivityIntent(
            String[] serviceClassNames,
            String expectedServiceClassName,
            String preferredServiceClassName,
            boolean isPaymentActivity,
            boolean shouldDisableServicesOnDestroy) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.setClassName(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                SimpleEmulatorActivity.class.getName());

        if (serviceClassNames != null && serviceClassNames.length > 0) {
            List<ComponentName> services =
                    Arrays.stream(serviceClassNames)
                            .map(cls -> new ComponentName(HceUtils.EMULATOR_PACKAGE_NAME, cls))
                            .toList();
            intent.putExtra(SimpleEmulatorActivity.EXTRA_SERVICES, new ArrayList<>(services));
        }

        if (expectedServiceClassName != null) {
            intent.putExtra(
                    SimpleEmulatorActivity.EXTRA_EXPECTED_SERVICE,
                    new ComponentName(HceUtils.EMULATOR_PACKAGE_NAME, expectedServiceClassName));
        }

        if (preferredServiceClassName != null) {
            intent.putExtra(
                    SimpleEmulatorActivity.EXTRA_PREFERRED_SERVICE,
                    new ComponentName(HceUtils.EMULATOR_PACKAGE_NAME, preferredServiceClassName));
        }

        intent.putExtra(SimpleEmulatorActivity.EXTRA_IS_PAYMENT_ACTIVITY, isPaymentActivity);
        intent.putExtra(
                SimpleEmulatorActivity.EXTRA_SHOULD_DISABLE_SERVICES_ON_DESTROY,
                shouldDisableServicesOnDestroy);
        return intent;
    }
}
