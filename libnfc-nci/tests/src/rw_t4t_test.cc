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

#include <vector>

#include "debug_nfcsnoop.h"
#include "gki.h"
#include "nfc_api.h"
#include "nfc_int.h"
#include "rw_api.h"
#include "rw_int.h"

// Include the source file to test static functions
#include "rw_t4t.cc"

extern tNFC_CB nfc_cb;
extern tRW_CB rw_cb;

extern void gki_buffer_init(void);

static void dummy_hal_write(uint16_t data_len, uint8_t* p_data) {
  (void)data_len;
  (void)p_data;
}

static tHAL_NFC_ENTRY s_dummy_hal_entry = {
    .initialize = nullptr,
    .terminate = nullptr,
    .open = nullptr,
    .close = nullptr,
    .core_initialized = nullptr,
    .write = dummy_hal_write,
    .prediscover = nullptr,
    .control_granted = nullptr,
    .power_cycle = nullptr,
    .get_max_ee = nullptr,
};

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

class RwT4tTest : public ::testing::Test {
 protected:
  void SetUp() override {
    gki_buffer_init();
    debug_nfcsnoop_init();
    g_mock_cb = &mock_cb_;
    memset(&rw_cb, 0, sizeof(tRW_CB));
    rw_cb.p_cback = test_rw_cback;
    memset(&nfc_cb, 0, sizeof(tNFC_CB));
    nfc_cb.p_hal = &s_dummy_hal_entry;
    nfc_cb.nfc_state = NFC_STATE_OPEN;
    nfc_cb.conn_id[NFC_RF_CONN_ID] = 1;
    nfc_cb.conn_cb[0].conn_id = NFC_RF_CONN_ID;
    nfc_cb.conn_cb[0].id = NFC_RF_CONN_ID;
    nfc_cb.conn_cb[0].buff_size = 255;
    nfc_cb.conn_cb[0].num_buff = 100;

    nfc_cb.conn_id[3] = 2;
    nfc_cb.conn_cb[1].conn_id = 3;
    nfc_cb.conn_cb[1].id = 3;
    nfc_cb.conn_cb[1].buff_size = 255;
    nfc_cb.conn_cb[1].num_buff = 100;

    appl_dta_mode_flag = 0;
    t4tNfceeAidBuf.clear();
    nfa_t4tnfcee_cb = {};
  }

  void TearDown() override {
    if (rw_cb.tcb.t4t.p_retry_cmd) {
      GKI_freebuf(rw_cb.tcb.t4t.p_retry_cmd);
      rw_cb.tcb.t4t.p_retry_cmd = nullptr;
    }
    for (int i = 0; i < NCI_MAX_CONN_CBS; i++) {
      while (nfc_cb.conn_cb[i].tx_q.p_first) {
        GKI_freebuf(GKI_dequeue(&nfc_cb.conn_cb[i].tx_q));
      }
    }
    g_mock_cb = nullptr;
  }

  void SetupValidCcFile(tRW_T4T_CB* p_t4t, uint8_t version) {
    p_t4t->cc_file.cclen = T4T_CC_FILE_MIN_LEN;
    p_t4t->cc_file.version = version;
    p_t4t->version = version;  // Our version must support peer version
    p_t4t->cc_file.max_le = 0x000F;
    p_t4t->cc_file.max_lc = 0x0001;
    p_t4t->cc_file.ndef_fc.file_id = 0x1234;
    p_t4t->cc_file.ndef_fc.read_access = T4T_FC_READ_ACCESS;
    p_t4t->cc_file.ndef_fc.write_access = T4T_FC_WRITE_ACCESS;
    p_t4t->cc_file.ndef_fc.nlen_size = T4T_FILE_LENGTH_SIZE;
  }

  NFC_HDR* AllocateRespApdu(const std::vector<uint8_t>& data) {
    uint16_t buf_size =
        sizeof(NFC_HDR) + NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE + data.size();
    NFC_HDR* p_msg = (NFC_HDR*)GKI_getbuf(buf_size);
    if (!p_msg) return nullptr;
    p_msg->offset = 0;
    p_msg->len = data.size();
    if (!data.empty()) {
      memcpy((uint8_t*)(p_msg + 1), data.data(), data.size());
    }
    return p_msg;
  }

  MockRwCallback mock_cb_;
};

// Tests from CL 40400764 (ReadNdef)

// Test Case 1: invalid payload length (1-byte length coding, length matching
// expected but exceeding rw_length)
TEST_F(RwT4tTest, ReadNdef_InvalidPayloadLen_1byte) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;  // Set expected read length to 5

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 14;  // L = 14
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  // Response APDU: [0x53, 0x0A, 10 bytes of data, 0x90, 0x00]
  p[0] = 0x53;
  p[1] = 0x0A;              // length = 10
  memset(p + 2, 0xAA, 10);  // data
  p[12] = 0x90;             // status word 1
  p[13] = 0x00;             // status word 2

  // We expect the error callback to be called with RW_T4T_NDEF_READ_FAIL_EVT
  // and status NFC_STATUS_BAD_RESP
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

// Test Case 2: invalid payload length (2-byte length coding, length matching
// expected but exceeding rw_length)
TEST_F(RwT4tTest, ReadNdef_InvalidPayloadLen_2bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;  // Set expected read length to 5

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len =
      15;  // L = 15 (tag + len_type + len + 10 bytes data + 2 bytes status)
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  // Response APDU: [0x53, 0x81, 0x0A, 10 bytes of data, 0x90, 0x00]
  p[0] = 0x53;
  p[1] = 0x81;              // 2-byte length coding indicator
  p[2] = 0x0A;              // length = 10
  memset(p + 3, 0xAA, 10);  // data
  p[13] = 0x90;             // status word 1
  p[14] = 0x00;             // status word 2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

// Test Case 3: invalid payload length (3-byte length coding, length matching
// expected but exceeding rw_length)
TEST_F(RwT4tTest, ReadNdef_InvalidPayloadLen_3bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;  // Set expected read length to 5
  p_t4t->max_read_size = 255;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 16;  // L = 16 (tag + len_type + len_hi + len_lo + 10 bytes data
                     // + 2 bytes status)
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  // Response APDU: [0x53, 0x82, 0x00, 0x0A, 10 bytes of data, 0x90, 0x00]
  p[0] = 0x53;
  p[1] = 0x82;              // 3-byte length coding indicator
  p[2] = 0x00;              // length hi
  p[3] = 0x0A;              // length lo = 10
  memset(p + 4, 0xAA, 10);  // data
  p[14] = 0x90;             // status word 1
  p[15] = 0x00;             // status word 2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

// Test Case 4: invalid r_apdu_len (3-byte length coding, r_apdu_len exceeding
// max_read_size - 4)
TEST_F(RwT4tTest, ReadNdef_MaxReadSizeExceeded_3bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 100;
  p_t4t->max_read_size = 10;  // Set max_read_size to 10 (max_read_size - 4 = 6)

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 16;  // L = 16
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  // Response APDU: [0x53, 0x82, 0x00, 0x0A, 10 bytes of data, 0x90, 0x00]
  // Expected length is 10, which exceeds max_read_size - 4 (6)
  p[0] = 0x53;
  p[1] = 0x82;
  p[2] = 0x00;
  p[3] = 0x0A;  // length = 10
  memset(p + 4, 0xAA, 10);
  p[14] = 0x90;
  p[15] = 0x00;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_ZeroPayloadLen_1byte) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 4;  // L = 4 (tag 0x53, len 0x00, SW1 0x90, SW2 0x00)
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x00;  // length = 0
  p[2] = 0x90;  // SW1
  p[3] = 0x00;  // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_ZeroPayloadLen_2bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 5;  // L = 5 (tag 0x53, 0x81, len 0x00, SW1 0x90, SW2 0x00)
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x81;
  p[2] = 0x00;  // length = 0
  p[3] = 0x90;  // SW1
  p[4] = 0x00;  // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_ZeroPayloadLen_3bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;
  p_t4t->max_read_size = 255;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 6;  // L = 6 (tag 0x53, 0x82, 0x00, 0x00, SW1 0x90, SW2 0x00)
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x82;
  p[2] = 0x00;
  p[3] = 0x00;  // length = 0
  p[4] = 0x90;  // SW1
  p[5] = 0x00;  // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_DdoLengthMismatch_1byte) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 20;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 14;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x0B;              // Mismatch: says 11 bytes, but only 10 returned
  memset(p + 2, 0xAA, 10);  // data
  p[12] = 0x90;             // status word 1
  p[13] = 0x00;             // status word 2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_DdoLengthMismatch_2bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 20;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 15;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x81;
  p[2] = 0x0B;  // Mismatch: says 11 bytes, but only 10 returned
  memset(p + 3, 0xAA, 10);
  p[13] = 0x90;
  p[14] = 0x00;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_DdoLengthInvalid_2bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 20;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 15;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x81;
  p[2] = 0xFE;  // Invalid: > 0xFD
  memset(p + 3, 0xAA, 10);
  p[13] = 0x90;
  p[14] = 0x00;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_DdoLengthMismatch_3bytes) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 20;
  p_t4t->max_read_size = 255;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 16;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x82;
  p[2] = 0x00;
  p[3] = 0x0B;  // Mismatch: says 11 bytes, but only 10 returned
  memset(p + 4, 0xAA, 10);
  p[14] = 0x90;
  p[15] = 0x00;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_DdoLengthInvalid_UnsupportedByte) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 20;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 15;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x53;
  p[1] = 0x83;  // Unsupported length coding indicator (> 0x82)
  p[2] = 0x0A;
  memset(p + 3, 0xAA, 10);
  p[13] = 0x90;
  p[14] = 0x00;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_InvalidDdoTag) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 20;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = 14;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  p[0] = 0x54;  // Invalid tag (!= 0x53)
  p[1] = 0x0A;
  memset(p + 2, 0xAA, 10);
  p[12] = 0x90;
  p[13] = 0x00;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_read_ndef(p_resp);
}

// Tests from CL 40883541 (ValidateCcFile & DetectNdef max_file_size validation)

TEST_F(RwT4tTest, ValidateCcFile_Version10_Valid_Min) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x10);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x0005;  // Min valid for major <= 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version10_Valid_Max) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x10);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x7FFF;  // Max valid for major <= 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version10_Invalid_TooSmall) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x10);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x0004;  // Too small for major <= 2

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version10_Invalid_TooLarge) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x10);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x8000;  // Too large for major <= 2

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version20_Valid_Min) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x0005;  // Min valid for major <= 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version20_Valid_Max) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x7FFF;  // Max valid for major <= 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version20_Invalid_TooSmall) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x0004;

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version20_Invalid_TooLarge) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x8000;

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version30_Valid_Min) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x30);
  p_t4t->cc_file.ndef_fc.nlen_size =
      T4T_EFILE_LENGTH_SIZE;  // Version 3.0 uses 4 bytes length
  p_t4t->cc_file.ndef_fc.max_file_size = 0x00000007;  // Min valid for major > 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version30_Valid_Max) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x30);
  p_t4t->cc_file.ndef_fc.nlen_size = T4T_EFILE_LENGTH_SIZE;
  p_t4t->cc_file.ndef_fc.max_file_size = 0xFFFFFFFE;  // Max valid for major > 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version30_Invalid_TooSmall) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x30);
  p_t4t->cc_file.ndef_fc.nlen_size = T4T_EFILE_LENGTH_SIZE;
  p_t4t->cc_file.ndef_fc.max_file_size = 0x00000006;  // Too small for major > 2

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version30_Invalid_Reserved) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x30);
  p_t4t->cc_file.ndef_fc.nlen_size = T4T_EFILE_LENGTH_SIZE;
  p_t4t->cc_file.ndef_fc.max_file_size = 0xFFFFFFFF;  // Reserved for major > 2

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version00_Valid) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x00);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x0005;  // Min valid for major <= 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version00_Invalid) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x00);
  p_t4t->cc_file.ndef_fc.max_file_size = 0x0004;  // Too small for major <= 2

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version40_Valid) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x40);
  p_t4t->cc_file.ndef_fc.nlen_size = T4T_EFILE_LENGTH_SIZE;
  p_t4t->cc_file.ndef_fc.max_file_size = 0x00000007;  // Min valid for major > 2

  EXPECT_TRUE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_Version40_Invalid) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x40);
  p_t4t->cc_file.ndef_fc.nlen_size = T4T_EFILE_LENGTH_SIZE;
  p_t4t->cc_file.ndef_fc.max_file_size = 0x00000006;  // Too small for major > 2

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_MaxFileSizeTooSmallForNlen_MajorLE2) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x10);
  p_t4t->cc_file.ndef_fc.max_file_size = 5;  // Valid for version 1.0 (>= 5)
  p_t4t->cc_file.ndef_fc.nlen_size = 6;      // Force nlen_size > max_file_size

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

TEST_F(RwT4tTest, ValidateCcFile_MaxFileSizeTooSmallForNlen_MajorGT2) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x30);
  p_t4t->cc_file.ndef_fc.max_file_size = 7;  // Valid for version 3.0 (>= 7)
  p_t4t->cc_file.ndef_fc.nlen_size = 8;      // Force nlen_size > max_file_size

  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

// Integration tests for CC validation in state machine

TEST_F(RwT4tTest, DetectNdef_Version10_Invalid_MaxFileSize_TooSmall) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CC_FILE;
  p_t4t->cc_file.version = 0x10;
  p_t4t->version = T4T_VERSION_1_0;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = T4T_CC_FILE_MIN_LEN + T4T_RSP_STATUS_WORDS_SIZE;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  UINT16_TO_BE_STREAM(p, 0x000F);  // CCLEN
  UINT8_TO_BE_STREAM(p, 0x10);     // Version
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLe
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLc
  UINT8_TO_BE_STREAM(p, 0x04);     // Type
  UINT8_TO_BE_STREAM(p, 0x06);     // Length
  UINT16_TO_BE_STREAM(p, 0x1234);  // FileID
  UINT16_TO_BE_STREAM(p, 0x0004);  // MaxFileSize (Invalid: too small, < 5)
  UINT8_TO_BE_STREAM(p, 0x00);     // ReadAccess
  UINT8_TO_BE_STREAM(p, 0x00);     // WriteAccess
  UINT8_TO_BE_STREAM(p, 0x90);     // SW1
  UINT8_TO_BE_STREAM(p, 0x00);     // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_detect_ndef(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_Version10_Invalid_MaxFileSize_TooLarge) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CC_FILE;
  p_t4t->cc_file.version = 0x10;
  p_t4t->version = T4T_VERSION_1_0;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = T4T_CC_FILE_MIN_LEN + T4T_RSP_STATUS_WORDS_SIZE;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  UINT16_TO_BE_STREAM(p, 0x000F);  // CCLEN
  UINT8_TO_BE_STREAM(p, 0x10);     // Version
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLe
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLc
  UINT8_TO_BE_STREAM(p, 0x04);     // Type
  UINT8_TO_BE_STREAM(p, 0x06);     // Length
  UINT16_TO_BE_STREAM(p, 0x1234);  // FileID
  UINT16_TO_BE_STREAM(p, 0x8000);  // MaxFileSize (Invalid: too large, > 0x7FFF)
  UINT8_TO_BE_STREAM(p, 0x00);     // ReadAccess
  UINT8_TO_BE_STREAM(p, 0x00);     // WriteAccess
  UINT8_TO_BE_STREAM(p, 0x90);     // SW1
  UINT8_TO_BE_STREAM(p, 0x00);     // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_detect_ndef(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_Version20_Invalid_MaxFileSize_TooSmall) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CC_FILE;
  p_t4t->cc_file.version = 0x20;
  p_t4t->version = T4T_VERSION_2_0;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = T4T_CC_FILE_MIN_LEN + T4T_RSP_STATUS_WORDS_SIZE;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  UINT16_TO_BE_STREAM(p, 0x000F);  // CCLEN
  UINT8_TO_BE_STREAM(p, 0x20);     // Version
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLe
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLc
  UINT8_TO_BE_STREAM(p, 0x04);     // Type
  UINT8_TO_BE_STREAM(p, 0x06);     // Length
  UINT16_TO_BE_STREAM(p, 0x1234);  // FileID
  UINT16_TO_BE_STREAM(p, 0x0004);  // MaxFileSize (Invalid: too small, < 5)
  UINT8_TO_BE_STREAM(p, 0x00);     // ReadAccess
  UINT8_TO_BE_STREAM(p, 0x00);     // WriteAccess
  UINT8_TO_BE_STREAM(p, 0x90);     // SW1
  UINT8_TO_BE_STREAM(p, 0x00);     // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_detect_ndef(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_Version20_Invalid_MaxFileSize_TooLarge) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CC_FILE;
  p_t4t->cc_file.version = 0x20;
  p_t4t->version = T4T_VERSION_2_0;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = T4T_CC_FILE_MIN_LEN + T4T_RSP_STATUS_WORDS_SIZE;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  UINT16_TO_BE_STREAM(p, 0x000F);  // CCLEN
  UINT8_TO_BE_STREAM(p, 0x20);     // Version
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLe
  UINT16_TO_BE_STREAM(p, 0x000F);  // MaxLc
  UINT8_TO_BE_STREAM(p, 0x04);     // Type
  UINT8_TO_BE_STREAM(p, 0x06);     // Length
  UINT16_TO_BE_STREAM(p, 0x1234);  // FileID
  UINT16_TO_BE_STREAM(p, 0x8000);  // MaxFileSize (Invalid: too large, > 0x7FFF)
  UINT8_TO_BE_STREAM(p, 0x00);     // ReadAccess
  UINT8_TO_BE_STREAM(p, 0x00);     // WriteAccess
  UINT8_TO_BE_STREAM(p, 0x90);     // SW1
  UINT8_TO_BE_STREAM(p, 0x00);     // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_detect_ndef(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_Version30_Invalid_MaxFileSize_TooSmall) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_ENDEF_FILE_CTRL_TLV;
  p_t4t->cc_file.version = 0x30;
  p_t4t->version = T4T_VERSION_3_0;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = T4T_ENDEF_FILE_CONTROL_LENGTH + T4T_RSP_STATUS_WORDS_SIZE;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  UINT16_TO_BE_STREAM(p, 0x1234);      // FileID
  UINT32_TO_BE_STREAM(p, 0x00000006);  // MaxFileSize (Invalid: too small, < 7)
  UINT8_TO_BE_STREAM(p, 0x00);         // ReadAccess
  UINT8_TO_BE_STREAM(p, 0x00);         // WriteAccess
  UINT8_TO_BE_STREAM(p, 0x90);         // SW1
  UINT8_TO_BE_STREAM(p, 0x00);         // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_detect_ndef(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_Version30_Invalid_MaxFileSize_Reserved) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_ENDEF_FILE_CTRL_TLV;
  p_t4t->cc_file.version = 0x30;
  p_t4t->version = T4T_VERSION_3_0;

  uint16_t buf_size = sizeof(NFC_HDR) + 20;
  NFC_HDR* p_resp = (NFC_HDR*)GKI_getbuf(buf_size);
  ASSERT_NE(p_resp, nullptr);

  p_resp->len = T4T_ENDEF_FILE_CONTROL_LENGTH + T4T_RSP_STATUS_WORDS_SIZE;
  p_resp->offset = 0;
  uint8_t* p = (uint8_t*)(p_resp + 1);

  UINT16_TO_BE_STREAM(p, 0x1234);      // FileID
  UINT32_TO_BE_STREAM(p, 0xFFFFFFFF);  // MaxFileSize (Invalid: reserved)
  UINT8_TO_BE_STREAM(p, 0x00);         // ReadAccess
  UINT8_TO_BE_STREAM(p, 0x00);         // WriteAccess
  UINT8_TO_BE_STREAM(p, 0x90);         // SW1
  UINT8_TO_BE_STREAM(p, 0x00);         // SW2

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));

  rw_t4t_sm_detect_ndef(p_resp);
}

// ============================================================================
// State and Sub-state Name Helper Tests
// ============================================================================

TEST_F(RwT4tTest, GetStateName_AllStates) {
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_NOT_ACTIVATED), "NOT_ACTIVATED");
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_IDLE), "IDLE");
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_DETECT_NDEF), "NDEF_DETECTION");
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_READ_NDEF), "READ_NDEF");
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_UPDATE_NDEF), "UPDATE_NDEF");
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_PRESENCE_CHECK),
            "PRESENCE_CHECK");
  EXPECT_EQ(rw_t4t_get_state_name(RW_T4T_STATE_SET_READ_ONLY), "SET_READ_ONLY");
  EXPECT_EQ(rw_t4t_get_state_name(0xFF), "???? UNKNOWN STATE");
}

TEST_F(RwT4tTest, GetSubStateName_AllSubStates) {
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_SELECT_APP),
            "WAIT_SELECT_APP");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_SELECT_CC),
            "WAIT_SELECT_CC");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_CC_FILE),
            "WAIT_CC_FILE");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_SELECT_NDEF_FILE),
            "WAIT_SELECT_NDEF_FILE");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_READ_NLEN),
            "WAIT_READ_NLEN");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_READ_RESP),
            "WAIT_READ_RESP");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_UPDATE_RESP),
            "WAIT_UPDATE_RESP");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_UPDATE_NLEN),
            "WAIT_UPDATE_NLEN");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_UPDATE_CC),
            "???? UNKNOWN SUBSTATE");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_GET_HW_VERSION),
            "WAIT_GET_HW_VERSION");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_GET_SW_VERSION),
            "WAIT_GET_SW_VERSION");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_GET_UID),
            "WAIT_GET_UID");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_CREATE_APP),
            "WAIT_CREATE_APP");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_CREATE_CC),
            "WAIT_CREATE_CC");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_CREATE_NDEF),
            "WAIT_CREATE_NDEF");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_WRITE_CC),
            "WAIT_WRITE_CC");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_WRITE_NDEF),
            "WAIT_WRITE_NDEF");
  EXPECT_EQ(rw_t4t_get_sub_state_name(RW_T4T_SUBSTATE_WAIT_ENDEF_FILE_CTRL_TLV),
            "WAIT_ENDEF_FILE_CTRL_TLV");
  EXPECT_EQ(rw_t4t_get_sub_state_name(0xFF), "???? UNKNOWN SUBSTATE");
}

// ============================================================================
// Low-level Command Sending & BER-TLV Tests
// ============================================================================

TEST_F(RwT4tTest, SendToLower_SuccessAndFreeExistingRetryCmd) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->p_retry_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_t4t->p_retry_cmd, nullptr);

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  p_cmd->len = 5;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;
  memset(p, 0xAA, 5);

  EXPECT_TRUE(rw_t4t_send_to_lower(p_cmd));
  EXPECT_NE(p_t4t->p_retry_cmd, nullptr);
  EXPECT_EQ(p_t4t->p_retry_cmd->len, 5);
}

TEST_F(RwT4tTest, SendToLower_NfceeProcessing) {
  nfa_t4tnfcee_cb.t4tnfcee_state = NFA_T4TNFCEE_STATE_CONNECTED;
  nfa_t4tnfcee_cb.connId = 3;

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  p_cmd->len = 4;

  EXPECT_TRUE(rw_t4t_send_to_lower(p_cmd));
}

TEST_F(RwT4tTest, SetBerTlv_1ByteLength) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[100];
  memset(data, 0x11, sizeof(data));
  p_t4t->p_update_data = data;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 50;
  p_t4t->max_update_size = 200;

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_TRUE(rw_t4t_set_ber_tlv(p_cmd, p, 50));
  EXPECT_EQ(p_t4t->rw_offset, 50);
  EXPECT_EQ(p_t4t->rw_length, 0);
}

TEST_F(RwT4tTest, SetBerTlv_2ByteLength_ShortField) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[200];
  memset(data, 0x22, sizeof(data));
  p_t4t->p_update_data = data;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 150;
  p_t4t->max_update_size = 255;

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_TRUE(rw_t4t_set_ber_tlv(p_cmd, p, 150));
}

TEST_F(RwT4tTest, SetBerTlv_2ByteLength_ExtField) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->intl_flags |= RW_T4T_EXT_FIELD_CODING;
  uint8_t data[300];
  memset(data, 0x33, sizeof(data));
  p_t4t->p_update_data = data;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 200;
  p_t4t->max_update_size = 500;

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_TRUE(rw_t4t_set_ber_tlv(p_cmd, p, 200));
}

TEST_F(RwT4tTest, SetBerTlv_3ByteLength_ExtField) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->intl_flags |= RW_T4T_EXT_FIELD_CODING;
  uint8_t data[400];
  memset(data, 0x44, sizeof(data));
  p_t4t->p_update_data = data;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 300;
  p_t4t->max_update_size = 500;

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_TRUE(rw_t4t_set_ber_tlv(p_cmd, p, 300));
}

TEST_F(RwT4tTest, SetBerTlv_ShortField_LengthZero_Realign) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[400];
  memset(data, 0x55, sizeof(data));
  p_t4t->p_update_data = data;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 300;
  p_t4t->max_update_size = 200;

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_TRUE(rw_t4t_set_ber_tlv(p_cmd, p, 300));
}

TEST_F(RwT4tTest, SetBerTlv_HeaderTooLarge_LengthZero_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[400];
  p_t4t->p_update_data = data;
  p_t4t->max_update_size = 5;  // Too small for header (header is 7 bytes)

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_FALSE(rw_t4t_set_ber_tlv(p_cmd, p, 300));
  GKI_freebuf(p_cmd);
}

TEST_F(RwT4tTest, SetBerTlv_HeaderTooLarge_LengthNonZero_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[100];
  p_t4t->p_update_data = data;
  p_t4t->max_update_size = 5;  // Too small for header

  NFC_HDR* p_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_cmd, nullptr);
  p_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_cmd + 1) + p_cmd->offset;

  EXPECT_FALSE(rw_t4t_set_ber_tlv(p_cmd, p, 50));
  GKI_freebuf(p_cmd);
}

// ============================================================================
// Format Short Field Coding Tests
// ============================================================================

TEST_F(RwT4tTest, FormatShortFieldCoding_OldLeLE255) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->p_retry_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_t4t->p_retry_cmd, nullptr);
  p_t4t->p_retry_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  p_t4t->p_retry_cmd->len = T4T_CMD_MAX_EFC_NO_LC_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_t4t->p_retry_cmd + 1) + p_t4t->p_retry_cmd->offset;
  p[0] = 0x00;
  p[1] = T4T_CMD_INS_READ_BINARY;
  p[2] = 0x00;
  p[3] = 0x00;
  p[4] = 0x00;
  p[5] = 0x00;
  p[6] = 0x80;  // Le = 128

  rw_t4t_format_short_field_coding();
  EXPECT_NE(p_t4t->p_retry_cmd, nullptr);
}

TEST_F(RwT4tTest, FormatShortFieldCoding_OldLeGT255) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->p_retry_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_t4t->p_retry_cmd, nullptr);
  p_t4t->p_retry_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  p_t4t->p_retry_cmd->len = T4T_CMD_MAX_EFC_NO_LC_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_t4t->p_retry_cmd + 1) + p_t4t->p_retry_cmd->offset;
  p[0] = 0x00;
  p[1] = T4T_CMD_INS_READ_BINARY;
  p[2] = 0x00;
  p[3] = 0x00;
  p[4] = 0x00;
  p[5] = 0x01;
  p[6] = 0x20;  // Le > 255 -> should set 0xFF

  rw_t4t_format_short_field_coding();
  EXPECT_NE(p_t4t->p_retry_cmd, nullptr);
}

TEST_F(RwT4tTest, FormatShortFieldCoding_NotReadBinary) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->p_retry_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_t4t->p_retry_cmd, nullptr);
  p_t4t->p_retry_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  p_t4t->p_retry_cmd->len = T4T_CMD_MAX_EFC_NO_LC_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_t4t->p_retry_cmd + 1) + p_t4t->p_retry_cmd->offset;
  p[0] = 0x00;
  p[1] = T4T_CMD_INS_SELECT;  // Not read binary

  rw_t4t_format_short_field_coding();
}

// ============================================================================
// DESFire & Format Low-Level Functions
// ============================================================================

TEST_F(RwT4tTest, DesfireCommands_Success) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  EXPECT_TRUE(rw_t4t_get_hw_version());
  EXPECT_TRUE(rw_t4t_get_sw_version());
  EXPECT_TRUE(rw_t4t_get_uid_details());

  p_t4t->card_type = T4T_TYPE_DESFIRE_EV1;
  p_t4t->card_size = 2048;
  EXPECT_TRUE(rw_t4t_create_app());
  EXPECT_TRUE(rw_t4t_select_app());
  EXPECT_TRUE(rw_t4t_create_ccfile());
  EXPECT_TRUE(rw_t4t_create_ndef());
  EXPECT_TRUE(rw_t4t_write_cc());
  EXPECT_TRUE(rw_t4t_write_ndef());

  p_t4t->card_type = 0;  // EV0
  EXPECT_TRUE(rw_t4t_create_app());
  EXPECT_TRUE(rw_t4t_select_app());
  EXPECT_TRUE(rw_t4t_create_ccfile());
  EXPECT_TRUE(rw_t4t_create_ndef());
  EXPECT_TRUE(rw_t4t_write_cc());
  EXPECT_TRUE(rw_t4t_write_ndef());
}

TEST_F(RwT4tTest, UpdateVersionDetails_Variants) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  // Too short (< 9 bytes)
  NFC_HDR* p_resp = AllocateRespApdu({0x00, 0x01, 0x02});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_FALSE(rw_t4t_update_version_details(p_resp));
  GKI_freebuf(p_resp);

  // DESEV0: major = 0, minor = 6
  p_resp =
      AllocateRespApdu({0x04, 0x01, 0x01, 0x00, 0x06, 0x00, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_TRUE(rw_t4t_update_version_details(p_resp));
  EXPECT_EQ(p_t4t->card_size, 0xEDE);
  GKI_freebuf(p_resp);

  // DESEV1: 2K
  p_resp = AllocateRespApdu(
      {0x04, 0x01, 0x01, 0x01, 0x00, T4T_SIZE_IDENTIFIER_2K, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_TRUE(rw_t4t_update_version_details(p_resp));
  EXPECT_EQ(p_t4t->card_type, T4T_TYPE_DESFIRE_EV1);
  EXPECT_EQ(p_t4t->card_size, 2048);
  GKI_freebuf(p_resp);

  // DESEV1: 4K
  p_resp = AllocateRespApdu(
      {0x04, 0x01, 0x01, 0x01, 0x00, T4T_SIZE_IDENTIFIER_4K, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_TRUE(rw_t4t_update_version_details(p_resp));
  EXPECT_EQ(p_t4t->card_size, 4096);
  GKI_freebuf(p_resp);

  // DESEV1: 8K
  p_resp = AllocateRespApdu(
      {0x04, 0x01, 0x01, 0x01, 0x00, T4T_SIZE_IDENTIFIER_8K, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_TRUE(rw_t4t_update_version_details(p_resp));
  EXPECT_EQ(p_t4t->card_size, 7680);
  GKI_freebuf(p_resp);

  // DESEV1: Invalid size
  p_resp =
      AllocateRespApdu({0x04, 0x01, 0x01, 0x01, 0x00, 0x99, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_FALSE(rw_t4t_update_version_details(p_resp));
  GKI_freebuf(p_resp);

  // Unknown major/minor version
  p_resp =
      AllocateRespApdu({0x04, 0x01, 0x01, 0x00, 0x01, 0x00, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  EXPECT_FALSE(rw_t4t_update_version_details(p_resp));
  GKI_freebuf(p_resp);
}

// ============================================================================
// Select File & Select Application Tests
// ============================================================================

TEST_F(RwT4tTest, SelectFile_Versions) {
  rw_cb.tcb.t4t.version = T4T_VERSION_1_0;
  EXPECT_TRUE(rw_t4t_select_file(0x1234));

  rw_cb.tcb.t4t.version = T4T_VERSION_2_0;
  EXPECT_TRUE(rw_t4t_select_file(0x1234));

  rw_cb.tcb.t4t.version = T4T_VERSION_3_0;
  EXPECT_TRUE(rw_t4t_select_file(0x1234));
}

TEST_F(RwT4tTest, SelectApplication_Versions) {
  EXPECT_TRUE(rw_t4t_select_application(T4T_VERSION_1_0));
  EXPECT_TRUE(rw_t4t_select_application(T4T_VERSION_2_0));
  EXPECT_TRUE(rw_t4t_select_application(T4T_VERSION_3_0));

  // With NFCEE processing
  nfa_t4tnfcee_cb.t4tnfcee_state = NFA_T4TNFCEE_STATE_CONNECTED;
  t4tNfceeAidBuf = {0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01};
  EXPECT_TRUE(rw_t4t_select_application(T4T_VERSION_2_0));

  EXPECT_FALSE(rw_t4t_select_application(0xFF));
}

// ============================================================================
// Read File & Update File & Update NLEN Tests
// ============================================================================

TEST_F(RwT4tTest, ReadFile_Variants) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->max_read_size = 255;

  // Normal read below 0x8000
  EXPECT_TRUE(rw_t4t_read_file(0, 100, false));
  EXPECT_EQ(p_t4t->rw_offset, 0);
  EXPECT_EQ(p_t4t->rw_length, 100);

  // Read continue
  EXPECT_TRUE(rw_t4t_read_file(50, 50, true));

  // Read length clamped to max_read_size
  EXPECT_TRUE(rw_t4t_read_file(0, 500, false));
  EXPECT_EQ(p_t4t->rw_length, 500);

  // Read length == 256 with short field coding
  EXPECT_TRUE(rw_t4t_read_file(0, 256, false));

  // Read below 0x8000 with extended field coding
  p_t4t->intl_flags |= RW_T4T_EXT_FIELD_CODING;
  EXPECT_TRUE(rw_t4t_read_file(0, 300, false));

  // Read above 0x7FFF for Version 3.0 (with extended field coding)
  p_t4t->cc_file.version = T4T_VERSION_3_0;
  EXPECT_TRUE(rw_t4t_read_file(0x8000, 300, false));

  // Read above 0x7FFF for Version 3.0 (without extended field coding)
  p_t4t->intl_flags &= ~RW_T4T_EXT_FIELD_CODING;
  EXPECT_TRUE(rw_t4t_read_file(0x8000, 300, false));

  // Read above 0x7FFF for Version 3.0 (last chunk length < max_read_size)
  EXPECT_TRUE(rw_t4t_read_file(0x8000, 50, false));

  // Read above 0x7FFF for Version 2.0 (invalid)
  p_t4t->cc_file.version = T4T_VERSION_2_0;
  EXPECT_FALSE(rw_t4t_read_file(0x8000, 100, false));
}

TEST_F(RwT4tTest, UpdateNlen_Variants) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->cc_file.ndef_fc.nlen_size = T4T_FILE_LENGTH_SIZE;
  EXPECT_TRUE(rw_t4t_update_nlen(100));

  p_t4t->cc_file.ndef_fc.nlen_size = T4T_EFILE_LENGTH_SIZE;
  EXPECT_TRUE(rw_t4t_update_nlen(1000));
}

TEST_F(RwT4tTest, UpdateFile_Variants) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[500];
  memset(data, 0xAB, sizeof(data));

  // Length == 0 -> returns false
  p_t4t->rw_length = 0;
  p_t4t->p_update_data = data;
  EXPECT_FALSE(rw_t4t_update_file());

  // Length clamped to max_update_size
  p_t4t->max_update_size = 100;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 300;
  EXPECT_TRUE(rw_t4t_update_file());
  EXPECT_EQ(p_t4t->rw_offset, 100);

  // Length > 255 with short field coding
  p_t4t->max_update_size = 300;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 300;
  EXPECT_TRUE(rw_t4t_update_file());

  // Above 0x7FFF for Version 3.0
  p_t4t->cc_file.version = T4T_VERSION_3_0;
  p_t4t->rw_offset = 0x8000;
  p_t4t->rw_length = 100;
  EXPECT_TRUE(rw_t4t_update_file());

  // Above 0x7FFF for Version 2.0 (invalid)
  p_t4t->cc_file.version = T4T_VERSION_2_0;
  p_t4t->rw_offset = 0x8000;
  p_t4t->rw_length = 100;
  EXPECT_FALSE(rw_t4t_update_file());
}

TEST_F(RwT4tTest, UpdateCcToReadonly_Success) {
  EXPECT_TRUE(rw_t4t_update_cc_to_readonly());
}

// ============================================================================
// CC File Validation Additional Tests
// ============================================================================

TEST_F(RwT4tTest, ValidateCcFile_AdditionalCases) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  // CCLEN too small
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.cclen = 0x0E;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // CCLEN too large
  p_t4t->cc_file.cclen = 0xFFFF;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // Peer major version higher than ours
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.version = 0x30;
  p_t4t->version = 0x20;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // MaxLe too small
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.max_le = 0x000E;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // MaxLc too small (standard)
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.max_lc = 0x0000;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // MaxLc too small (DTA mode)
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.max_lc = 0x000C;
  appl_dta_mode_flag = 1;
  EXPECT_FALSE(rw_t4t_validate_cc_file());
  appl_dta_mode_flag = 0;

  // Invalid File IDs
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;

  p_t4t->cc_file.ndef_fc.file_id = T4T_CC_FILE_ID;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  p_t4t->cc_file.ndef_fc.file_id = 0xE102;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  p_t4t->cc_file.ndef_fc.file_id = 0x0000;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  p_t4t->cc_file.version = 0x10;
  p_t4t->version = 0x10;
  EXPECT_TRUE(rw_t4t_validate_cc_file());  // 0x0000 is allowed for ver 0x10

  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;

  p_t4t->cc_file.ndef_fc.file_id = 0x3F00;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  p_t4t->cc_file.ndef_fc.file_id = 0x3FFF;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  p_t4t->cc_file.ndef_fc.file_id = 0xFFFF;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // Invalid Read Access
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.ndef_fc.read_access = T4T_FC_NO_READ_ACCESS;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  p_t4t->cc_file.ndef_fc.read_access = 0x01;
  EXPECT_FALSE(rw_t4t_validate_cc_file());

  // Invalid Write Access
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->cc_file.ndef_fc.max_file_size = 100;
  p_t4t->cc_file.ndef_fc.write_access = 0x01;
  EXPECT_FALSE(rw_t4t_validate_cc_file());
}

// ============================================================================
// Error Handler Tests
// ============================================================================

TEST_F(RwT4tTest, HandleError_AllStates) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_));
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_));
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  p_t4t->state = RW_T4T_STATE_UPDATE_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_UPDATE_FAIL_EVT, ::testing::_));
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  p_t4t->state = RW_T4T_STATE_PRESENCE_CHECK;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_));
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  p_t4t->state = RW_T4T_STATE_SET_READ_ONLY;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_SET_TO_RO_EVT, ::testing::_));
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  p_t4t->state = 0xFF;
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // No callback registered
  rw_cb.p_cback = nullptr;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  rw_t4t_handle_error(NFC_STATUS_FAILED, 0x6A, 0x82);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
}

// ============================================================================
// NDEF Format State Machine Tests
// ============================================================================

TEST_F(RwT4tTest, SmNdefFormat_FullSequence_DesfireEv1) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;

  // 1. WAIT_GET_HW_VERSION -> receive ADDI_FRAME_RESP (0xAF)
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_GET_HW_VERSION;
  NFC_HDR* p_resp = AllocateRespApdu(
      {0x04, 0x01, 0x01, 0x01, 0x00, 0x18, 0x05, 0x00, T4T_ADDI_FRAME_RESP});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_GET_SW_VERSION);
  GKI_freebuf(p_resp);

  // 2. WAIT_GET_SW_VERSION -> receive ADDI_FRAME_RESP (0xAF) with version
  // details (EV1 4K)
  p_resp =
      AllocateRespApdu({0x04, 0x01, 0x01, 0x01, 0x00, T4T_SIZE_IDENTIFIER_4K,
                        0x05, 0x00, T4T_ADDI_FRAME_RESP});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_GET_UID);
  EXPECT_EQ(p_t4t->card_type, T4T_TYPE_DESFIRE_EV1);
  EXPECT_EQ(p_t4t->card_size, 4096);
  GKI_freebuf(p_resp);

  // 3. WAIT_GET_UID -> receive 0x9100
  p_resp =
      AllocateRespApdu({0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_CREATE_APP);
  GKI_freebuf(p_resp);

  // 4. WAIT_CREATE_APP -> receive 0x91DE (DUPLICATE_ERROR accepted as success)
  p_resp = AllocateRespApdu({0x91, 0xDE});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_APP);
  GKI_freebuf(p_resp);

  // 5. WAIT_SELECT_APP -> receive 0x9100
  p_resp = AllocateRespApdu({0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_CREATE_CC);
  GKI_freebuf(p_resp);

  // 6. WAIT_CREATE_CC -> receive 0x9100
  p_resp = AllocateRespApdu({0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_CREATE_NDEF);
  GKI_freebuf(p_resp);

  // 7. WAIT_CREATE_NDEF -> receive 0x9100
  p_resp = AllocateRespApdu({0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_WRITE_CC);
  GKI_freebuf(p_resp);

  // 8. WAIT_WRITE_CC -> receive 0x9100
  p_resp = AllocateRespApdu({0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_WRITE_NDEF);
  GKI_freebuf(p_resp);

  // 9. WAIT_WRITE_NDEF -> receive 0x9100 -> completion event
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_OK);
        EXPECT_EQ(p_data->ndef.max_size, 4096);
      }));
  p_resp = AllocateRespApdu({0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, SmNdefFormat_ErrorBranches) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;

  // WAIT_GET_HW_VERSION non-0xAF response
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_GET_HW_VERSION;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x00, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_GET_SW_VERSION non-0xAF response
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_GET_SW_VERSION;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x00, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_GET_UID status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_GET_UID;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_CREATE_APP status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CREATE_APP;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_SELECT_APP status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_SELECT_APP;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_CREATE_CC status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CREATE_CC;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_CREATE_NDEF status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CREATE_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_WRITE_CC status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_WRITE_CC;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // WAIT_WRITE_NDEF status != 0x9100
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_WRITE_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x01});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);

  // Unknown sub-state
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  p_t4t->sub_state = 0xFF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x91, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_ndef_format(p_resp);
  GKI_freebuf(p_resp);
}

// ============================================================================
// Detect NDEF State Machine Tests
// ============================================================================

TEST_F(RwT4tTest, DetectNdef_RetryVersion10_OnSelectAppFail) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_SELECT_APP;
  p_t4t->version = T4T_VERSION_2_0;

  NFC_HDR* p_resp = AllocateRespApdu({0x6A, 0x82});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->version, T4T_VERSION_1_0);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_FullSuccessFlow_NdefTlv) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->version = T4T_VERSION_2_0;

  // 1. WAIT_SELECT_APP -> success
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_SELECT_APP;
  NFC_HDR* p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_CC);
  GKI_freebuf(p_resp);

  // 2. WAIT_SELECT_CC -> success
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_CC_FILE);
  GKI_freebuf(p_resp);

  // 3. WAIT_CC_FILE -> receive valid CC with NDEF TLV (read-only write access,
  // large max_le and max_lc)
  std::vector<uint8_t> cc_data = {
      0x00, 0x0F,  // CCLEN = 15
      0x20,        // Version 2.0
      0x01, 0x00,  // MaxLe = 256
      0x01, 0x00,  // MaxLc = 256
      0x04,        // Type = NDEF File Control TLV
      0x06,        // Length = 6
      0x12, 0x34,  // FileID = 0x1234
      0x01, 0x00,  // MaxFileSize = 256
      0x00,        // ReadAccess = 0
      0xFF,        // WriteAccess = NO_WRITE_ACCESS
      0x90, 0x00   // Status words
  };
  p_resp = AllocateRespApdu(cc_data);
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_NDEF_FILE);
  GKI_freebuf(p_resp);

  // 4. WAIT_SELECT_NDEF_FILE -> success
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_READ_NLEN);
  GKI_freebuf(p_resp);

  // 5. WAIT_READ_NLEN -> receive NLEN = 50
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_OK);
        EXPECT_EQ(p_data->ndef.cur_size, 50);
        EXPECT_TRUE(p_data->ndef.flags & RW_NDEF_FL_READ_ONLY);
      }));
  p_resp = AllocateRespApdu({0x00, 0x32, 0x90, 0x00});  // NLEN = 50, SW = 90 00
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
  EXPECT_EQ(p_t4t->ndef_length, 50);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_FullSuccessFlow_EndefTlv) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->version = T4T_VERSION_3_0;

  // 1. WAIT_CC_FILE with ENDEF TLV header (15-byte CC + 2-byte SW = 17 bytes)
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CC_FILE;
  std::vector<uint8_t> cc_data = {0x00, 0x11,  // CCLEN = 17
                                  0x30,        // Version 3.0
                                  0x00, 0x50,  // MaxLe = 80
                                  0x00, 0x50,  // MaxLc = 80
                                  0x06,        // Type = ENDEF File Control TLV
                                  0x08,        // Length = 8
                                  0x12, 0x34,  // FileID
                                  0x00, 0x00,
                                  0x00, 0x00,  // Part of MaxFileSize
                                  0x90, 0x00};
  NFC_HDR* p_resp = AllocateRespApdu(cc_data);
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_ENDEF_FILE_CTRL_TLV);
  GKI_freebuf(p_resp);

  // 2. WAIT_ENDEF_FILE_CTRL_TLV -> receive ENDEF TLV content
  std::vector<uint8_t> endef_data = {
      0x12, 0x34,              // FileID = 0x1234
      0x00, 0x00, 0x10, 0x00,  // MaxFileSize = 4096
      0x00,                    // ReadAccess = 0
      0x00,                    // WriteAccess = 0
      0x90, 0x00               // SW = 90 00
  };
  p_resp = AllocateRespApdu(endef_data);
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_NDEF_FILE);
  GKI_freebuf(p_resp);

  // 3. WAIT_SELECT_NDEF_FILE -> success
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_SELECT_NDEF_FILE;
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_READ_NLEN);
  GKI_freebuf(p_resp);

  // 4. WAIT_READ_NLEN -> receive 4-byte NLEN
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_OK);
        EXPECT_EQ(p_data->ndef.cur_size, 100);
      }));
  p_resp = AllocateRespApdu(
      {0x00, 0x00, 0x00, 0x64, 0x90, 0x00});  // 4-byte NLEN = 100
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_ReadNlen_LengthExceedsMaxFileSize_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_NLEN;
  p_t4t->cc_file.ndef_fc.max_file_size = 50;
  p_t4t->cc_file.ndef_fc.nlen_size = 2;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));
  NFC_HDR* p_resp =
      AllocateRespApdu({0x00, 0x40, 0x90, 0x00});  // NLEN = 64 > 50-2 = 48
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_ReadNlen_InvalidApduLength_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  SetupValidCcFile(p_t4t, 0x20);
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_NLEN;
  p_t4t->cc_file.ndef_fc.nlen_size = 2;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));
  NFC_HDR* p_resp =
      AllocateRespApdu({0x00, 0x90, 0x00});  // Only 1 byte payload instead of 2
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_WaitCcFile_InvalidTlvType_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_CC_FILE;

  std::vector<uint8_t> cc_data = {0x00, 0x0F, 0x20, 0x00, 0x0F, 0x00,
                                  0x0F, 0x99, 0x06, 0x12, 0x34, 0x00,
                                  0x50, 0x00, 0x00,  // Invalid TLV type 0x99
                                  0x90, 0x00};
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));
  NFC_HDR* p_resp = AllocateRespApdu(cc_data);
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_WaitEndefFileCtrlTlv_ShortLength_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_ENDEF_FILE_CTRL_TLV;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_BAD_RESP);
      }));
  NFC_HDR* p_resp = AllocateRespApdu({0x12, 0x34, 0x90, 0x00});  // Too short
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, DetectNdef_UnknownSubState_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  p_t4t->sub_state = 0xFF;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_detect_ndef(p_resp);
  GKI_freebuf(p_resp);
}

// ============================================================================
// Read NDEF State Machine Tests
// ============================================================================

TEST_F(RwT4tTest, ReadNdef_NullApdu) { rw_t4t_sm_read_ndef(nullptr); }

TEST_F(RwT4tTest, ReadNdef_StatusNotCompleted) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x6A, 0x82});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_Standard_PartialReadAndCompleteRead) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->rw_length = 20;
  p_t4t->rw_offset = 2;
  p_t4t->max_read_size = 10;

  // First partial read: receive 10 bytes
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu(
      {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
  EXPECT_EQ(p_t4t->rw_length, 10);
  EXPECT_EQ(p_t4t->rw_offset, 12);
  GKI_freebuf(p_resp);

  // Second complete read: receive last 10 bytes
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu(
      {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
  EXPECT_EQ(p_t4t->rw_length, 0);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_Standard_EmptyPayload_ExtFieldCoding_Retry) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->cc_file.version = T4T_VERSION_2_0;
  p_t4t->intl_flags |= RW_T4T_EXT_FIELD_CODING;
  p_t4t->rw_length = 50;

  p_t4t->p_retry_cmd = (NFC_HDR*)GKI_getpoolbuf(NFC_RW_POOL_ID);
  ASSERT_NE(p_t4t->p_retry_cmd, nullptr);
  p_t4t->p_retry_cmd->offset = NCI_MSG_OFFSET_SIZE + NCI_DATA_HDR_SIZE;
  p_t4t->p_retry_cmd->len = T4T_CMD_MAX_EFC_NO_LC_HDR_SIZE;
  uint8_t* p = (uint8_t*)(p_t4t->p_retry_cmd + 1) + p_t4t->p_retry_cmd->offset;
  p[0] = 0x00;
  p[1] = T4T_CMD_INS_READ_BINARY;
  p[2] = 0x00;
  p[3] = 0x00;
  p[4] = 0x00;
  p[5] = 0x00;
  p[6] = 0x32;

  NFC_HDR* p_resp = AllocateRespApdu({0x90, 0x00});  // Empty payload
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
  EXPECT_FALSE(p_t4t->intl_flags & RW_T4T_EXT_FIELD_CODING);
}

TEST_F(RwT4tTest, ReadNdef_Standard_InvalidPayloadLength) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->rw_length = 5;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
                                      0x08, 0x90, 0x00});  // 8 bytes > 5
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_Ddo_ValidCases) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  // 1-byte DDO valid
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_CPLT_EVT, ::testing::_));
  NFC_HDR* p_resp =
      AllocateRespApdu({0x53, 0x05, 0x01, 0x02, 0x03, 0x04, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
  GKI_freebuf(p_resp);

  // 2-byte DDO valid
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->rw_length = 5;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu(
      {0x53, 0x81, 0x05, 0x01, 0x02, 0x03, 0x04, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
  GKI_freebuf(p_resp);

  // 3-byte DDO valid
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_READ_RESP;
  p_t4t->intl_flags |= RW_T4T_DDO_LC_FIELD_CODING;
  p_t4t->max_read_size = 255;
  p_t4t->rw_length = 5;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_CPLT_EVT, ::testing::_));
  p_resp = AllocateRespApdu(
      {0x53, 0x82, 0x00, 0x05, 0x01, 0x02, 0x03, 0x04, 0x05, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, ReadNdef_UnknownSubState_Error) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  p_t4t->sub_state = 0xFF;

  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_READ_FAIL_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_read_ndef(p_resp);
}

// ============================================================================
// Update NDEF State Machine Tests
// ============================================================================

TEST_F(RwT4tTest, SmUpdateNdef_FullSequence) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_UPDATE_NDEF;
  p_t4t->max_update_size = 100;
  p_t4t->cc_file.ndef_fc.nlen_size = 2;
  p_t4t->ndef_length = 20;

  uint8_t data[20];
  memset(data, 0xEE, sizeof(data));

  // 1. Initial substate is WAIT_UPDATE_NLEN, p_update_data is set
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_UPDATE_NLEN;
  p_t4t->p_update_data = data;
  p_t4t->rw_offset = 2;
  p_t4t->rw_length = 20;

  NFC_HDR* p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_update_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_UPDATE_RESP);
  EXPECT_EQ(p_t4t->rw_length, 0);
  GKI_freebuf(p_resp);

  // 2. WAIT_UPDATE_RESP when rw_length == 0 -> updates NLEN, moves to
  // WAIT_UPDATE_NLEN
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_update_ndef(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_UPDATE_NLEN);
  EXPECT_EQ(p_t4t->p_update_data, nullptr);
  GKI_freebuf(p_resp);

  // 3. WAIT_UPDATE_NLEN when p_update_data == nullptr -> complete
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_UPDATE_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_OK);
      }));
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_update_ndef(p_resp);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, SmUpdateNdef_ErrorCases) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_UPDATE_NDEF;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_UPDATE_NLEN;

  // Status not completed
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_UPDATE_FAIL_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x6A, 0x82});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_update_ndef(p_resp);
  GKI_freebuf(p_resp);

  // Unknown substate
  p_t4t->state = RW_T4T_STATE_UPDATE_NDEF;
  p_t4t->sub_state = 0xFF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_UPDATE_FAIL_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_update_ndef(p_resp);
  GKI_freebuf(p_resp);
}

// ============================================================================
// Set ReadOnly State Machine Tests
// ============================================================================

TEST_F(RwT4tTest, SmSetReadOnly_FullSequence) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_SET_READ_ONLY;
  p_t4t->cc_file.ndef_fc.file_id = 0x1234;

  // 1. WAIT_SELECT_CC -> moves to WAIT_UPDATE_CC
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_SELECT_CC;
  NFC_HDR* p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_set_readonly(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_UPDATE_CC);
  GKI_freebuf(p_resp);

  // 2. WAIT_UPDATE_CC -> moves to WAIT_SELECT_NDEF_FILE
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_set_readonly(p_resp);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_NDEF_FILE);
  EXPECT_EQ(p_t4t->cc_file.ndef_fc.write_access, T4T_FC_NO_WRITE_ACCESS);
  EXPECT_TRUE(p_t4t->ndef_status & RW_T4T_NDEF_STATUS_NDEF_READ_ONLY);
  GKI_freebuf(p_resp);

  // 3. WAIT_SELECT_NDEF_FILE -> complete
  EXPECT_CALL(mock_cb_, handler(RW_T4T_SET_TO_RO_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_OK);
      }));
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_set_readonly(p_resp);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
  GKI_freebuf(p_resp);
}

TEST_F(RwT4tTest, SmSetReadOnly_ErrorCases) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_SET_READ_ONLY;
  p_t4t->sub_state = RW_T4T_SUBSTATE_WAIT_SELECT_CC;

  // Status not completed
  EXPECT_CALL(mock_cb_, handler(RW_T4T_SET_TO_RO_EVT, ::testing::_));
  NFC_HDR* p_resp = AllocateRespApdu({0x6A, 0x82});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_set_readonly(p_resp);
  GKI_freebuf(p_resp);

  // Unknown substate
  p_t4t->state = RW_T4T_STATE_SET_READ_ONLY;
  p_t4t->sub_state = 0xFF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_SET_TO_RO_EVT, ::testing::_));
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  rw_t4t_sm_set_readonly(p_resp);
  GKI_freebuf(p_resp);
}

// ============================================================================
// Timeout & ISODEP NAK Handling Tests
// ============================================================================

TEST_F(RwT4tTest, ProcessTimeout_Cases) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;

  TIMER_LIST_ENT tle = {};
  tle.event = NFC_TTYPE_RW_T4T_RESPONSE;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_TIMEOUT);
      }));
  rw_t4t_process_timeout(&tle);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Unknown timer event
  tle.event = 0xFF;
  rw_t4t_process_timeout(&tle);
}

TEST_F(RwT4tTest, HandleIsodepNakRsp_Cases) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_PRESENCE_CHECK;

  // Notification event
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_OK);
      }));
  rw_t4t_handle_isodep_nak_rsp(NFC_STATUS_OK, true);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Status error
  p_t4t->state = RW_T4T_STATE_PRESENCE_CHECK;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_FAILED);
      }));
  rw_t4t_handle_isodep_nak_rsp(NFC_STATUS_FAILED, false);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Non-ntf and status OK -> no callback
  rw_t4t_handle_isodep_nak_rsp(NFC_STATUS_OK, false);

  // Fallback
  p_t4t->state = RW_T4T_STATE_PRESENCE_CHECK;
  rw_t4t_handle_isodep_nak_fallback();
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
}

// ============================================================================
// Data Callback (rw_t4t_data_cback) Tests
// ============================================================================

TEST_F(RwT4tTest, DataCback_DeactivateEvent) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  p_t4t->state = RW_T4T_STATE_IDLE;

  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_DEACTIVATE_CEVT, nullptr);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_NOT_ACTIVATED);
}

TEST_F(RwT4tTest, DataCback_ErrorEvent_AllStates) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t status_byte = NFC_STATUS_FAILED;

  // Presence check state
  p_t4t->state = RW_T4T_STATE_PRESENCE_CHECK;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_ERROR_CEVT, (tNFC_CONN*)&status_byte);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // NDEF format state
  p_t4t->state = RW_T4T_STATE_NDEF_FORMAT;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_FORMAT_CPLT_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_ERROR_CEVT, (tNFC_CONN*)&status_byte);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Detect NDEF state
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_ERROR_CEVT, (tNFC_CONN*)&status_byte);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Idle state -> INTF_ERROR_EVT
  p_t4t->state = RW_T4T_STATE_IDLE;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_INTF_ERROR_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_ERROR_CEVT, (tNFC_CONN*)&status_byte);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
}

TEST_F(RwT4tTest, DataCback_DataEvent_Routing) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  // Short APDU (< 2 bytes) when not IDLE or PRESENCE_CHECK -> Error
  p_t4t->state = RW_T4T_STATE_DETECT_NDEF;
  NFC_HDR* p_resp = AllocateRespApdu({0x90});
  ASSERT_NE(p_resp, nullptr);
  tNFC_CONN conn_data;
  conn_data.data.p_data = p_resp;
  conn_data.data.status = NFC_STATUS_OK;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_NDEF_DETECT_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // IDLE state -> RAW_FRAME_EVT
  p_t4t->state = RW_T4T_STATE_IDLE;
  p_resp = AllocateRespApdu({0x01, 0x02, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  conn_data.data.p_data = p_resp;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_RAW_FRAME_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  GKI_freebuf(p_resp);

  // IDLE state without callback
  rw_cb.p_cback = nullptr;
  p_t4t->state = RW_T4T_STATE_IDLE;
  p_resp = AllocateRespApdu({0x01, 0x02, 0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  conn_data.data.p_data = p_resp;
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  rw_cb.p_cback = test_rw_cback;

  // Presence check state
  p_t4t->state = RW_T4T_STATE_PRESENCE_CHECK;
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  conn_data.data.p_data = p_resp;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_));
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Invalid state (0xFF)
  p_t4t->state = 0xFF;
  p_resp = AllocateRespApdu({0x90, 0x00});
  ASSERT_NE(p_resp, nullptr);
  conn_data.data.p_data = p_resp;
  rw_t4t_data_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);

  // Default connection event
  rw_t4t_data_cback(NFC_RF_CONN_ID, (tNFC_CONN_EVT)0xFF, nullptr);
}

// ============================================================================
// Public Interface Tests
// ============================================================================

TEST_F(RwT4tTest, PublicApi_NfceeFunctions) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  EXPECT_EQ(RW_T4tNfceeInitCb(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);

  // Update CC
  uint8_t cc_info[4] = {0x01, 0x00, 0x01, 0x00};  // Le = 256, Lc = 256
  RW_T4tNfceeUpdateCC(cc_info);
  EXPECT_EQ(p_t4t->max_read_size, T4T_MAX_LENGTH_LE);
  EXPECT_EQ(p_t4t->max_update_size, T4T_MAX_LENGTH_LC);

  uint8_t cc_info_small[4] = {0x00, 0x20, 0x00, 0x20};  // Le = 32, Lc = 32
  RW_T4tNfceeUpdateCC(cc_info_small);
  EXPECT_EQ(p_t4t->max_read_size, 32);
  EXPECT_EQ(p_t4t->max_update_size, 32);

  // Select Application
  EXPECT_EQ(RW_T4tNfceeSelectApplication(), NFC_STATUS_OK);

  // Select File
  EXPECT_EQ(RW_T4tNfceeSelectFile(0x1234), NFC_STATUS_OK);

  // Read Data Len
  EXPECT_EQ(RW_T4tNfceeReadDataLen(), NFC_STATUS_OK);

  // Read File
  EXPECT_EQ(RW_T4tNfceeReadFile(0, 10), NFC_STATUS_OK);

  // Read Pending Data
  p_t4t->max_read_size = 5;
  p_t4t->rw_offset = 0;
  p_t4t->rw_length = 10;
  EXPECT_EQ(RW_T4tNfceeReadPendingData(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->rw_offset, 5);
  EXPECT_EQ(p_t4t->rw_length, 5);

  // Update Nlen
  EXPECT_EQ(RW_T4tNfceeUpdateNlen(50), NFC_STATUS_OK);

  // Start Update File & Update File
  uint8_t update_buf[20];
  memset(update_buf, 0x77, sizeof(update_buf));
  p_t4t->max_update_size = 50;
  EXPECT_EQ(RW_T4tNfceeStartUpdateFile(20, update_buf), NFC_STATUS_OK);
}

TEST_F(RwT4tTest, PublicApi_StateQueriesAndSelect) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  p_t4t->rw_length = 0;
  EXPECT_TRUE(RW_T4tIsUpdateComplete());
  p_t4t->rw_length = 10;
  EXPECT_FALSE(RW_T4tIsUpdateComplete());

  p_t4t->max_read_size = 20;
  p_t4t->rw_length = 10;
  EXPECT_TRUE(RW_T4tIsReadComplete());
  p_t4t->rw_length = 30;
  EXPECT_FALSE(RW_T4tIsReadComplete());

  EXPECT_EQ(rw_t4t_select(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_IDLE);
}

TEST_F(RwT4tTest, PublicApi_FormatNDef) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  EXPECT_EQ(RW_T4tFormatNDef(), NFC_STATUS_FAILED);

  p_t4t->state = RW_T4T_STATE_IDLE;
  EXPECT_EQ(RW_T4tFormatNDef(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_NDEF_FORMAT);
}

TEST_F(RwT4tTest, PublicApi_DetectNDef) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  EXPECT_EQ(RW_T4tDetectNDef(), NFC_STATUS_FAILED);

  p_t4t->state = RW_T4T_STATE_IDLE;
  p_t4t->version = T4T_MY_VERSION;
  p_t4t->ndef_status = 0;
  EXPECT_EQ(RW_T4tDetectNDef(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_APP);

  p_t4t->state = RW_T4T_STATE_IDLE;
  p_t4t->ndef_status = RW_T4T_NDEF_STATUS_NDEF_DETECTED;
  EXPECT_EQ(RW_T4tDetectNDef(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->sub_state, RW_T4T_SUBSTATE_WAIT_SELECT_CC);
}

TEST_F(RwT4tTest, PublicApi_ReadNDef) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  p_t4t->state = RW_T4T_STATE_UPDATE_NDEF;
  EXPECT_EQ(RW_T4tReadNDef(), NFC_STATUS_FAILED);

  p_t4t->state = RW_T4T_STATE_IDLE;
  p_t4t->ndef_status = 0;
  EXPECT_EQ(RW_T4tReadNDef(), NFC_STATUS_FAILED);

  p_t4t->ndef_status = RW_T4T_NDEF_STATUS_NDEF_DETECTED;
  p_t4t->ndef_length = 50;
  p_t4t->cc_file.ndef_fc.nlen_size = 2;
  p_t4t->max_read_size = 255;
  EXPECT_EQ(RW_T4tReadNDef(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_READ_NDEF);
}

TEST_F(RwT4tTest, PublicApi_UpdateNDef) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;
  uint8_t data[100];
  memset(data, 0x11, sizeof(data));

  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  EXPECT_EQ(RW_T4tUpdateNDef(50, data), NFC_STATUS_FAILED);

  p_t4t->state = RW_T4T_STATE_IDLE;
  p_t4t->ndef_status = 0;
  EXPECT_EQ(RW_T4tUpdateNDef(50, data), NFC_STATUS_FAILED);

  p_t4t->ndef_status =
      RW_T4T_NDEF_STATUS_NDEF_DETECTED | RW_T4T_NDEF_STATUS_NDEF_READ_ONLY;
  EXPECT_EQ(RW_T4tUpdateNDef(50, data), NFC_STATUS_FAILED);

  p_t4t->ndef_status = RW_T4T_NDEF_STATUS_NDEF_DETECTED;
  p_t4t->cc_file.ndef_fc.max_file_size = 40;
  p_t4t->cc_file.ndef_fc.nlen_size = 2;
  EXPECT_EQ(RW_T4tUpdateNDef(50, data), NFC_STATUS_FAILED);  // 50 > 40-2

  p_t4t->cc_file.ndef_fc.max_file_size = 200;
  EXPECT_EQ(RW_T4tUpdateNDef(50, data), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_UPDATE_NDEF);
}

TEST_F(RwT4tTest, PublicApi_PresenceCheck) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  rw_cb.p_cback = nullptr;
  EXPECT_EQ(RW_T4tPresenceCheck(RW_T4T_CHK_EMPTY_I_BLOCK), NFC_STATUS_FAILED);

  rw_cb.p_cback = test_rw_cback;
  p_t4t->state = RW_T4T_STATE_NOT_ACTIVATED;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_FAILED);
      }));
  EXPECT_EQ(RW_T4tPresenceCheck(RW_T4T_CHK_EMPTY_I_BLOCK), NFC_STATUS_OK);

  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_PRESENCE_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_OK);
      }));
  EXPECT_EQ(RW_T4tPresenceCheck(RW_T4T_CHK_EMPTY_I_BLOCK), NFC_STATUS_OK);

  p_t4t->state = RW_T4T_STATE_IDLE;
  EXPECT_EQ(RW_T4tPresenceCheck(RW_T4T_CHK_EMPTY_I_BLOCK), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_PRESENCE_CHECK);

  p_t4t->state = RW_T4T_STATE_IDLE;
  EXPECT_EQ(RW_T4tPresenceCheck(RW_T4T_CHK_ISO_DEP_NAK_PRES_CHK),
            NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_PRESENCE_CHECK);

  p_t4t->state = RW_T4T_STATE_IDLE;
  EXPECT_EQ(RW_T4tPresenceCheck(0xFF), NFC_STATUS_NO_BUFFERS);
}

TEST_F(RwT4tTest, PublicApi_SetNDefReadOnly) {
  tRW_T4T_CB* p_t4t = &rw_cb.tcb.t4t;

  p_t4t->state = RW_T4T_STATE_READ_NDEF;
  EXPECT_EQ(RW_T4tSetNDefReadOnly(), NFC_STATUS_FAILED);

  p_t4t->state = RW_T4T_STATE_IDLE;
  p_t4t->ndef_status = 0;
  EXPECT_EQ(RW_T4tSetNDefReadOnly(), NFC_STATUS_FAILED);

  p_t4t->ndef_status =
      RW_T4T_NDEF_STATUS_NDEF_DETECTED | RW_T4T_NDEF_STATUS_NDEF_READ_ONLY;
  EXPECT_CALL(mock_cb_, handler(RW_T4T_SET_TO_RO_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT /*event*/, tRW_DATA* p_data) {
        EXPECT_EQ(p_data->status, NFC_STATUS_OK);
      }));
  EXPECT_EQ(RW_T4tSetNDefReadOnly(), NFC_STATUS_OK);

  p_t4t->ndef_status = RW_T4T_NDEF_STATUS_NDEF_DETECTED;
  EXPECT_EQ(RW_T4tSetNDefReadOnly(), NFC_STATUS_OK);
  EXPECT_EQ(p_t4t->state, RW_T4T_STATE_SET_READ_ONLY);
}
