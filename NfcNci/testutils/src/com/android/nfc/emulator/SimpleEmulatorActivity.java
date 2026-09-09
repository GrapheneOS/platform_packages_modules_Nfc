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

import android.content.ComponentName;
import android.os.Bundle;

import java.util.List;

public class SimpleEmulatorActivity extends BaseEmulatorActivity {
    protected static final String TAG = "SimpleEmulatorActivity";

    public static final String EXTRA_SERVICES = "EXTRA_SERVICES";
    public static final String EXTRA_IS_PAYMENT_ACTIVITY = "EXTRA_IS_PAYMENT_ACTIVITY";
    public static final String EXTRA_PREFERRED_SERVICE = "EXTRA_PREFERRED_SERVICE";
    public static final String EXTRA_EXPECTED_SERVICE = "EXTRA_EXPECTED_SERVICE";
    public static final String EXTRA_SHOULD_DISABLE_SERVICES_ON_DESTROY =
            "EXTRA_SHOULD_DISABLE_SERVICES_ON_DESTROY";

    private ComponentName mPreferredService = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        List<ComponentName> components =
                getIntent().getExtras().getParcelableArrayList(EXTRA_SERVICES, ComponentName.class);
        if (components != null) {
            setupServices(components.toArray(new ComponentName[0]));
        }

        if (getIntent().getBooleanExtra(EXTRA_IS_PAYMENT_ACTIVITY, false)) {
            makeDefaultWalletRoleHolder();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        mPreferredService =
                getIntent().getExtras().getParcelable(EXTRA_PREFERRED_SERVICE, ComponentName.class);
        if (mPreferredService != null) {
            mCardEmulation.setPreferredService(this, mPreferredService);
            waitForPreferredService();
        }
        mShouldDisableServicesOnDestroy =
                getIntent().getBooleanExtra(EXTRA_SHOULD_DISABLE_SERVICES_ON_DESTROY, true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mPreferredService != null) {
            mCardEmulation.unsetPreferredService(this);
        }
    }

    @Override
    protected void onApduSequenceComplete(ComponentName component, long duration) {
        ComponentName expectedComponent =
                getIntent().getParcelableExtra(EXTRA_EXPECTED_SERVICE, ComponentName.class);
        if (component.equals(expectedComponent)) {
            setTestPassed();
        }
    }

    @Override
    public ComponentName getPreferredServiceComponent() {
        return mPreferredService;
    }
}
