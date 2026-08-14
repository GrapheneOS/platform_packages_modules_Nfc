//
// Copyright (C) 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.
//

#include <gtest/gtest.h>

#include "NfcVendorExtn.h"

class NfcVendorExtnTest : public ::testing::Test {
 protected:
  void SetUp() override { mVendorExtn = NfcVendorExtn::getInstance(); }

  void TearDown() override {
    if (mVendorExtn != nullptr) {
      mVendorExtn->finalize();
    }
  }

  NfcVendorExtn* mVendorExtn;
};

TEST_F(NfcVendorExtnTest, GetInstance) {
  EXPECT_NE(mVendorExtn, nullptr);
  EXPECT_EQ(mVendorExtn, NfcVendorExtn::getInstance());
}

TEST_F(NfcVendorExtnTest, GetVendorExtnCb) {
  ASSERT_NE(mVendorExtn, nullptr);
  VendorExtnCb* cb = mVendorExtn->getVendorExtnCb();
  EXPECT_NE(cb, nullptr);
}

TEST_F(NfcVendorExtnTest, ProcessCmdWithoutLib) {
  ASSERT_NE(mVendorExtn, nullptr);
  uint8_t data[] = {0x20, 0x00, 0x01, 0x00};
  // When vendor extension library is not loaded, processCmd should return false
  bool handled = mVendorExtn->processCmd(sizeof(data), data);
  EXPECT_FALSE(handled);
}

TEST_F(NfcVendorExtnTest, ProcessRspNtfWithoutLib) {
  ASSERT_NE(mVendorExtn, nullptr);
  uint8_t data[] = {0x40, 0x00, 0x02, 0x00, 0x00};
  // When vendor extension library is not loaded, processRspNtf should return
  // false
  bool handled = mVendorExtn->processRspNtf(sizeof(data), data);
  EXPECT_FALSE(handled);
}

TEST_F(NfcVendorExtnTest, ProcessEventWithoutLib) {
  ASSERT_NE(mVendorExtn, nullptr);
  // When vendor extension library is not loaded, processEvent should return
  // false
  bool handled = mVendorExtn->processEvent(0x01, HAL_NFC_STATUS_OK);
  EXPECT_FALSE(handled);
}

TEST_F(NfcVendorExtnTest, Finalize) {
  ASSERT_NE(mVendorExtn, nullptr);
  bool res = mVendorExtn->finalize();
  EXPECT_TRUE(res);
}
