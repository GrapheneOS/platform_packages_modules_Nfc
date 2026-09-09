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

import android.app.Activity;
import android.content.Intent;
import android.nfc.NfcAdapter;
import android.os.Bundle;

public class BaseReaderActivity extends Activity {

    // Intent action that's sent after the test condition is met.
    protected static final String ACTION_TEST_PASSED = "com.android.nfc.reader.ACTION_TEST_PASSED";

    private static BaseReaderActivity sInstance;
    private static java.util.concurrent.CountDownLatch sResumedLatch =
            new java.util.concurrent.CountDownLatch(1);

    public static BaseReaderActivity getInstance() {
        return sInstance;
    }

    /** Waits for the activity to resume. */
    public static boolean waitResumed(long timeout, java.util.concurrent.TimeUnit unit)
            throws InterruptedException {
        return sResumedLatch.await(timeout, unit);
    }

    /** Call this in child classes when test condition is met */
    protected void setTestPassed() {
        Intent intent = new Intent(ACTION_TEST_PASSED);
        sendBroadcast(intent);
    }

    /** NfcAdapter instance */
    protected NfcAdapter mAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow()
                .addFlags(
                        android.view.WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                                | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                                | android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.base_reader);
        sInstance = this;
        mAdapter = NfcAdapter.getDefaultAdapter(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sResumedLatch.countDown();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (sInstance == this) {
            sInstance = null;
        }
        sResumedLatch = new java.util.concurrent.CountDownLatch(1);
    }
}
