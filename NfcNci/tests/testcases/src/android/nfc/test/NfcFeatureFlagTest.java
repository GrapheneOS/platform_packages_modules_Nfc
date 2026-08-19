/*
 * Copyright (C) 2022 The Android Open Source Project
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
package android.nfc.test;

import static android.content.pm.PackageManager.MATCH_ALL;

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.PackageInfoFlags;
import android.content.res.Resources;
import android.nfc.NfcAdapter;
import android.os.SystemProperties;
import android.text.TextUtils;

import androidx.test.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.android.internal.util.ArrayUtils;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class NfcFeatureFlagTest {

    private static final String TAG = NfcFeatureFlagTest.class.getSimpleName();
    private Context mContext;
    private NfcAdapter mNfcAdapter;
    private boolean mNfcSupported;
    private boolean mNfcReaderModeSupported;

    @Before
    public void setUp() {
        mContext = InstrumentationRegistry.getTargetContext();
        PackageManager pm = mContext.getPackageManager();

        mNfcSupported = pm.hasSystemFeature(PackageManager.FEATURE_NFC_ANY);
        if (!mNfcSupported) return;
        mNfcReaderModeSupported = pm.hasSystemFeature(PackageManager.FEATURE_NFC);

        mNfcAdapter = NfcAdapter.getDefaultAdapter(mContext);
        Assert.assertNotNull(mNfcAdapter);
    }

    @After
    public void tearDown() throws Exception {}

    private String getNfcApkPkgName() throws Exception {
        // Check if "com.google.android.nfc" or "com.android.nfc" is installed on the device.
        return mContext
                .getPackageManager()
                .getInstalledPackages(PackageInfoFlags.of(MATCH_ALL))
                .stream()
                .filter(p -> p.packageName.equals("com.google.android.nfc"))
                .findFirst()
                .map(p -> p.packageName)
                .orElse("com.android.nfc");
    }

    private boolean getNfcResourceBooleanByName(String name) throws Exception {
        Resources resources =
                mContext.getPackageManager().getResourcesForApplication(getNfcApkPkgName());
        int arrayId = resources.getIdentifier(name, "bool", getNfcApkPkgName());
        if (arrayId == 0) {
            throw new Resources.NotFoundException(
                    "Resource array '" + name + "' not found in package " + getNfcApkPkgName());
        }
        return resources.getBoolean(arrayId);
    }

    private String[] getNfcResourceStringArrayByName(String name) throws Exception {
        Resources resources =
                mContext.getPackageManager().getResourcesForApplication(getNfcApkPkgName());
        int arrayId = resources.getIdentifier(name, "array", getNfcApkPkgName());
        if (arrayId == 0) {
            throw new Resources.NotFoundException(
                    "Resource array '" + name + "' not found in package " + getNfcApkPkgName());
        }
        return resources.getStringArray(arrayId);
    }

    @Test
    public void testIsSecureNfcSupported() throws Exception {
        if (!mNfcSupported) return;
        boolean allSupport = getNfcResourceBooleanByName("enable_secure_nfc_support");
        if (allSupport) {
            assertTrue(mNfcAdapter.isSecureNfcSupported());
            return;
        }
        String[] skuList = getNfcResourceStringArrayByName("config_skuSupportsSecureNfc");
        String sku = SystemProperties.get("ro.boot.hardware.sku");
        if (TextUtils.isEmpty(sku) || !ArrayUtils.contains(skuList, sku)) {
            assertFalse(mNfcAdapter.isSecureNfcSupported());
        } else {
            assertTrue(mNfcAdapter.isSecureNfcSupported());
        }
    }

    @Test
    public void testIsControllerAlwaysOnSupported() throws Exception {
        if (!mNfcSupported) return;
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .adoptShellPermissionIdentity();
        assertThat(getNfcResourceBooleanByName("nfcc_always_on_allowed"))
                .isEqualTo(mNfcAdapter.isControllerAlwaysOnSupported());
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .dropShellPermissionIdentity();
    }

    @Test
    public void testIsTagIntentAppPreferenceSupported() throws Exception {
        if (!mNfcSupported) return;
        if (mNfcReaderModeSupported) {
            assertThat(getNfcResourceBooleanByName("tag_intent_app_pref_supported"))
                    .isEqualTo(mNfcAdapter.isTagIntentAppPreferenceSupported());
        } else {
            assertFalse(mNfcAdapter.isTagIntentAppPreferenceSupported());
        }
    }
}
