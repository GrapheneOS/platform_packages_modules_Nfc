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

#include <gmock/gmock.h>
#include <gtest/gtest.h>

#include "gki.h"
#include "nfc_api.h"
#include "nfc_int.h"
#include "rw_api.h"
#include "rw_int.h"

extern tNFC_CB nfc_cb;
extern tRW_CB rw_cb;

extern void gki_buffer_init(void);

class MockRwCallback {
 public:
  MOCK_METHOD(void, handler, (tRW_EVENT event, tRW_DATA* p_data));
};

static MockRwCallback* g_mock_cb = nullptr;

static void test_rw_cback(tRW_EVENT event, tRW_DATA* p_data) {
  if (g_mock_cb) {
    g_mock_cb->handler(event, p_data);
  }
}

class RwT5tTest : public ::testing::Test {
 protected:
  void SetUp() override {
    gki_buffer_init();
    g_mock_cb = &mock_cb_;
    memset(&rw_cb, 0, sizeof(tRW_CB));
    rw_cb.p_cback = test_rw_cback;
    memset(&nfc_cb, 0, sizeof(tNFC_CB));
  }

  void TearDown() override { g_mock_cb = nullptr; }

  MockRwCallback mock_cb_;
};

TEST_F(RwT5tTest, DetectNDef_UnderflowPrevention) {
  tRW_I93_CB* p_i93 = &rw_cb.tcb.i93;
  p_i93->state = RW_I93_STATE_DETECT_NDEF;
  p_i93->sub_state = RW_I93_SUBSTATE_WAIT_CC;
  p_i93->block_size = 16;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 17;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  // Response: flags (0x00), 8-byte CC with MLEN=0, then NDEF TLV (0x03, 0x00)
  // cc[0..3] = 0xE1, 0x40, 0x00, 0x00
  // cc[4..7] = 0x00, 0x00, 0x00, 0x00
  // bytes 8..9 = 0x03, 0x00 (NDEF TLV at start offset 8)
  // This produces t5t_area_last_offset = 7 and ndef_tlv_start_offset = 8.
  uint8_t test_data[] = {0x00, 0xE1, 0x40, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                         0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
  memcpy(p, test_data, sizeof(test_data));

  EXPECT_CALL(mock_cb_, handler(::testing::_, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        EXPECT_EQ(event, RW_I93_NDEF_DETECT_EVT);
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  rw_t5t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT5tTest, DetectNDef_UnderflowPrevention_ReadOnly) {
  tRW_I93_CB* p_i93 = &rw_cb.tcb.i93;
  p_i93->state = RW_I93_STATE_DETECT_NDEF;
  p_i93->sub_state = RW_I93_SUBSTATE_SEARCH_NDEF_TLV;
  p_i93->block_size = 16;
  p_i93->intl_flags |= RW_I93_FLAG_READ_ONLY;
  p_i93->t5t_area_last_offset = 7;
  p_i93->rw_offset = 8;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 3;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  // Response: flags (0x00), NDEF TLV (0x03, 0x00) at start offset 8
  uint8_t test_data[] = {0x00, 0x03, 0x00};
  memcpy(p, test_data, sizeof(test_data));

  EXPECT_CALL(mock_cb_, handler(::testing::_, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        EXPECT_EQ(event, RW_I93_NDEF_DETECT_EVT);
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  rw_t5t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT5tTest, DetectNDef_WaitCcExt_LengthUnderflow) {
  tRW_I93_CB* p_i93 = &rw_cb.tcb.i93;
  p_i93->state = RW_I93_STATE_DETECT_NDEF;
  p_i93->sub_state = RW_I93_SUBSTATE_WAIT_CC_EXT;
  p_i93->block_size = 4;

  uint16_t buf_size = sizeof(NFC_HDR) + 10;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  // Response has flags byte + only 2 bytes payload (< RW_I93_CC_SIZE of 4)
  p_resp->len = 3;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  uint8_t test_data[] = {0x00, 0x01, 0x02};
  memcpy(p, test_data, sizeof(test_data));

  EXPECT_CALL(mock_cb_, handler(::testing::_, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        EXPECT_EQ(event, RW_I93_NDEF_DETECT_EVT);
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  rw_t5t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}
