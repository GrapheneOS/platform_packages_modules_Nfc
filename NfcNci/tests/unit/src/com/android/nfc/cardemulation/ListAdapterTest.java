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

package com.android.nfc.cardemulation;

import static com.google.common.truth.Truth.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.nfc.cardemulation.ApduServiceInfo;
import android.view.LayoutInflater;
import android.view.View;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.android.nfc.cardemulation.AppChooserActivity.ListAdapter;
import com.android.nfc.cardemulation.AppChooserActivity.ViewHolder;
import com.android.nfc.tests.unit.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;

@RunWith(AndroidJUnit4.class)
public class ListAdapterTest {

    private Context mContext;
    private Context mMockContext;
    private View mViewInput;
    @Mock private ApduServiceInfo mMockService;
    @Mock private LayoutInflater mMockInflater;

    @Before
    public void setUp() {
        MockitoAnnotations.initMocks(this);
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();

        // Set up mocks for onView()
        mViewInput =
                spy(
                        LayoutInflater.from(mContext)
                                .inflate(R.layout.activity_layout_test, null, false));
        ViewHolder viewHolder = new ViewHolder(mViewInput);
        viewHolder.text = mViewInput.findViewById(R.id.applabel);
        viewHolder.icon = mViewInput.findViewById(R.id.appicon);
        viewHolder.banner = mViewInput.findViewById(R.id.banner);
        doReturn(viewHolder).when(mViewInput).getTag();
        when(mMockInflater.inflate(anyInt(), any(), anyBoolean())).thenReturn(mViewInput);

        // Set up mockService
        when(mMockService.getDescription()).thenReturn("");
        when(mMockService.loadIcon(any(PackageManager.class))).thenReturn(null);
        when(mMockService.loadBanner(any(PackageManager.class))).thenReturn(null);
        when(mMockService.getUid()).thenReturn(0);

        mMockContext =
                new ContextWrapper(mContext) {
                    @Override
                    public Object getSystemService(String name) {
                        return mMockInflater;
                    }
                };
    }

    @Test
    public void testListAdapterConstructor() throws Throwable {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            ListAdapter adapter =
                                    new ListAdapter(
                                            mMockContext,
                                            mContext.getPackageManager(),
                                            false,
                                            getMockServiceList());

                            assertThat(adapter.getCount()).isEqualTo(1);
                            assertThat(adapter.getItem(0)).isNotNull();
                        });
    }

    @Test
    public void testListAdapterGetViewWithNullConvertView() throws Throwable {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            ListAdapter adapter =
                                    new ListAdapter(
                                            mMockContext,
                                            mContext.getPackageManager(),
                                            false,
                                            getMockServiceList());
                            View viewResult = adapter.getView(0, null, null);

                            assertThat(viewResult).isEqualTo(mViewInput);
                            ViewHolder viewHolderResult = (ViewHolder) viewResult.getTag();
                            assertThat(viewHolderResult).isNotNull();
                            assertThat(viewHolderResult.icon).isNotNull();
                            assertThat(viewHolderResult.text).isNotNull();
                        });
    }

    @Test
    public void testListAdapterGetViewWithNonNullConvertView() throws Throwable {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            ListAdapter adapter =
                                    new ListAdapter(
                                            mMockContext,
                                            mContext.getPackageManager(),
                                            false,
                                            getMockServiceList());
                            View viewResult = adapter.getView(0, mViewInput, null);

                            assertThat(viewResult).isEqualTo(mViewInput);
                            ViewHolder viewHolderResult = (ViewHolder) viewResult.getTag();
                            assertThat(viewHolderResult).isNotNull();
                            assertThat(viewHolderResult.icon).isNotNull();
                            assertThat(viewHolderResult.text).isNotNull();
                        });
    }

    private ArrayList<ApduServiceInfo> getMockServiceList() {
        ArrayList<ApduServiceInfo> serviceList = new ArrayList<>();
        serviceList.add(mMockService);
        return serviceList;
    }
}
