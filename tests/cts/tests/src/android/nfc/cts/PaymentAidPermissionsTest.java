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

package android.nfc.cts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.nfc.NfcAdapter;
import android.platform.test.annotations.AppModeFull;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.platform.test.flag.junit.CheckFlagsRule;
import android.platform.test.flag.junit.DeviceFlagsValueProvider;

import androidx.test.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

/** CTS tests for NFC Payment AID Access Control Permissions. */
@RunWith(AndroidJUnit4.class)
@AppModeFull(reason = "Instant apps cannot read all packages' permissions")
public class PaymentAidPermissionsTest {
    private static final String PERMISSION_PAYMENT_AID_CE = "android.permission.NFC_PAYMENT_AID_CE";
    private static final String PERMISSION_PAYMENT_AID_READER =
            "android.permission.NFC_PAYMENT_AID_READER";

    private static final String PPSE_AID = "325041592E5359532E4444463031";
    private static final String VISA_AID = "A0000000031010";
    private static final String MASTERCARD_AID = "A0000000041010";

    @Rule
    public final CheckFlagsRule mCheckFlagsRule = DeviceFlagsValueProvider.createCheckFlagsRule();

    private Context mContext;
    private NfcAdapter mAdapter;

    private boolean supportsHardware() {
        PackageManager pm = mContext.getPackageManager();
        return pm.hasSystemFeature(PackageManager.FEATURE_NFC)
                || pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)
                || pm.hasSystemFeature(PackageManager.FEATURE_NFC_OFF_HOST_CARD_EMULATION_UICC)
                || pm.hasSystemFeature(PackageManager.FEATURE_NFC_OFF_HOST_CARD_EMULATION_ESE);
    }

    @Before
    public void setUp() {
        mContext = InstrumentationRegistry.getTargetContext();
        mAdapter = NfcAdapter.getDefaultAdapter(mContext);
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testPaymentAidCePermissionDeclared() throws Exception {
        PackageManager pm = mContext.getPackageManager();
        PermissionInfo info = pm.getPermissionInfo(PERMISSION_PAYMENT_AID_CE, 0);
        assertNotNull(info);
        assertEquals(PermissionInfo.PROTECTION_NORMAL, info.getProtection());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testPaymentAidReaderPermissionDeclared() throws Exception {
        PackageManager pm = mContext.getPackageManager();
        PermissionInfo info = pm.getPermissionInfo(PERMISSION_PAYMENT_AID_READER, 0);
        assertNotNull(info);
        assertEquals(PermissionInfo.PROTECTION_NORMAL, info.getProtection());
    }

    @Test
    @RequiresFlagsEnabled(com.android.nfc.module.flags.Flags.FLAG_NFC_PAYMENT_AID_PERMISSIONS)
    public void testGetAidsForPaymentPermission() {
        assumeTrue(supportsHardware());
        assertNotNull(mAdapter);

        List<String> paymentAids = mAdapter.getAidsForPaymentPermission();
        assertNotNull(paymentAids);
        assertTrue("Payment AID list should not be empty", !paymentAids.isEmpty());
        assertTrue("Payment AID list should contain PPSE AID", paymentAids.contains(PPSE_AID));
        assertTrue("Payment AID list should contain Visa AID", paymentAids.contains(VISA_AID));
        assertTrue(
                "Payment AID list should contain Mastercard AID",
                paymentAids.contains(MASTERCARD_AID));
    }
}
