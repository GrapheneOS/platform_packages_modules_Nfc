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

import android.content.Intent;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.IsoDep;
import android.os.Parcelable;
import android.util.Log;

import com.android.nfc.utils.CommandApdu;
import com.android.nfc.utils.HceUtils;

import java.io.IOException;
import java.util.Arrays;

public class SimpleReaderActivity extends BaseReaderActivity implements NfcAdapter.ReaderCallback {

    private static final String TAG = "SimpleReaderActivity";
    private static final String EXTRA_NFC_TECH = "nfc_tech";

    private CommandApdu[] mApdus;
    private String[] mResponses;

    public static final String EXTRA_APDUS = "apdus";
    public static final String EXTRA_RESPONSES = "responses";

    @Override
    protected void onResume() {
        super.onResume();
        Intent intent = getIntent();

        mAdapter.enableReaderMode(
                this,
                this,
                NfcAdapter.FLAG_READER_NFC_A
                        | NfcAdapter.FLAG_READER_NFC_B
                        | NfcAdapter.FLAG_READER_NFC_F
                        | NfcAdapter.FLAG_READER_NFC_V
                        | NfcAdapter.FLAG_READER_NFC_BARCODE
                        | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null);

        Parcelable[] apdus = intent.getParcelableArrayExtra(EXTRA_APDUS);
        if (apdus != null) {
            mApdus = new CommandApdu[apdus.length];
            for (int i = 0; i < apdus.length; i++) {
                mApdus[i] = (CommandApdu) apdus[i];
            }
        } else {
            mApdus = null;
        }

        mResponses = intent.getStringArrayExtra(EXTRA_RESPONSES);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mAdapter != null) {
            mAdapter.disableReaderMode(this);
        }
        Log.d(TAG, "onPause");
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        Log.d(TAG, "onTagDiscovered: " + tag);
        if (mApdus == null || mResponses == null) {
            Log.d(TAG, "No APDUs to send.");
            return;
        }

        final StringBuilder sb = new StringBuilder();
        IsoDep isoDep = IsoDep.get(tag);
        if (isoDep == null) {
            return;
        }

        boolean success = false;
        int retries = 5;
        while (retries > 0 && !success) {
            sb.setLength(0);
            success = true;
            long startTime = System.currentTimeMillis();
            try {
                isoDep.connect();
                isoDep.setTimeout(5000);
                int count = 0;

                for (CommandApdu apdu : mApdus) {
                    sb.append("Request APDU:\n");
                    sb.append(apdu.getApdu()).append("\n\n");
                    long apduStartTime = System.currentTimeMillis();
                    byte[] response = isoDep.transceive(HceUtils.hexStringToBytes(apdu.getApdu()));
                    long apduEndTime = System.currentTimeMillis();
                    sb.append("Response APDU (in ")
                            .append(apduEndTime - apduStartTime)
                            .append(" ms):\n");
                    sb.append(HceUtils.getHexBytes(null, response));

                    sb.append("\n\n\n");
                    boolean wildCard = "*".equals(mResponses[count]);
                    byte[] expectedResponse = HceUtils.hexStringToBytes(mResponses[count]);
                    Log.d(TAG, HceUtils.getHexBytes("APDU response: ", response));
                    if (!wildCard && !Arrays.equals(response, expectedResponse)) {
                        Log.d(
                                TAG,
                                "Unexpected APDU response: "
                                        + HceUtils.getHexBytes("", response)
                                        + " expected: "
                                        + mResponses[count]);
                        success = false;
                        break;
                    }
                    count++;
                }
                if (success) {
                    sb.insert(
                            0,
                            "Total APDU exchange time: "
                                    + (System.currentTimeMillis() - startTime)
                                    + " ms.\n\n");
                    Log.d(TAG, sb.toString());
                    Intent intent = new Intent(BaseReaderActivity.ACTION_TEST_PASSED);
                    // If it's an NDEF exchange, extract URL
                    if (mResponses.length > 0
                            && mResponses[mResponses.length - 1].startsWith("D101")) {
                        byte[] lastResponse =
                                HceUtils.hexStringToBytes(mResponses[mResponses.length - 1]);
                        if (lastResponse.length > 5) {
                            String url =
                                    new String(
                                            java.util.Arrays.copyOfRange(
                                                    lastResponse, 5, lastResponse.length - 2));
                            // Add prefix based on protocol code (0x04 for https://)
                            if (lastResponse[4] == 0x04) {
                                url = "https://" + url;
                            } else if (lastResponse[4] == 0x03) {
                                url = "http://" + url;
                            }
                            intent.putExtra("url", url);
                        }
                    }
                    sendBroadcast(intent);
                }
            } catch (IOException e) {
                Log.e(TAG, "Error while reading: " + e.getMessage());
                success = false;
            } finally {
                try {
                    isoDep.close();
                } catch (IOException e) {
                }
            }
            if (!success) {
                retries--;
                if (retries > 0) {
                    Log.d(TAG, "Retrying APDU sequence... (" + retries + " left)");
                    try {
                        android.os.SystemClock.sleep(2000);
                    } catch (Exception e) {
                    }
                }
            }
        }

        if (!success) {
            sb.insert(0, "FAIL after retries.\n\n");
            Log.w(TAG, sb.toString());
        }
    }
}
